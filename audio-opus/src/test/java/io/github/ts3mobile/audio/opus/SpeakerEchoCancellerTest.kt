package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

class SpeakerEchoCancellerTest {
    @Test fun nonlinearSpeakerEchoAcrossShortAndLongDelaysNeverOpensVolumeGateEvenThroughDrainTail() {
        for (delayMs in listOf(45, 165)) {
            val reference = SpeakerEchoReference()
            reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
            reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
            val canceller = SpeakerEchoCanceller(reference)
            var encodedPackets = 0
            var currentFrame = 0
            var currentNanos = 0L
            var rawSteadyEnergy = 0.0
            var cancelledSteadyEnergy = 0.0
            val pipeline =
                MicrophoneCapturePipeline(
                    denoise = { 0f },
                    encode = {
                        encodedPackets++
                        byteArrayOf(1)
                    },
                    stats = CaptureSessionStats(),
                    onConfiguration = {},
                    cancelEcho = { pcm, _ ->
                        canceller.processInPlace(
                            pcm = pcm,
                            echoCancellationEnabled = true,
                            inputDevice = ActualAudioDevice.BUILTIN_MIC,
                            nowNanos = currentNanos,
                        )
                        if (currentFrame >= 35) {
                            cancelledSteadyEnergy += energy(pcm)
                        }
                    },
                )
            val options =
                MicrophoneProcessingOptions(
                    settings =
                        MicrophoneSettings(
                            volumePercent = 150,
                            gateThresholdDb = -40,
                            noiseSuppression = false,
                            echoCancellation = true,
                        ),
                    volumeGate = true,
                )

            val totalFrames = 140 // 1.4 s simulation including 1.0 s talkspurt + 0.4 s post-drain echo tail
            val talkspurtFrames = 100
            val farStream = FloatArray(totalFrames * 480)
            for (frameIdx in 0 until talkspurtFrames) {
                val envelope = if (frameIdx % 28 in 0..21) 0.65f else 0.05f
                for (i in 0 until 480) {
                    val sampleIdx = frameIdx * 480 + i
                    val t = sampleIdx / 48_000.0
                    val raw =
                        0.48 * sin(2 * PI * 215.0 * t) +
                            0.32 * sin(2 * PI * 540.0 * t + 0.4) +
                            0.20 * sin(2 * PI * 1420.0 * t + 1.1) +
                            0.14 * sin(2 * PI * 2850.0 * t + 0.7)
                    farStream[sampleIdx] = (envelope * raw).toFloat()
                }
            }

            // Simulate SmartPA soft-clipping + multi-tap phone chassis/room impulse response at delayMs.
            val delaySamples = delayMs * 48
            val micEchoStream = ShortArray(totalFrames * 480)
            for (n in micEchoStream.indices) {
                var acc = 0.0
                val d0 = n - delaySamples
                if (d0 >= 0) acc += 0.52 * tanh(1.9 * farStream[d0])
                val d1 = n - (delaySamples + 190) // ~4 ms reflection
                if (d1 >= 0) acc += 0.21 * tanh(1.6 * farStream[d1])
                val d2 = n - (delaySamples + 620) // ~13 ms room reflection
                if (d2 >= 0) acc += 0.11 * farStream[d2]
                micEchoStream[n] = (acc * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
            }

            reference.start()
            for (frameIdx in 0 until totalFrames) {
                currentFrame = frameIdx
                currentNanos = frameIdx * 10_000_000L
                // Playback writes 20 ms bursts on even 10 ms ticks, then retires/drains at talkspurtFrames.
                if (frameIdx < talkspurtFrames && frameIdx % 2 == 0) {
                    val burst = ShortArray(960)
                    val base = frameIdx * 480
                    for (i in 0 until 960) {
                        burst[i] = (farStream[base + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                    reference.accepted(
                        samples = burst,
                        offset = 0,
                        count = 960,
                        firstFrame = base.toLong(),
                        acceptedAt = currentNanos,
                        timing = RenderTiming(currentNanos + (delayMs - 15).coerceAtLeast(0) * 1_000_000L, AudioTimingQuality.MEASURED),
                    )
                } else if (frameIdx == talkspurtFrames) {
                    // Natural end-of-talkspurt drain: loudspeaker acoustic tail is still arriving at mic!
                    reference.discard()
                }

                val micFrame = micEchoStream.copyOfRange(frameIdx * 480, (frameIdx + 1) * 480)
                if (frameIdx >= 35) {
                    rawSteadyEnergy += energy(micFrame)
                }
                pipeline.process(micFrame, options, revision = 0L)
                assertFalse("Echo at ${delayMs}ms opened VolumeGate at frame $frameIdx", pipeline.isSpeaking)
            }

            val attenuationDb = 10.0 * log10((rawSteadyEnergy + 1e-9) / (cancelledSteadyEnergy + 1e-9))
            assertTrue("Expected >= 35 dB speaker echo suppression at ${delayMs}ms, got $attenuationDb dB", attenuationDb >= 35.0)
            assertTrue("Expected zero transmitted echo packets at ${delayMs}ms, got $encodedPackets", encodedPackets == 0)
        }
    }

    @Test fun nearEndSpeechAndDoubleTalkPreserveNearEndVoiceEnergy() {
        val reference = SpeakerEchoReference()
        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
        val canceller = SpeakerEchoCanceller(reference)
        reference.start()

        val totalFrames = 100
        val delaySamples = 50 * 48 // 50 ms acoustic delay
        val farStream = FloatArray(totalFrames * 480)
        val nearStream = FloatArray(totalFrames * 480)
        for (n in farStream.indices) {
            val t = n / 48_000.0
            // Far-end plays for first 800 ms.
            if (n < 80 * 480) {
                farStream[n] = (0.35 * sin(2 * PI * 260.0 * t) + 0.20 * sin(2 * PI * 780.0 * t)).toFloat()
            }
            // Near-end user speaks louder starting at 400 ms (400..800 ms = double-talk, 800..1000 ms = near-end only).
            if (n >= 40 * 480) {
                nearStream[n] =
                    (0.55 * sin(2 * PI * 370.0 * t + 0.3) + 0.30 * sin(2 * PI * 1190.0 * t + 0.9)).toFloat()
            }
        }

        var doubleTalkNearRefEnergy = 0.0
        var doubleTalkOutputEnergy = 0.0
        var singleTalkNearRefEnergy = 0.0
        var singleTalkOutputEnergy = 0.0

        for (frameIdx in 0 until totalFrames) {
            val nowNanos = frameIdx * 10_000_000L
            if (frameIdx < 80 && frameIdx % 2 == 0) {
                val burst = ShortArray(960)
                val base = frameIdx * 480
                for (i in 0 until 960) {
                    burst[i] = (farStream[base + i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                }
                reference.accepted(
                    samples = burst,
                    offset = 0,
                    count = 960,
                    firstFrame = base.toLong(),
                    acceptedAt = nowNanos,
                    timing = RenderTiming(nowNanos + 35_000_000L, AudioTimingQuality.MEASURED),
                )
            } else if (frameIdx == 80) {
                reference.discard()
            }

            val micFrame = ShortArray(480)
            val nearOnlyFrame = ShortArray(480)
            for (i in 0 until 480) {
                val n = frameIdx * 480 + i
                val echo = if (n >= delaySamples) 0.38f * farStream[n - delaySamples] else 0f
                val near = nearStream[n]
                micFrame[i] = ((echo + near) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                nearOnlyFrame[i] = (near * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            }

            canceller.processInPlace(
                pcm = micFrame,
                echoCancellationEnabled = true,
                inputDevice = ActualAudioDevice.BUILTIN_MIC,
                nowNanos = nowNanos,
            )

            if (frameIdx in 45..79) {
                doubleTalkNearRefEnergy += energy(nearOnlyFrame)
                doubleTalkOutputEnergy += energy(micFrame)
            } else if (frameIdx in 86..99) {
                singleTalkNearRefEnergy += energy(nearOnlyFrame)
                singleTalkOutputEnergy += energy(micFrame)
            }
        }

        assertTrue(
            "Near-end speech during double-talk was over-suppressed",
            doubleTalkOutputEnergy >= 0.25 * doubleTalkNearRefEnergy,
        )
        assertTrue(
            "Near-end single-talk after speaker silence should pass nearly unattenuated",
            singleTalkOutputEnergy >= 0.80 * singleTalkNearRefEnergy,
        )
    }

    @Test fun personalHeadsetRoutesAndDisabledSettingBypassCancellerBitExactly() {
        val reference = SpeakerEchoReference()
        val canceller = SpeakerEchoCanceller(reference)
        reference.start()
        val burst = ShortArray(960) { 12_000 }
        reference.accepted(burst, 0, 960, 0L, 0L, RenderTiming(0L, AudioTimingQuality.MEASURED))

        val original = ShortArray(480) { ((it * 97) % 16_000 - 8_000).toShort() }

        // 1. Wired headset output route bypasses speaker echo cancellation bit-exactly.
        reference.updateSelectedOutputRoute(AudioRouteKind.WIRED, switching = false)
        val wiredCopy = original.copyOf()
        canceller.processInPlace(wiredCopy, echoCancellationEnabled = true, inputDevice = ActualAudioDevice.WIRED, nowNanos = 10_000_000L)
        assertArrayEquals(original, wiredCopy)

        // 2. Bluetooth SCO headset mic under SYSTEM output bypasses speaker echo cancellation.
        reference.updateSelectedOutputRoute(AudioRouteKind.SYSTEM, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SYSTEM)
        val btCopy = original.copyOf()
        canceller.processInPlace(
            btCopy,
            echoCancellationEnabled = true,
            inputDevice = ActualAudioDevice.BLUETOOTH_SCO,
            nowNanos = 20_000_000L,
        )
        assertArrayEquals(original, btCopy)

        // 3. Explicit echoCancellation = false bypasses speaker echo cancellation even on SPEAKER route.
        reference.updateSelectedOutputRoute(AudioRouteKind.SPEAKER, switching = false)
        reference.updateActiveOutputRoute(AudioRouteKind.SPEAKER)
        val disabledCopy = original.copyOf()
        canceller.processInPlace(
            disabledCopy,
            echoCancellationEnabled = false,
            inputDevice = ActualAudioDevice.BUILTIN_MIC,
            nowNanos = 30_000_000L,
        )
        assertArrayEquals(original, disabledCopy)
    }

    private fun energy(samples: ShortArray): Double {
        var sum = 0.0
        for (s in samples) {
            val f = s / 32768.0
            sum += f * f
        }
        return sum
    }
}
