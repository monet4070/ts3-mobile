package io.github.ts3mobile.app.service

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.audio.opus.AudioDeviceRouter
import io.github.ts3mobile.audio.opus.SYSTEM_AUDIO_ROUTE_ID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumeSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun staleUiCannotClearALaterSafetyMuteOrResumeAnUnrelatedSession() {
        instrumentation.withOfflineConnectedSession(publishNotification = false, awaitServiceShutdown = true) { service, binder ->
            instrumentation.runOnMainSync {
                // Deliver the same loss callback as the playback guard, without actual microphone or track I/O.
                val field = TeamSpeakService::class.java.getDeclaredField("audioRouter").apply { isAccessible = true }
                val router = field.get(service) as AudioDeviceRouter
                service.startAudioRouting()
                try {
                    val tile = (service.application as Ts3MobileApplication).quickTile
                    binder.setPlaybackMuted(true)
                    assertTrue(tile.requestMuteToggle())
                    assertFalse(binder.state.value.playbackMuted)
                    assertTrue(tile.requestMuteToggle())
                    val ordinary = binder.state.value
                    router.onBluetoothRouteLost()
                    assertFalse(tile.requestMuteToggle())
                    binder.setPlaybackMuted(false, ordinary)
                    assertTrue(binder.state.value.playbackMuted)
                    assertTrue(router.state.safetyMuted)
                    binder.selectAudioRoute(SYSTEM_AUDIO_ROUTE_ID)
                    val approved = binder.state.value
                    router.onBluetoothRouteLost()
                    binder.setPlaybackMuted(false, approved)
                    assertTrue(router.state.safetyMuted)
                    binder.selectAudioRoute(SYSTEM_AUDIO_ROUTE_ID)
                    val fresh = binder.state.value
                    binder.setPlaybackMuted(false, fresh.copy(bookmarkConnection = null))
                    assertTrue(router.state.safetyMuted)
                    val previous = checkNotNull(fresh.bookmarkConnection).copy(token = "previous-session")
                    binder.setPlaybackMuted(false, fresh.copy(bookmarkConnection = previous))
                    assertTrue(router.state.safetyMuted)
                    binder.setPlaybackMuted(false, fresh)
                    assertFalse(router.state.safetyMuted)
                    assertFalse(binder.state.value.playbackMuted)
                    assertFalse(binder.state.value.isCapturing)
                    assertFalse(binder.state.value.isTransmitting)
                } finally {
                    service.stopAudioRouting()
                }
            }
        }
    }
}
