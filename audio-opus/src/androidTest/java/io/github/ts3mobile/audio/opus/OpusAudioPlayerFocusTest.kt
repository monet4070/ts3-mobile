package io.github.ts3mobile.audio.opus

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class OpusAudioPlayerFocusTest {
    @Test
    fun frameAdmissionContinuesWhilePreviousOutputIsBeingMuted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val muteEntered = CountDownLatch(1)
        val releaseMute = CountDownLatch(1)
        val head = AtomicLong()
        val output =
            object : PlaybackOutput {
                override val playbackHead get() = head.get()

                override fun muteImmediately() {
                    muteEntered.countDown()
                    check(releaseMute.await(5, TimeUnit.SECONDS))
                }

                override fun start() = Unit

                override fun discard() = Unit

                override fun close() = Unit

                override fun write(
                    samples: ShortArray,
                    offset: Int,
                    count: Int,
                ): Int {
                    head.addAndGet(count.toLong())
                    return count
                }
            }
        val encoded = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        OpusAudioPlayer(context, reference = null, outputFactory = { output }).use { player ->
            player.start()
            submitBurst(player, encoded)
            assertTrue(waitUntil { player.status == PlaybackStatus.PLAYING })
            val changeProfile = FutureTask { player.setReceiveDelayProfile(ReceiveDelayProfile.STABILITY) }
            Thread(changeProfile, "fixture-change-profile").start()
            try {
                assertTrue(muteEntered.await(2, TimeUnit.SECONDS))
                val submit = FutureTask { player.submit(VoiceFrame(TEST_CLIENT_ID, 6, VoiceCodec.OPUS_VOICE, encoded, false)) }
                Thread(submit, "fixture-receive-frame").start()
                submit.get(2, TimeUnit.SECONDS)
            } finally {
                releaseMute.countDown()
                changeProfile.get(5, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun closeRejectsAStartThatResumesAfterConfigurationWasRead() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val player = OpusAudioPlayer(instrumentation.targetContext)
        val configured = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val start =
            FutureTask {
                val profile = ReceiveDelayProfile.STABILITY
                configured.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                player.start(profile)
            }
        Thread(start, "fixture-late-playback-start").start()
        try {
            assertTrue(configured.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { player.close() }
            resume.countDown()
            start.get(5, TimeUnit.SECONDS)
            assertEquals(0L, player.takeReceiveDiagnostics().generation)
            assertEquals(PlaybackStatus.STOPPED, player.status)
            OpusAudioPlayer(instrumentation.targetContext).use { replacement ->
                replacement.start()
                assertEquals(1L, replacement.takeReceiveDiagnostics().generation)
            }
        } finally {
            resume.countDown()
            player.close()
        }
    }

    @Test
    fun bluetoothSelectionBlocksActualSpeakerUntilAnExplicitRouteChangeAndFreshVoice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        val baseline = activeVoicePlaybackCount(audioManager)
        val speaker = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val bluetooth = AudioRouteOption(Int.MAX_VALUE, AudioRouteKind.BLUETOOTH)
        val encoded = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        OpusAudioPlayer(context).use { player ->
            player.updateRouting(AudioRoutingState(routes = listOf(bluetooth), selectedRouteId = bluetooth.id), null)
            player.start()
            submitBurst(player, encoded)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baseline })
            Thread.sleep(EMPTY_OUTPUT_OBSERVATION_MS)
            assertEquals(PlaybackStatus.BUFFERING, player.status)
            player.updateRouting(
                AudioRoutingState(routes = listOf(AudioRouteOption(speaker.id, AudioRouteKind.SPEAKER)), selectedRouteId = speaker.id),
                null,
            )
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) <= baseline })
            Thread.sleep(EMPTY_OUTPUT_OBSERVATION_MS)
            assertEquals(baseline, activeVoicePlaybackCount(audioManager))
            submitBurst(player, encoded)
            assertTrue(waitUntil { player.status == PlaybackStatus.PLAYING })
        }
    }

    @Test
    fun mutingDiscardsQueuedSpeechAndUnmutingRequiresFreshFrames() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        val baseline = activeVoicePlaybackCount(audioManager)
        val encoded = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        OpusAudioPlayer(context).use { player ->
            player.start()
            submitBurst(player, encoded)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baseline })
            player.setMuted(true)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) <= baseline })
            submitBurst(player, encoded)
            player.setMuted(false)
            Thread.sleep(EMPTY_OUTPUT_OBSERVATION_MS)
            assertEquals(baseline, activeVoicePlaybackCount(audioManager))
            submitBurst(player, encoded)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baseline })
        }
    }

    @Test
    fun explicitRouteChangesDiscardTheOldOutputAndFreshVoiceCanResume() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        val baseline = activeVoicePlaybackCount(audioManager)
        val speaker =
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { device ->
                device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
        val encoded = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        OpusAudioPlayer(context).use { player ->
            player.start()
            submitBurst(player, encoded)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baseline })
            player.setPreferredDevice(speaker)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) <= baseline })
            submitBurst(player, encoded)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baseline })
            player.setPreferredDevice(null)
            assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) <= baseline })
        }
    }

    @Test
    fun repeatedStopAndRestartRetiresThePreviousOutputBeforeStartingAnother() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        val baselineActiveTracks = activeVoicePlaybackCount(audioManager)
        val encodedSilence = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        OpusAudioPlayer(context).use { player ->
            repeat(INTERRUPTION_CYCLES) {
                player.start()
                repeat(6) { packetId ->
                    player.submit(VoiceFrame(TEST_CLIENT_ID, packetId, VoiceCodec.OPUS_VOICE, encodedSilence, false))
                }
                assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) > baselineActiveTracks })
                player.stop()
                assertTrue(waitUntil { activeVoicePlaybackCount(audioManager) <= baselineActiveTracks })
            }
        }
    }

    @Test
    fun voiceStartsWithoutInterruptingAnExistingMediaFocusOwner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audioManager = context.getSystemService(AudioManager::class.java)
        val encodedSilence = NativeOpusEncoder().use { it.encode(ShortArray(OPUS_FRAME_SAMPLES)) }
        val focusLoss = CountDownLatch(1)
        val mediaFocus =
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { change -> if (change < 0) focusLoss.countDown() }
                .build()

        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audioManager.requestAudioFocus(mediaFocus))
            OpusAudioPlayer(context).use { player ->
                player.start()
                submitBurst(player, encodedSilence)
                assertTrue("Voice did not play alongside media", waitUntil { player.status == PlaybackStatus.PLAYING })
                assertTrue("TS3 interrupted the media focus owner", !focusLoss.await(FOCUS_OBSERVATION_MS, TimeUnit.MILLISECONDS))
            }
        } finally {
            audioManager.abandonAudioFocusRequest(mediaFocus)
        }
    }

    private fun activeVoicePlaybackCount(audioManager: AudioManager): Int =
        audioManager.activePlaybackConfigurations.count { configuration ->
            configuration.audioAttributes.usage == AudioAttributes.USAGE_MEDIA &&
                configuration.audioAttributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
        }

    private fun submitBurst(
        player: OpusAudioPlayer,
        encoded: ByteArray,
    ) {
        repeat(6) { packetId ->
            player.submit(VoiceFrame(TEST_CLIENT_ID, packetId, VoiceCodec.OPUS_VOICE, encoded, false))
        }
    }

    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + WAIT_TIMEOUT_MS * NANOS_PER_MILLISECOND
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(POLL_INTERVAL_MS)
        }
        return condition()
    }

    private companion object {
        const val TEST_CLIENT_ID = 7
        const val OPUS_FRAME_SAMPLES = 960
        const val INTERRUPTION_CYCLES = 5
        const val WAIT_TIMEOUT_MS = 2_000L
        const val POLL_INTERVAL_MS = 20L
        const val FOCUS_OBSERVATION_MS = 500L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val EMPTY_OUTPUT_OBSERVATION_MS = 150L
    }
}
