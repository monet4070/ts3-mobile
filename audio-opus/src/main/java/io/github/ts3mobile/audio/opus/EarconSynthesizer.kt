package io.github.ts3mobile.audio.opus

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

enum class EarconTone {
    PTT_START,
    PTT_STOP,
    SAFETY_MUTE,
    CONNECTED,
    RECONNECT_LOST,
    RECONNECT_RESTORED,
    CHANNEL_SWITCHED,
    CHANNEL_JOIN,
    CHANNEL_LEAVE,
    POKE_RECEIVED,
}

/**
 * Pure JVM PCM synthesizer for short, gentle 48 kHz mono earcons and classic PTT radio clicks.
 * Keeps synthesized audio assets zero-dependency and strictly bounded in amplitude and duration.
 */
object EarconSynthesizer {
    const val SAMPLE_RATE_HZ = 48_000
    private const val MAX_AMPLITUDE = 0.22

    fun synthesize(tone: EarconTone): ShortArray =
        when (tone) {
            EarconTone.PTT_START -> glide(durationMs = 45, startHz = 660.0, endHz = 900.0, gain = 0.18, triangle = true)
            EarconTone.PTT_STOP -> glide(durationMs = 45, startHz = 520.0, endHz = 380.0, gain = 0.14, triangle = true)
            EarconTone.SAFETY_MUTE ->
                concat(
                    glide(durationMs = 80, startHz = 520.0, endHz = 440.0, gain = 0.18, triangle = false),
                    silence(durationMs = 35),
                    glide(durationMs = 110, startHz = 420.0, endHz = 340.0, gain = 0.18, triangle = false),
                )
            EarconTone.CONNECTED ->
                concat(
                    glide(durationMs = 60, startHz = 523.0, endHz = 523.0, gain = 0.14, triangle = false),
                    silence(durationMs = 18),
                    glide(durationMs = 95, startHz = 784.0, endHz = 784.0, gain = 0.15, triangle = false),
                )
            EarconTone.RECONNECT_LOST -> glide(durationMs = 95, startHz = 520.0, endHz = 390.0, gain = 0.16, triangle = false)
            EarconTone.RECONNECT_RESTORED ->
                concat(
                    glide(durationMs = 70, startHz = 440.0, endHz = 440.0, gain = 0.15, triangle = false),
                    silence(durationMs = 20),
                    glide(durationMs = 110, startHz = 660.0, endHz = 660.0, gain = 0.15, triangle = false),
                )
            EarconTone.CHANNEL_SWITCHED -> glide(durationMs = 75, startHz = 523.0, endHz = 659.0, gain = 0.14, triangle = false)
            EarconTone.CHANNEL_JOIN ->
                concat(
                    glide(durationMs = 60, startHz = 587.0, endHz = 587.0, gain = 0.12, triangle = false),
                    silence(durationMs = 15),
                    glide(durationMs = 85, startHz = 784.0, endHz = 784.0, gain = 0.12, triangle = false),
                )
            EarconTone.CHANNEL_LEAVE ->
                concat(
                    glide(durationMs = 60, startHz = 659.0, endHz = 659.0, gain = 0.12, triangle = false),
                    silence(durationMs = 15),
                    glide(durationMs = 85, startHz = 494.0, endHz = 494.0, gain = 0.12, triangle = false),
                )
            EarconTone.POKE_RECEIVED ->
                concat(
                    glide(durationMs = 55, startHz = 880.0, endHz = 880.0, gain = 0.16, triangle = false),
                    silence(durationMs = 28),
                    glide(durationMs = 65, startHz = 1046.0, endHz = 1046.0, gain = 0.16, triangle = false),
                )
        }

    /** Crisp, subtle ~24 ms mechanical-switch radio click for PTT press/release. */
    fun synthesizeMicClick(start: Boolean): ShortArray {
        val durationMs = if (start) 24 else 28
        val sampleCount = (SAMPLE_RATE_HZ * durationMs) / 1000
        val out = ShortArray(sampleCount)
        val highHz = if (start) 3_350.0 else 2_150.0
        val midHz = if (start) 2_100.0 else 1_450.0
        val lowHz = if (start) 1_180.0 else 880.0
        val peakGain = if (start) 0.16 else 0.13
        val attackSamples = (SAMPLE_RATE_HZ * 0.8 / 1000.0).toInt().coerceAtLeast(1)
        val tailSamples = (SAMPLE_RATE_HZ * 4) / 1000
        var highPhase = 0.0
        var midPhase = 0.0
        var lowPhase = 0.0
        for (i in 0 until sampleCount) {
            val progress = i.toDouble() / (sampleCount - 1)
            val chirp = 1.0 - 0.18 * progress
            highPhase += 2.0 * PI * (highHz * chirp) / SAMPLE_RATE_HZ
            midPhase += 2.0 * PI * (midHz * chirp) / SAMPLE_RATE_HZ
            lowPhase += 2.0 * PI * lowHz / SAMPLE_RATE_HZ
            val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
            val fastDecay = exp(-14.0 * progress)
            val bodyDecay = exp(-7.5 * progress)
            val remaining = sampleCount - 1 - i
            val tail = if (remaining < tailSamples) remaining.toDouble() / tailSamples else 1.0
            val wave =
                0.50 * sin(highPhase) * fastDecay +
                    0.35 * sin(midPhase) * bodyDecay +
                    0.15 * sin(lowPhase) * fastDecay
            val sample = (wave * peakGain * attack * tail * Short.MAX_VALUE).toInt()
            out[i] = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun silence(durationMs: Int): ShortArray = ShortArray((SAMPLE_RATE_HZ * durationMs) / 1000)

    private fun glide(
        durationMs: Int,
        startHz: Double,
        endHz: Double,
        gain: Double,
        triangle: Boolean,
    ): ShortArray {
        val sampleCount = (SAMPLE_RATE_HZ * durationMs) / 1000
        val out = ShortArray(sampleCount)
        val clampedGain = gain.coerceIn(0.0, MAX_AMPLITUDE)
        val attackSamples = (SAMPLE_RATE_HZ * 6) / 1000
        val releaseSamples = (SAMPLE_RATE_HZ * 14) / 1000
        var phase = 0.0
        for (i in 0 until sampleCount) {
            val progress = if (sampleCount > 1) i.toDouble() / (sampleCount - 1) else 0.0
            val freq = startHz + (endHz - startHz) * progress
            phase += 2.0 * PI * freq / SAMPLE_RATE_HZ
            val wave =
                if (triangle) {
                    val norm = (phase / (2.0 * PI)) % 1.0
                    4.0 * abs(norm - 0.5) - 1.0
                } else {
                    sin(phase)
                }
            val attack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
            val remaining = sampleCount - 1 - i
            val release = if (remaining < releaseSamples) remaining.toDouble() / releaseSamples else 1.0
            val envelope = minOf(attack, release).coerceIn(0.0, 1.0)
            val sample = (wave * clampedGain * envelope * Short.MAX_VALUE).toInt()
            out[i] = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun concat(vararg parts: ShortArray): ShortArray {
        val total = parts.sumOf { it.size }
        val result = ShortArray(total)
        var offset = 0
        for (part in parts) {
            part.copyInto(result, offset)
            offset += part.size
        }
        return result
    }
}
