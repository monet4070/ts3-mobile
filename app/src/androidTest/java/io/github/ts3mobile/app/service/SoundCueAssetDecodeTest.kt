package io.github.ts3mobile.app.service

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.SoundCueStyle
import io.github.ts3mobile.audio.opus.EarconSynthesizer
import io.github.ts3mobile.audio.opus.OggOpusDecoder
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SoundCueAssetDecodeTest {
    @Test
    fun allBundledClassicEnglishVoiceAssetsDecodeCleanlyViaNativeOpus() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val loader = SoundCueAssetLoader(context)
        val voiceEvents =
            listOf(
                FeedbackEvent.CONNECTED,
                FeedbackEvent.RECONNECT_LOST,
                FeedbackEvent.RECONNECT_RESTORED,
                FeedbackEvent.CHANNEL_SWITCHED,
                FeedbackEvent.CHANNEL_MEMBER_JOIN,
                FeedbackEvent.CHANNEL_MEMBER_LEAVE,
                FeedbackEvent.POKE_RECEIVED,
            )

        for (event in voiceEvents) {
            val pcm = loader.loadPcm(event, SoundCueStyle.CLASSIC_VOICE)
            val durationMs = (pcm.size * 1000.0) / OggOpusDecoder.SAMPLE_RATE_HZ
            assertTrue("$event voice cue duration $durationMs ms should be 400..2500 ms", durationMs in 400.0..2500.0)
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$event voice cue peak $peak should be audible", peak > 3000)
            assertTrue("$event voice cue peak $peak should avoid clipping", peak < (Short.MAX_VALUE * 0.75).toInt())
            val onsetSample = pcm.indexOfFirst { abs(it.toInt()) >= 320 }
            val onsetMs = (onsetSample * 1000.0) / OggOpusDecoder.SAMPLE_RATE_HZ
            assertTrue("$event voice cue onset $onsetMs ms should have leading silence trimmed", onsetMs in 0.0..5.0)
        }

        // PTT start/stop use crisp synthesized mic clicks even in CLASSIC_VOICE style.
        for (event in listOf(FeedbackEvent.PTT_START, FeedbackEvent.PTT_STOP)) {
            val pcm = loader.loadPcm(event, SoundCueStyle.CLASSIC_VOICE)
            val durationMs = (pcm.size * 1000.0) / EarconSynthesizer.SAMPLE_RATE_HZ
            assertTrue("$event mic click duration $durationMs ms should be 15..35 ms", durationMs in 15.0..35.0)
        }
    }
}
