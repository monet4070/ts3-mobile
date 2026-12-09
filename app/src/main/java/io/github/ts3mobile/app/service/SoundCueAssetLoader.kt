package io.github.ts3mobile.app.service

import android.content.Context
import android.content.res.Resources
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.SoundCueStyle
import io.github.ts3mobile.audio.opus.EarconSynthesizer
import io.github.ts3mobile.audio.opus.OggOpusDecoder
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import java.io.IOException
import kotlin.math.abs

/** Resolves 48 kHz mono PCM for either the built-in English female voice pack or compact synthesized tones. */
internal class SoundCueAssetLoader(private val context: Context) {
    fun cacheKey(
        event: FeedbackEvent,
        style: SoundCueStyle,
    ): String = "${style.name}:${event.name}"

    fun loadPcm(
        event: FeedbackEvent,
        style: SoundCueStyle,
    ): ShortArray {
        if (style == SoundCueStyle.COMPACT_TONES) {
            return EarconSynthesizer.synthesize(event.toEarconTone())
        }
        return when (event) {
            FeedbackEvent.PTT_START -> EarconSynthesizer.synthesizeMicClick(start = true)
            FeedbackEvent.PTT_STOP -> EarconSynthesizer.synthesizeMicClick(start = false)
            FeedbackEvent.CONNECTED -> decodeVoice(R.raw.cue_voice_connected, event)
            FeedbackEvent.RECONNECT_LOST -> decodeVoice(R.raw.cue_voice_connection_lost, event)
            FeedbackEvent.RECONNECT_RESTORED -> decodeVoice(R.raw.cue_voice_reconnected, event)
            FeedbackEvent.CHANNEL_SWITCHED -> decodeVoice(R.raw.cue_voice_channel_switched, event)
            FeedbackEvent.CHANNEL_MEMBER_JOIN -> decodeVoice(R.raw.cue_voice_user_joined, event)
            FeedbackEvent.CHANNEL_MEMBER_LEAVE -> decodeVoice(R.raw.cue_voice_user_left, event)
            FeedbackEvent.POKE_RECEIVED -> decodeVoice(R.raw.cue_voice_poked, event)
            FeedbackEvent.SAFETY_MUTE -> EarconSynthesizer.synthesize(event.toEarconTone())
        }
    }

    private fun decodeVoice(
        resId: Int,
        fallbackEvent: FeedbackEvent,
    ): ShortArray =
        try {
            val encoded = context.resources.openRawResource(resId).use { it.readBytes() }
            val decoded = trimLeadingSilence(OggOpusDecoder.decode(encoded))
            if (decoded.isNotEmpty()) decoded else EarconSynthesizer.synthesize(fallbackEvent.toEarconTone())
        } catch (error: IOException) {
            System.err.println("TS3_AUDIO: failed to read voice cue: ${error.sanitizedFailureTypes()}")
            EarconSynthesizer.synthesize(fallbackEvent.toEarconTone())
        } catch (error: Resources.NotFoundException) {
            System.err.println("TS3_AUDIO: missing voice cue resource: ${error.sanitizedFailureTypes()}")
            EarconSynthesizer.synthesize(fallbackEvent.toEarconTone())
        } catch (error: RuntimeException) {
            System.err.println("TS3_AUDIO: failed to decode voice cue: ${error.sanitizedFailureTypes()}")
            EarconSynthesizer.synthesize(fallbackEvent.toEarconTone())
        }
}

private const val LEADING_SILENCE_THRESHOLD = 320
private const val LEADING_PRE_ROLL_SAMPLES = EarconSynthesizer.SAMPLE_RATE_HZ / 500 // 2 ms
private const val LEADING_FADE_IN_SAMPLES = EarconSynthesizer.SAMPLE_RATE_HZ / 1000 // 1 ms

/** Trims leading digital silence from decoded voice cues while keeping a short pre-roll and click-free fade-in. */
internal fun trimLeadingSilence(pcm: ShortArray): ShortArray {
    val onset = pcm.indexOfFirst { abs(it.toInt()) >= LEADING_SILENCE_THRESHOLD }
    if (onset <= LEADING_PRE_ROLL_SAMPLES) return pcm
    val start = onset - LEADING_PRE_ROLL_SAMPLES
    val trimmed = pcm.copyOfRange(start, pcm.size)
    val fadeLength = minOf(LEADING_FADE_IN_SAMPLES, trimmed.size)
    for (index in 0 until fadeLength) {
        trimmed[index] = (trimmed[index] * index / fadeLength).toShort()
    }
    return trimmed
}
