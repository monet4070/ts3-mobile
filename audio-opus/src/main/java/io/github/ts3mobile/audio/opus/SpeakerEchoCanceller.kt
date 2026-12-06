package io.github.ts3mobile.audio.opus

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Software acoustic echo canceller and nonlinear residual echo suppressor for phone loudspeaker playback.
 *
 * Under ADR-0039, playback uses `USAGE_MEDIA` so external media and Bluetooth A2DP are not disrupted.
 * On many Android devices, platform `AcousticEchoCanceler` either reports unavailable or fails to cancel
 * `USAGE_MEDIA` speaker output, and phone SmartPA amplifiers introduce strong nonlinear harmonics and
 * room reverberation. This processor runs on 10 ms (480-sample @ 48 kHz) capture frames prior to RNNoise,
 * manual gain, and [VolumeGate], combining:
 * 1. Coarse delay estimation across 0..400 ms (4 kHz pre-emphasized waveform cross-correlation).
 * 2. 16 kHz Normalized LMS (NLMS) linear adaptive echo cancellation (40 ms window = 640 taps) with
 *    Geigel + residual-ratio Double-Talk Detection (DTD) and divergence protection, subtracted from
 *    full-band 48 kHz capture so near-end speech keeps full bandwidth.
 * 3. Two-band complementary Nonlinear Residual Echo Suppressor (RES) + SmartPA harmonic and room
 *    reverberation tail suppression, preserving near-end speech during double-talk.
 */
