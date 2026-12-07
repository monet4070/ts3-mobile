package io.github.ts3mobile.audio.opus

import kotlin.math.sqrt

internal class SpeechPlayoutAdjustment(private val stats: ReceiveStats) {
    private val preview = ShortArray(TICK + MAX_SHIFT)
    private var extension = 0
    private var gapSequence: Long? = null
    private var extensionForGap = 0
    private var recoveryAfter = 0L
    private var plannedExpansion = 0
    private var discontinuous = false
    val extraDelayMs: Int get() = (extension + SAMPLES_PER_MS - 1) / SAMPLES_PER_MS

    fun beginTick() {
        plannedExpansion = 0
    }

    fun waitForPacket(
        pcm: ReceivePcmBuffer,
        sequence: Long,
        gap: Long,
        now: Long,
        headroomMs: Int,
    ): Boolean {
        recoveryAfter = now + RECOVERY_NANOS
        if (sequence != gapSequence) {
            gapSequence = sequence
            extensionForGap = 0
        }
        if (gap != 1L || pcm.available > 4 * TICK) return false
        val limit = minOf(MAX_GAP_EXTENSION - extensionForGap, minOf(MAX_EXTENSION, headroomMs * SAMPLES_PER_MS) - extension)
        if (limit < MIN_SHIFT) return false
        val length = pcm.peekSpeech(preview)
        plannedExpansion = -matchedShift(length, minOf(limit, MAX_SHIFT), direction = -1)
        return plannedExpansion > 0
    }

    fun isContinuousSpeech(voice: Boolean): Boolean {
        val eligible = voice && !discontinuous
        discontinuous = false
        return eligible
    }

    fun markDiscontinuity() {
        beginTick()
        discontinuous = true
    }

    fun reset() {
        extension = 0
        gapSequence = null
        extensionForGap = 0
        recoveryAfter = 0
        markDiscontinuity()
    }

    fun read(
        pcm: ReceivePcmBuffer,
        maxSamples: Int,
        now: Long,
    ): ShortArray {
        val expansion = plannedExpansion
        plannedExpansion = 0
        if (maxSamples != TICK || (expansion == 0 && (extension < MIN_SHIFT || now < recoveryAfter || pcm.available < 3 * TICK))) {
            return pcm.read(maxSamples, now)
        }
        val length = pcm.peekSpeech(preview)
        val shift = if (expansion > 0) -expansion else matchedShift(length, minOf(extension, MAX_SHIFT), direction = 1)
        val consumed = TICK + shift
        if (shift == 0 || length < maxOf(consumed, SPLICE + OVERLAP)) return pcm.read(maxSamples, now)
        val source = pcm.read(consumed, now)
        if (source.size != consumed) return if (source.size <= maxSamples) source else source.copyOf(maxSamples)
        extension -= shift
        if (shift < 0) {
            extensionForGap -= shift
            stats.expandedSpeechSamples.addAndGet(-shift.toLong())
        } else {
            stats.compressedSpeechSamples.addAndGet(shift.toLong())
            recoveryAfter = now + COMPRESS_INTERVAL_NANOS
        }
        return ShortArray(TICK) { index ->
            when {
                index < SPLICE -> if (index < source.size) source[index] else preview[index]
                index >= SPLICE + OVERLAP -> source[index + shift]
                else -> {
                    val weight = index - SPLICE + 1
                    val original = if (index < source.size) source[index] else preview[index]
                    ((original * (OVERLAP - weight) + source[index + shift] * weight) / OVERLAP).toShort()
                }
            }
        }
    }

    private fun matchedShift(
        length: Int,
        limit: Int,
        direction: Int,
    ): Int {
        if (length < SPLICE + OVERLAP) return 0
        var bestScore = 0.88
        var bestShift = 0
        for (distance in MIN_SHIFT..limit step SEARCH_STEP) {
            val shift = distance * direction
            if (TICK + shift > length) continue
            var originalEnergy = 0.0
            var shiftedEnergy = 0.0
            var correlation = 0.0
            for (index in SPLICE until SPLICE + OVERLAP step CORRELATION_STRIDE) {
                val original = preview[index].toDouble()
                val shifted = preview[index + shift].toDouble()
                originalEnergy += original * original
                shiftedEnergy += shifted * shifted
                correlation += original * shifted
            }
            val energy = maxOf(originalEnergy, shiftedEnergy)
            if (energy < MIN_ENERGY || minOf(originalEnergy, shiftedEnergy) < energy * 0.5) continue
            val score = correlation / sqrt(originalEnergy * shiftedEnergy) - 0.04 * distance / MAX_SHIFT
            if (score > bestScore) {
                bestShift = shift
                bestScore = score
            }
        }
        return bestShift
    }

    private companion object {
        const val TICK = TalkerJitterPipeline.MIX_TICK_SAMPLES
        const val SAMPLES_PER_MS = 48
        const val SPLICE = 288
        const val OVERLAP = 96
        const val MIN_SHIFT = 48
        const val MAX_SHIFT = 288
        const val SEARCH_STEP = 4
        const val CORRELATION_STRIDE = 3
        const val MIN_ENERGY = 32_768
        const val MAX_GAP_EXTENSION = 480
        const val MAX_EXTENSION = 1_920
        const val RECOVERY_NANOS = 250_000_000L
        const val COMPRESS_INTERVAL_NANOS = 40_000_000L
    }
}
