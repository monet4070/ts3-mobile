package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EarconSynthesizerTest {
    @Test
    fun allEarconsAreNonEmptyBoundedDurationAndGentleAmplitude() {
        for (tone in EarconTone.entries) {
            val pcm = EarconSynthesizer.synthesize(tone)
            assertTrue("$tone should have samples", pcm.isNotEmpty())
            val durationMs = (pcm.size * 1000.0) / EarconSynthesizer.SAMPLE_RATE_HZ
            assertTrue("$tone duration $durationMs ms should be 30..260 ms", durationMs in 30.0..260.0)
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$tone peak $peak should be audible", peak > 1000)
            assertTrue("$tone peak $peak should stay gentle (< 25% FS)", peak < (Short.MAX_VALUE * 0.25).toInt())
        }
    }

    @Test
    fun micClicksAreCrispBoundedAndDistinctForStartAndStop() {
        val start = EarconSynthesizer.synthesizeMicClick(start = true)
        val stop = EarconSynthesizer.synthesizeMicClick(start = false)
        for ((label, pcm) in listOf("start" to start, "stop" to stop)) {
            val durationMs = (pcm.size * 1000.0) / EarconSynthesizer.SAMPLE_RATE_HZ
            assertTrue("mic click $label duration $durationMs ms should be 15..35 ms", durationMs in 15.0..35.0)
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("mic click $label peak $peak should be audible", peak > 1500)
            assertTrue("mic click $label peak $peak should stay gentle (< 25% FS)", peak < (Short.MAX_VALUE * 0.25).toInt())
        }
        assertTrue("start and stop clicks should differ", !start.contentEquals(stop))
    }
}
