package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpeechPlayoutAdjustmentTest {
    @Test fun voicedSplicePreservesTickSizeAndReleasesOnlyConsumedSamples() {
        val buffer = SpeechBuffer()
        val original = signal(1_920)
        buffer.add(original)
        val adjustment = SpeechPlayoutAdjustment(buffer.stats)
        assertTrue(adjustment.waitForPacket(buffer.pcm, 10, 1, 0, 70))
        val expanded = adjustment.read(buffer.pcm, 480, 0)
        val extraSamples = buffer.stats.expandedSpeechSamples.get().toInt()
        assertEquals(480, expanded.size)
        assertTrue(extraSamples in 190..210)
        assertEquals(original.size - 480 + extraSamples, buffer.budget.samples(1))
        assertTrue(peakStep(expanded) < 470)

        val compressed = adjustment.read(buffer.pcm, 480, 300_000_000L)
        assertEquals(480, compressed.size)
        assertTrue(buffer.stats.compressedSpeechSamples.get() in 190..extraSamples.toLong())
        assertTrue(adjustment.extraDelayMs <= 1)
        assertTrue(peakStep(compressed) < 470)
    }

    @Test fun insufficientHeadroomLargeLossOrUnusablePcmNeverSchedulesASplice() {
        val buffer = SpeechBuffer()
        val original = signal(960)
        buffer.add(original, speech = false)
        buffer.add(original)
        val adjustment = SpeechPlayoutAdjustment(buffer.stats)
        assertFalse(adjustment.waitForPacket(buffer.pcm, 10, 1, 0, 70))
        assertArrayEquals(original, adjustment.read(buffer.pcm, 960, 0))
        assertFalse(adjustment.waitForPacket(buffer.pcm, 10, 1, 0, 0))
        assertFalse(adjustment.waitForPacket(buffer.pcm, 10, 2, 0, 70))
        buffer.pcm.clear()
        buffer.add(ShortArray(960))
        assertFalse(adjustment.waitForPacket(buffer.pcm, 10, 1, 0, 70))
    }

    @Test fun expansionIsBoundedAndResetDoesNotReplayPreviouslyPreviewedSamples() {
        val buffer = SpeechBuffer()
        val adjustment = SpeechPlayoutAdjustment(buffer.stats)
        repeat(20) { index ->
            buffer.pcm.clear()
            buffer.add(signal(960))
            if (adjustment.waitForPacket(buffer.pcm, 10, 1, index * 10_000_000L, 70)) {
                assertEquals(480, adjustment.read(buffer.pcm, 480, index * 10_000_000L).size)
            }
        }
        assertTrue(buffer.stats.expandedSpeechSamples.get() in 1..480)
        assertTrue(adjustment.waitForPacket(buffer.pcm, 11, 1, 200_000_000L, 70))
        adjustment.reset()
        buffer.pcm.clear()
        buffer.add(ShortArray(480) { 9 })
        assertEquals(0, adjustment.extraDelayMs)
        assertArrayEquals(ShortArray(480) { 9 }, adjustment.read(buffer.pcm, 480, 210_000_000L))
        assertEquals(0, buffer.budget.samples(1))
    }

    private class SpeechBuffer {
        val budget = ReceiveMediaBudget()
        val stats = budget.stats
        val pcm = ReceivePcmBuffer(stats)

        fun add(
            samples: ShortArray,
            speech: Boolean = true,
        ) = pcm.add(samples, checkNotNull(budget.reserve(1, samples.size, 0, 0L)), 0L, speech)
    }

    private fun signal(samples: Int) = ShortArray(samples) { (8_000 * sin(2 * PI * it / 200)).toInt().toShort() }

    private fun peakStep(samples: ShortArray) = (1 until samples.size).maxOf { index -> abs(samples[index] - samples[index - 1]) }
}
