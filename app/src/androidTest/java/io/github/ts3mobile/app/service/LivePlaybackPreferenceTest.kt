package io.github.ts3mobile.app.service

import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.BuildConfig
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.audio.opus.PlaybackComparison
import io.github.ts3mobile.audio.opus.ReceiveDelayProfile
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class LivePlaybackPreferenceTest {
    @Test fun qaSelectionIsRecordedOnlyAfterStartingNewPlayback() {
        assumeTrue(BuildConfig.AUDIO_COMPARISON)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preferences = (instrumentation.targetContext.applicationContext as Ts3MobileApplication).playbackPreferences
        instrumentation.withOfflineConnectedSession { service, binder ->
            runBlocking {
                val previous = checkNotNull(withTimeout(5_000) { preferences.state.first { !it.busy }.comparison })
                try {
                    instrumentation.runOnMainSync { preferences.selectComparison(PlaybackComparison.BASELINE) }
                    withTimeout(5_000) { preferences.state.first { !it.busy && it.comparison == PlaybackComparison.BASELINE } }
                    binder.redactedDiagnosticsJson()
                    service.sessionMutex.withLock { service.startPlayback() }
                    val original = binder.lastAudioEvent("PLAYBACK_COMPARISON")
                    assertEquals(0, original.getInt("value"))
                    instrumentation.runOnMainSync { preferences.selectComparison(PlaybackComparison.PREFILL_20) }
                    withTimeout(5_000) { preferences.state.first { !it.busy && it.comparison == PlaybackComparison.PREFILL_20 } }
                    assertEquals(0, binder.lastAudioEvent("PLAYBACK_COMPARISON").getInt("value"))

                    service.sessionMutex.withLock {
                        service.stopPlayback()
                        service.startPlayback()
                    }
                    val applied = binder.lastAudioEvent("PLAYBACK_COMPARISON")
                    assertEquals(3, applied.getInt("value"))
                    assertNotEquals(original.getLong("session"), applied.getLong("session"))
                } finally {
                    instrumentation.runOnMainSync { preferences.selectComparison(previous) }
                    withTimeout(5_000) { preferences.state.first { !it.busy && it.comparison == previous } }
                }
            }
        }
    }

    @Test fun savingAProfileAppliesItInTheSameConnectedSession() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preferences = (instrumentation.targetContext.applicationContext as Ts3MobileApplication).playbackPreferences
        instrumentation.withOfflineConnectedSession { service, binder ->
            runBlocking {
                val initial = withTimeout(5_000) { checkNotNull(preferences.state.first { !it.busy }.profile) }
                val next = if (initial == ReceiveDelayProfile.BALANCED) ReceiveDelayProfile.STABILITY else ReceiveDelayProfile.BALANCED
                try {
                    binder.redactedDiagnosticsJson()
                    service.sessionMutex.withLock { service.startPlayback() }
                    val original = binder.lastProfileEvent()
                    assertEquals(initial.code(), original.getInt("value"))
                    val connection = service.mutableState.value.bookmarkConnection

                    instrumentation.runOnMainSync { preferences.select(next) }
                    withTimeout(5_000) {
                        while (binder.lastProfileEvent().getInt("value") != next.code()) delay(20)
                    }

                    assertEquals(original.getLong("session"), binder.lastProfileEvent().getLong("session"))
                    assertEquals(ConnectionPhase.CONNECTED, service.mutableState.value.status.phase)
                    assertEquals(connection, service.mutableState.value.bookmarkConnection)
                } finally {
                    withTimeout(5_000) { preferences.state.first { !it.busy } }
                    instrumentation.runOnMainSync { preferences.select(initial) }
                    withTimeout(5_000) { preferences.state.first { !it.busy && it.profile == initial } }
                }
            }
        }
    }

    private suspend fun TeamSpeakService.SessionBinder.lastProfileEvent(): JSONObject = lastAudioEvent("RECEIVE_DELAY_PROFILE")

    private suspend fun TeamSpeakService.SessionBinder.lastAudioEvent(kind: String): JSONObject {
        val events = JSONObject(redactedDiagnosticsJson()).getJSONObject("audio").getJSONArray("events")
        return (0 until events.length()).map(events::getJSONObject).last { it.getString("kind") == kind }
    }

    private fun ReceiveDelayProfile.code(): Int = if (this == ReceiveDelayProfile.BALANCED) 0 else 1
}
