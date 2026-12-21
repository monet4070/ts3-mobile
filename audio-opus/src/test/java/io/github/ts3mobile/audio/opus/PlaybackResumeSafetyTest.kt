package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumeSafetyTest {
    private val wired = AudioRouteOption(11, AudioRouteKind.WIRED)
    private val bluetooth = AudioRouteOption(12, AudioRouteKind.BLUETOOTH)
    private val speaker = AudioRouteOption(13, AudioRouteKind.SPEAKER)
    private val platform = RouterTestPlatform(listOf(wired, bluetooth, speaker))
    private val updates = mutableListOf<AudioRoutingState>()

    @Test fun unplugBeforeTheDeviceCallbackCannotResumeOnTheFallback() {
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            router.onBluetoothRouteLost()
            router.selectRoute(wired.id)
            updates.clear()
            platform.available = listOf(speaker)
            router.acknowledgeSafetyMute()
            assertTrue(router.state.safetyMuted)
            assertTrue(updates.all { it.safetyMuted })
            assertEquals(SYSTEM_AUDIO_ROUTE_ID, router.state.selectedRouteId)
        }
    }

    @Test fun failedBluetoothRetryNeverPublishesEvenATemporaryUnmute() {
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            router.onBluetoothRouteLost()
            updates.clear()
            platform.accept = false
            router.acknowledgeSafetyMute()
            assertTrue(router.state.safetyMuted)
            assertTrue(updates.all { it.safetyMuted })
            assertEquals(AudioRoutingErrorKind.SWITCH_DENIED, router.state.error?.kind)
            platform.accept = true
            router.acknowledgeSafetyMute()
            assertFalse(router.state.safetyMuted)
        }
    }

    @Test fun anOldTapCannotAcknowledgeANewSafetyMuteOrAReconnectedDevice() {
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            val beforeLoss = router.state
            router.onBluetoothRouteLost()
            router.resumePlayback(beforeLoss) { error("Old tap resumed after a loss") }
            assertTrue(router.state.safetyMuted)
            router.selectRoute(bluetooth.id)
            val approved = router.state
            platform.change(listOf(wired, speaker))
            router.resumePlayback(approved) { error("Old tap resumed on the system route") }
            platform.change(listOf(wired, bluetooth, speaker))
            router.selectRoute(bluetooth.id)
            assertEquals(approved, router.state)
            router.resumePlayback(approved) { error("Old tap resumed after reconnection") }
            assertTrue(router.state.safetyMuted)
            val fresh = router.state
            platform.changed()
            var resumed = 0
            router.resumePlayback(fresh) { resumed++ }
            router.resumePlayback(fresh) { resumed++ }
            assertEquals(1, resumed)
            assertFalse(router.state.safetyMuted)
        }
    }

    @Test fun confirmOnSpeakerDoesNotFollowANewBluetoothConnectionBeforeItsCallback() {
        platform.available = listOf(wired, speaker)
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            router.selectRoute(wired.id)
            platform.change(listOf(speaker))
            router.selectRoute(speaker.id)
            val approved = router.state
            platform.available = listOf(speaker, bluetooth)
            router.resumePlayback(approved) { error("Wrong output") }
            assertTrue(router.state.safetyMuted)
            assertEquals(bluetooth, router.state.selectedRoute)
        }
    }

    @Test fun ordinaryUnmuteAlsoChecksForAnUnreportedRemoval() {
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            router.selectRoute(wired.id)
            platform.available = listOf(speaker)
            router.resumePlayback(router.state) { error("Ordinary unmute followed fallback") }
            assertTrue(router.state.safetyMuted)
            assertEquals(AudioRoutingErrorKind.DEVICE_DISCONNECTED, router.state.error?.kind)
        }
    }

    @Test fun repeatedEnumerationFailuresStayMutedAndDoNotExposeExceptionMessages() {
        AudioDeviceRouter(platform, updates::add).use { router ->
            router.start()
            router.selectRoute(wired.id)
            platform.queryFailure = IllegalStateException("private device")
            repeat(2) {
                router.resumePlayback(router.state) { error("Unverified output") }
                assertTrue(router.state.safetyMuted)
                assertEquals(AudioRoutingErrorKind.SWITCH_FAILED, router.state.error?.kind)
                assertFalse(router.state.error.toString().contains("private device"))
            }
            platform.queryFailure = null
            router.acknowledgeSafetyMute()
            assertFalse(router.state.safetyMuted)
        }
    }
}