internal class SpeakerEchoCanceller(
    private val reference: SpeakerEchoReference,
) {
    private val farFrame16k = FloatArray(FRAME_16K)
    private val mic48k = FloatArray(FRAME_48K)
    private val mic16k = FloatArray(FRAME_16K)
    private val echoEst16k = FloatArray(FRAME_16K)
    private val residual48k = FloatArray(FRAME_48K)
    private val mic4k = FloatArray(FRAME_4K)

    // Continuous 16 kHz far-end delay line: oldest -> newest, shifted by 160 samples per 10 ms tick.
    private val farHistory16k = FloatArray(HISTORY_16K_LEN)

    // Continuous 4 kHz pre-emphasized far-end delay line for fast 0..400 ms coarse lag correlation.
    private val farHistory4k = FloatArray(HISTORY_4K_LEN)
    private val farHighBandHistory = FloatArray(MAX_LAG_BINS + 8)

    private val corrMicFar = FloatArray(NUM_LAG_BINS)
    private val corrFarEnergy = FloatArray(NUM_LAG_BINS)
    private var corrMicEnergy = 1e-6f

    private val weights = FloatArray(FILTER_TAPS_16K)

    private var lockedLagBin = DEFAULT_LAG_BIN
    private var delayLocked = false
    private var prevEchoEst16kLast = 0f
    private var farPreEmphPrev = 0f
    private var micPreEmphPrev = 0f
    private var lowSplitState = 0f

    private var couplingRatio = INITIAL_COUPLING_RATIO
    private var reverbEchoPower = 0f
    private var reverbHighPower = 0f
    private var recentFarPeakPower = 0f
    private var activeHangoverFrames = 0
    private var currentGainLow = 1f
    private var currentGainHigh = 1f
    private var lastRouteEpoch = -1L
    private var wasActive = false

    fun isActiveForRoute(
        echoCancellationEnabled: Boolean,
        inputDevice: ActualAudioDevice?,
    ): Boolean = echoCancellationEnabled && reference.isEchoCoupledRoute(inputDevice)

    fun processInPlace(
        pcm: ShortArray,
        echoCancellationEnabled: Boolean,
        inputDevice: ActualAudioDevice?,
        nowNanos: Long = System.nanoTime(),
    ) {
        require(pcm.size == FRAME_48K)
        val active = isActiveForRoute(echoCancellationEnabled, inputDevice)
        reference.setCaptureSubscribed(active)
        if (!active) {
            if (wasActive) reset()
            wasActive = false
            return
        }
        wasActive = true
        val epoch = reference.routeEpoch
        if (epoch != lastRouteEpoch) {
            reset()
            lastRouteEpoch = epoch
        }

        // 1. Advance continuous far-end delay lines by 10 ms (pulling from playback reference).
        val poll =
            reference.pollForCapture(nowNanos, farFrame16k) { skipped16k, skippedHigh ->
                pushFarFrame(skipped16k, skippedHigh)
            }
        when (poll) {
            is SpeakerEchoReference.PollResult.Available -> {
                pushFarFrame(farFrame16k, poll.highBandPower)
                if (!delayLocked && poll.delayHintMs != null) {
                    lockedLagBin = (poll.delayHintMs / LAG_STEP_MS).coerceIn(0, NUM_LAG_BINS - 1)
                }
            }
            SpeakerEchoReference.PollResult.Empty -> {
                farFrame16k.fill(0f)
                pushFarFrame(farFrame16k, 0f)
            }
        }

        // 2. Convert 48 kHz PCM16 capture frame to float and decimate to 16 kHz & 4 kHz.
        var micPower48k = 0f
        for (i in 0 until FRAME_48K) {
            val s = pcm[i] * PCM16_TO_FLOAT
            mic48k[i] = s
            micPower48k += s * s
        }
        micPower48k /= FRAME_48K

        var micPower16k = 0f
        var micPeak16k = 0f
        for (m in 0 until FRAME_16K) {
            val idx = m * 3
            val s = 0.25f * mic48k[idx] + 0.5f * mic48k[idx + 1] + 0.25f * mic48k[idx + 2]
            mic16k[m] = s
            micPower16k += s * s
            val a = abs(s)
            if (a > micPeak16k) micPeak16k = a
        }
        micPower16k /= FRAME_16K

        var mic4kFrameEnergy = 0f
        for (k in 0 until FRAME_4K) {
            val base = k * 4
            val avg = 0.25f * (mic16k[base] + mic16k[base + 1] + mic16k[base + 2] + mic16k[base + 3])
            val pre = avg - PRE_EMPHASIS * micPreEmphPrev
            micPreEmphPrev = avg
            mic4k[k] = pre
            mic4kFrameEnergy += pre * pre
        }

        // 3. Update coarse delay estimator across 0..400 ms (5 ms bins at 4 kHz).
        updateDelayEstimate(mic4kFrameEnergy)

        // 4. Compute far-end energy in the aligned filter window and across active speaker tail.
        val lagSamples16k = (lockedLagBin * LAG_STEP_SAMPLES_16K - FILTER_LEAD_SAMPLES_16K).coerceIn(0, MAX_OFFSET_16K)
        val latestStart16k = HISTORY_16K_LEN - FRAME_16K
        val alignedBase16k = latestStart16k - lagSamples16k

        var alignedFarPower = 0f
        var farWindowPeak = 0f
        val windowStart = alignedBase16k - FILTER_TAPS_16K + 1
        for (i in windowStart until alignedBase16k + FRAME_16K) {
            val x = farHistory16k[i]
            alignedFarPower += x * x
            val ax = abs(x)
            if (ax > farWindowPeak) farWindowPeak = ax
        }
        alignedFarPower /= (FILTER_TAPS_16K + FRAME_16K)

        var maxPlausibleFarPower = alignedFarPower
        for (bin in 0 until NUM_LAG_BINS step 2) {
            val binPower = corrFarEnergy[bin] / (FRAME_4K + 1e-9f)
            if (binPower > maxPlausibleFarPower) maxPlausibleFarPower = binPower
        }
        val incomingPower = framePower(farHistory16k, latestStart16k, FRAME_16K)
        recentFarPeakPower = max(incomingPower, recentFarPeakPower * 0.88f)
        if (incomingPower > ACTIVE_FAR_THRESHOLD || alignedFarPower > ACTIVE_FAR_THRESHOLD) {
            activeHangoverFrames = HANGOVER_FRAMES
        } else if (activeHangoverFrames > 0) {
            activeHangoverFrames--
        }

        // Fast bypass when speaker has been completely silent past reverberation tail.
        if (activeHangoverFrames == 0 && reverbEchoPower < 1e-9f && alignedFarPower < 1e-9f) {
            currentGainLow = min(1f, currentGainLow + 0.25f)
            currentGainHigh = min(1f, currentGainHigh + 0.25f)
            prevEchoEst16kLast = 0f
            return
        }

        // 5. Run 16 kHz NLMS linear echo canceller with Geigel + energy Double-Talk Detection.
        var estEchoPower16k = 0f
        var errPower16k = 0f
        var micErrCross = 0f
        var micEstCross = 0f

        val geigelThreshold = (sqrt(couplingRatio) * 1.65f).coerceIn(0.45f, 2.6f)
        val suspectedDoubleTalk =
            farWindowPeak < 1e-4f ||
                (
                    delayLocked &&
                        micPeak16k > geigelThreshold * farWindowPeak &&
                        micPower16k > 2.4f * couplingRatio * alignedFarPower + 1e-6f
                )

        for (m in 0 until FRAME_16K) {
            val tapNewest = alignedBase16k + m
            var yHat = 0f
            var xNorm = NLMS_REGULARIZATION
            for (t in 0 until FILTER_TAPS_16K) {
                val x = farHistory16k[tapNewest - t]
                yHat += weights[t] * x
                xNorm += x * x
            }
            echoEst16k[m] = yHat
            val err = mic16k[m] - yHat
            estEchoPower16k += yHat * yHat
            errPower16k += err * err
            micErrCross += mic16k[m] * err
            micEstCross += mic16k[m] * yHat

            if (!suspectedDoubleTalk && xNorm > MIN_ADAPT_NORM) {
                val step = (NLMS_MU * err) / xNorm
                var weightNormSq = 0f
                for (t in 0 until FILTER_TAPS_16K) {
                    val updated = weights[t] * WEIGHT_LEAKAGE + step * farHistory16k[tapNewest - t]
                    weights[t] = updated
                    weightNormSq += updated * updated
                }
                if (weightNormSq > MAX_WEIGHT_NORM_SQ) {
                    val scale = sqrt(MAX_WEIGHT_NORM_SQ / weightNormSq)
                    for (t in 0 until FILTER_TAPS_16K) {
                        weights[t] *= scale
                    }
                }
            }
        }
        estEchoPower16k /= FRAME_16K
        errPower16k /= FRAME_16K

        // 6. Divergence guard + 3x linear interpolation of echo estimate onto 48 kHz capture signal.
        val linearImproved = errPower16k < micPower16k * 0.98f && micEstCross > 0f
        if (!suspectedDoubleTalk && errPower16k > micPower16k * 1.8f && estEchoPower16k > micPower16k) {
            for (t in 0 until FILTER_TAPS_16K) weights[t] *= 0.5f
        }

        if (linearImproved) {
            // Group delay of 3-tap decimator [0.25, 0.5, 0.25] is exact sample index 3*m + 1.
            residual48k[0] = mic48k[0] - (ONE_THIRD * prevEchoEst16kLast + TWO_THIRDS * echoEst16k[0])
            for (m in 0 until FRAME_16K - 1) {
                val idx = m * 3
                val e0 = echoEst16k[m]
                val e1 = echoEst16k[m + 1]
                residual48k[idx + 1] = mic48k[idx + 1] - e0
                residual48k[idx + 2] = mic48k[idx + 2] - (TWO_THIRDS * e0 + ONE_THIRD * e1)
                residual48k[idx + 3] = mic48k[idx + 3] - (ONE_THIRD * e0 + TWO_THIRDS * e1)
            }
            val lastIdx = (FRAME_16K - 1) * 3
            val eLast = echoEst16k[FRAME_16K - 1]
            residual48k[lastIdx + 1] = mic48k[lastIdx + 1] - eLast
            residual48k[lastIdx + 2] = mic48k[lastIdx + 2] - eLast
            prevEchoEst16kLast = eLast
        } else {
            mic48k.copyInto(residual48k)
            prevEchoEst16kLast = 0f
        }

        // Update learned speaker-to-microphone coupling ratio during confirmed echo frames.
        if (alignedFarPower > 1e-5f && !suspectedDoubleTalk && linearImproved) {
            val observedRatio = (micPower16k / (alignedFarPower + 1e-8f)).coerceIn(MIN_COUPLING_RATIO, MAX_COUPLING_RATIO)
            couplingRatio = 0.94f * couplingRatio + 0.06f * observedRatio
        }

        // 7. Two-band complementary Nonlinear Residual Echo Suppressor (RES) + reverb tail model.
        var resLowPower = 0f
        var resHighPower = 0f
        var low = lowSplitState
        for (i in 0 until FRAME_48K) {
            val r = residual48k[i]
            low += BAND_SPLIT_ALPHA * (r - low)
            val high = r - low
            resLowPower += low * low
            resHighPower += high * high
        }
        resLowPower /= FRAME_48K
        resHighPower /= FRAME_48K
        val resTotalPower = resLowPower + resHighPower

        val effectiveFarPower =
            if (delayLocked) {
                max(alignedFarPower, 0.25f * recentFarPeakPower)
            } else {
                max(alignedFarPower, 0.85f * max(maxPlausibleFarPower, recentFarPeakPower))
            }
        val rawExpectedEcho = couplingRatio * effectiveFarPower
        val alignedHighFar = farHighBandHistory[lockedLagBin.coerceIn(0, farHighBandHistory.lastIndex)]

        reverbEchoPower = REVERB_DECAY * reverbEchoPower + (1f - REVERB_DECAY) * max(estEchoPower16k, rawExpectedEcho)
        val highDrive = couplingRatio * (alignedHighFar + 0.18f * effectiveFarPower)
        reverbHighPower = REVERB_DECAY * reverbHighPower + (1f - REVERB_DECAY) * highDrive

        val erleRatio = if (linearImproved) (errPower16k / (micPower16k + 1e-9f)).coerceIn(0.03f, 1f) else 1f
        val expectedResLow =
            max(erleRatio * rawExpectedEcho, NONLINEAR_THD_POWER_RATIO * rawExpectedEcho) +
                0.35f * reverbEchoPower
        // Phone SmartPA speakers generate disproportionate upper-band harmonics (3rd/5th order).
        val expectedResHigh =
            NONLINEAR_HIGH_HARMONIC_RATIO * rawExpectedEcho +
                couplingRatio * alignedHighFar +
                0.45f * reverbHighPower
        val expectedResTotal = expectedResLow + expectedResHigh

        val linearCoherence =
            if (micPower16k > 1e-8f && estEchoPower16k > 1e-8f) {
                val c = micEstCross / (FRAME_16K * sqrt(micPower16k * estEchoPower16k) + 1e-9f)
                (c * c).coerceIn(0f, 1f)
            } else {
                0f
            }

        val nearEndDominant =
            resTotalPower > DOUBLE_TALK_RESIDUAL_RATIO * (expectedResTotal + NEAR_SPEECH_ABS_FLOOR) &&
                micPower48k > DOUBLE_TALK_MIC_RATIO * (rawExpectedEcho + NEAR_SPEECH_ABS_FLOOR) &&
                linearCoherence < 0.78f

        val targetGainLow: Float
        val targetGainHigh: Float
        if (nearEndDominant) {
            val postSnrLow = max(0f, resLowPower / (expectedResLow + 1e-9f) - 1f)
            val postSnrHigh = max(0f, resHighPower / (expectedResHigh + 1e-9f) - 1f)
            targetGainLow = (postSnrLow / (1f + postSnrLow)).coerceIn(MIN_GAIN_DOUBLE_TALK, 1f)
            targetGainHigh = (postSnrHigh / (1.25f + postSnrHigh)).coerceIn(MIN_GAIN_DOUBLE_TALK * 0.75f, 1f)
        } else if (expectedResTotal > 1e-8f || activeHangoverFrames > 0) {
            val suppression =
                if (resTotalPower <= OVER_SUBTRACTION * expectedResTotal + ECHO_GATE_FLOOR) {
                    MIN_GAIN_SINGLE_TALK
                } else {
                    val excess = max(0f, resTotalPower / (OVER_SUBTRACTION * expectedResTotal + 1e-9f) - 1f)
                    (excess / (2f + excess)).coerceIn(MIN_GAIN_SINGLE_TALK, 0.35f)
                }
            targetGainLow = suppression
            targetGainHigh = min(suppression, MIN_GAIN_SINGLE_TALK)
        } else {
            targetGainLow = 1f
            targetGainHigh = 1f
        }

        // Smooth per-sample gain application over complementary low/high bands (exact identity when gains == 1).
        var gLow = currentGainLow
        var gHigh = currentGainHigh
        val stepLow = if (targetGainLow > gLow) GAIN_ATTACK_STEP else GAIN_RELEASE_STEP
        val stepHigh = if (targetGainHigh > gHigh) GAIN_ATTACK_STEP else GAIN_RELEASE_STEP

        low = lowSplitState
        for (i in 0 until FRAME_48K) {
            gLow += stepLow * (targetGainLow - gLow)
            gHigh += stepHigh * (targetGainHigh - gHigh)
            val r = residual48k[i]
            low += BAND_SPLIT_ALPHA * (r - low)
            val high = r - low
            val cleaned = gLow * low + gHigh * high
            val scaled = (cleaned * FLOAT_TO_PCM16).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[i] = scaled.toShort()
        }
        lowSplitState = low
        currentGainLow = gLow
        currentGainHigh = gHigh
    }

    fun reset() {
        farHistory16k.fill(0f)
        farHistory4k.fill(0f)
        farHighBandHistory.fill(0f)
        corrMicFar.fill(0f)
        corrFarEnergy.fill(0f)
        corrMicEnergy = 1e-6f
        weights.fill(0f)
        lockedLagBin = DEFAULT_LAG_BIN
        delayLocked = false
        prevEchoEst16kLast = 0f
        farPreEmphPrev = 0f
        micPreEmphPrev = 0f
        lowSplitState = 0f
        couplingRatio = INITIAL_COUPLING_RATIO
        reverbEchoPower = 0f
        reverbHighPower = 0f
        recentFarPeakPower = 0f
        activeHangoverFrames = 0
        currentGainLow = 1f
        currentGainHigh = 1f
    }

    private fun pushFarFrame(
        frame16k: FloatArray,
        highBandPower: Float,
    ) {
        System.arraycopy(farHistory16k, FRAME_16K, farHistory16k, 0, HISTORY_16K_LEN - FRAME_16K)
        System.arraycopy(frame16k, 0, farHistory16k, HISTORY_16K_LEN - FRAME_16K, FRAME_16K)

        System.arraycopy(farHistory4k, FRAME_4K, farHistory4k, 0, HISTORY_4K_LEN - FRAME_4K)
        val dstOffset = HISTORY_4K_LEN - FRAME_4K
        for (k in 0 until FRAME_4K) {
            val base = k * 4
            val avg = 0.25f * (frame16k[base] + frame16k[base + 1] + frame16k[base + 2] + frame16k[base + 3])
            val pre = avg - PRE_EMPHASIS * farPreEmphPrev
            farPreEmphPrev = avg
            farHistory4k[dstOffset + k] = pre
        }

        // Each 10 ms frame shifts two 5 ms bins in the high-band power delay line.
        for (i in farHighBandHistory.lastIndex downTo 2) {
            farHighBandHistory[i] = farHighBandHistory[i - 2]
        }
        farHighBandHistory[1] = highBandPower
        farHighBandHistory[0] = highBandPower
    }

    private fun updateDelayEstimate(mic4kEnergy: Float) {
        corrMicEnergy = CORR_SMOOTH * corrMicEnergy + (1f - CORR_SMOOTH) * max(mic4kEnergy, 1e-8f)
        if (mic4kEnergy < 1e-7f) return

        val newestStart4k = HISTORY_4K_LEN - FRAME_4K
        var bestBin = lockedLagBin
        var bestScore = -1f
        var currentBinScore = 0f

        for (bin in 0 until NUM_LAG_BINS) {
            val offset4k = newestStart4k - bin * LAG_STEP_SAMPLES_4K
            var cross = 0f
            var farE = 0f
            for (k in 0 until FRAME_4K) {
                val f = farHistory4k[offset4k + k]
                cross += mic4k[k] * f
                farE += f * f
            }
            val smoothedCross = CORR_SMOOTH * corrMicFar[bin] + (1f - CORR_SMOOTH) * cross
            val smoothedFarE = CORR_SMOOTH * corrFarEnergy[bin] + (1f - CORR_SMOOTH) * farE
            corrMicFar[bin] = smoothedCross
            corrFarEnergy[bin] = smoothedFarE

            val denom = sqrt(corrMicEnergy * max(smoothedFarE, 1e-8f)) + 1e-7f
            val normCorr = if (smoothedFarE > 1e-6f) abs(smoothedCross) / denom else 0f
            if (bin == lockedLagBin) currentBinScore = normCorr
            if (normCorr > bestScore) {
                bestScore = normCorr
                bestBin = bin
            }
        }

        if (bestScore >= MIN_LOCK_CORRELATION) {
            val shouldSwitch = !delayLocked || (bestBin != lockedLagBin && bestScore > currentBinScore * LAG_SWITCH_HYSTERESIS + 0.04f)
            if (shouldSwitch) {
                val deltaBins = bestBin - lockedLagBin
                if (delayLocked && deltaBins != 0) {
                    shiftWeights(deltaBins * LAG_STEP_SAMPLES_16K)
                }
                lockedLagBin = bestBin
                delayLocked = true
            }
        }
    }

    private fun shiftWeights(deltaSamples16k: Int) {
        if (abs(deltaSamples16k) >= FILTER_TAPS_16K) {
            weights.fill(0f)
            return
        }
        if (deltaSamples16k > 0) {
            // Lag increased -> impulse moved earlier in weight index (shift left).
            val keep = FILTER_TAPS_16K - deltaSamples16k
            System.arraycopy(weights, deltaSamples16k, weights, 0, keep)
            weights.fill(0f, keep, FILTER_TAPS_16K)
        } else if (deltaSamples16k < 0) {
            val shift = -deltaSamples16k
            val keep = FILTER_TAPS_16K - shift
            System.arraycopy(weights, 0, weights, shift, keep)
            weights.fill(0f, 0, shift)
        }
    }

    private fun framePower(
        buffer: FloatArray,
        offset: Int,
        count: Int,
    ): Float {
        var sum = 0f
        for (i in 0 until count) {
            val v = buffer[offset + i]
            sum += v * v
        }
        return sum / count
    }

    private companion object {
        const val FRAME_48K = 480
        const val FRAME_16K = 160
        const val FRAME_4K = 40

        const val LAG_STEP_MS = 5
        const val LAG_STEP_SAMPLES_16K = 80
        const val LAG_STEP_SAMPLES_4K = 20
        const val MAX_LAG_BINS = 80 // 80 * 5 ms = 400 ms maximum acoustic + buffer delay
        const val NUM_LAG_BINS = MAX_LAG_BINS + 1
        const val DEFAULT_LAG_BIN = 8 // 40 ms initial prior

        const val FILTER_TAPS_16K = 640 // 40 ms adaptive linear filter at 16 kHz
        const val FILTER_LEAD_SAMPLES_16K = 80 // 5 ms lead before locked coarse lag
        const val MAX_OFFSET_16K = MAX_LAG_BINS * LAG_STEP_SAMPLES_16K
        const val HISTORY_16K_LEN = MAX_OFFSET_16K + FILTER_TAPS_16K + FRAME_16K
        const val HISTORY_4K_LEN = MAX_LAG_BINS * LAG_STEP_SAMPLES_4K + FRAME_4K

        const val PCM16_TO_FLOAT = 1f / 32768f
        const val FLOAT_TO_PCM16 = 32768f
        const val ONE_THIRD = 1f / 3f
        const val TWO_THIRDS = 2f / 3f

        const val PRE_EMPHASIS = 0.88f
        const val BAND_SPLIT_ALPHA = 0.42f
        const val CORR_SMOOTH = 0.88f
        const val MIN_LOCK_CORRELATION = 0.30f
        const val LAG_SWITCH_HYSTERESIS = 1.15f

        const val NLMS_MU = 0.32f
        const val NLMS_REGULARIZATION = 1e-4f
        const val MIN_ADAPT_NORM = 2e-4f
        const val WEIGHT_LEAKAGE = 0.9999f
        const val MAX_WEIGHT_NORM_SQ = 6.0f

        const val INITIAL_COUPLING_RATIO = 0.40f
        const val MIN_COUPLING_RATIO = 0.02f
        const val MAX_COUPLING_RATIO = 2.0f
        const val REVERB_DECAY = 0.78f
        const val ACTIVE_FAR_THRESHOLD = 1e-6f
        const val HANGOVER_FRAMES = 16 // 160 ms reverberation tail hangover

        const val NONLINEAR_THD_POWER_RATIO = 0.14f
        const val NONLINEAR_HIGH_HARMONIC_RATIO = 0.18f
        const val OVER_SUBTRACTION = 2.4f
        const val ECHO_GATE_FLOOR = 2.5e-5f
        const val DOUBLE_TALK_RESIDUAL_RATIO = 2.8f
        const val DOUBLE_TALK_MIC_RATIO = 2.4f
        const val NEAR_SPEECH_ABS_FLOOR = 6e-5f

        const val MIN_GAIN_SINGLE_TALK = 0.0012f // ~ -58 dB residual suppression on speaker echo
        const val MIN_GAIN_DOUBLE_TALK = 0.22f
        const val GAIN_ATTACK_STEP = 0.06f // fast opening on near-end speech onset
        const val GAIN_RELEASE_STEP = 0.025f // smooth closing into echo suppression
    }
}
