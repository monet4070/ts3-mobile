package io.github.ts3mobile.app.service

import io.github.ts3mobile.audio.opus.EarconSynthesizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SoundCueAssetLoaderTest {
    @Test
    fun trimLeadingSilenceRemovesDeadAirWhilePreservingPreRollAndFadeIn() {
        val leadingSilence = EarconSynthesizer.SAMPLE_RATE_HZ / 20 // 50 ms
        val preRoll = EarconSynthesizer.SAMPLE_RATE_HZ / 500 // 2 ms
        val pcm = ShortArray(leadingSilence + 1_000)
        for (i in (leadingSilence - 20) until leadingSilence) {
            pcm[i] = 150 // soft pre-onset breath below -40 dBFS threshold
        }
        for (i in leadingSilence until pcm.size) {
            pcm[i] = 4_000
        }

        val trimmed = trimLeadingSilence(pcm)
        assertEquals(1_000 + preRoll, trimmed.size)
        assertEquals(0, trimmed[0].toInt())
        val firstLoud = trimmed.indexOfFirst { abs(it.toInt()) >= 320 }
        assertEquals(preRoll, firstLoud)
        assertEquals(4_000, trimmed[preRoll].toInt())
    }

    @Test
    fun trimLeadingSilenceLeavesAlreadyImmediateOrSilentClipsUnchanged() {
        val immediate = ShortArray(400) { if (it >= 20) 2_000 else 0 }
        assertSame(immediate, trimLeadingSilence(immediate))

        val silent = ShortArray(2_000) { 10 }
        assertSame(silent, trimLeadingSilence(silent))
        assertTrue(trimLeadingSilence(ShortArray(0)).isEmpty())
    }
}
