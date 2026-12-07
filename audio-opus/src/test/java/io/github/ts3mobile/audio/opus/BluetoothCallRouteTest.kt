package io.github.ts3mobile.audio.opus

import android.media.AudioManager
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class BluetoothCallRouteTest {
    @Test fun legacyHandshakeHasABoundedGraceBeforePlaybackCanRequestAgain() {
        val platform = Platform()
        var now = 0L
        val route = BluetoothCallRoute(platform) { now }
        assertFalse(route.canReuse(7))
        assertTrue(route.select(7))
        assertTrue(route.canReuse(7)) // no sticky event yet
        platform.scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
        assertTrue(route.canReuse(7)) // previous sticky event before the new request is processed
        platform.scoState = AudioManager.SCO_AUDIO_STATE_CONNECTING
        now = 1_499L
        assertTrue(route.canReuse(7))
        assertEquals(1, platform.starts)
        now++
        assertFalse(route.canReuse(7))
        route.select(7)
        assertTrue(route.canReuse(7))
        platform.scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
        assertFalse(route.canReuse(7))
    }

    @Test fun establishedLegacyRouteRecoversOnDisconnectOrUnknownState() {
        val platform = Platform()
        val route = BluetoothCallRoute(platform) { 0L }
        route.select(7)
        platform.scoState = AudioManager.SCO_AUDIO_STATE_CONNECTED
        assertTrue(route.canReuse(7))
        assertFalse(route.canReuse(8))
        platform.scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
        assertFalse(route.canReuse(7))
        platform.scoState = null
        assertFalse(route.canReuse(7))
        platform.scoState = AudioManager.SCO_AUDIO_STATE_CONNECTED
        platform.scoOn = false
        assertFalse(route.canReuse(7))
    }

    @Test fun legacyCleanupReleasesItsRequestWithoutSwitchingOffTheCallsSco() {
        val platform = Platform()
        val route = BluetoothCallRoute(platform) { 0L }
        assertTrue(route.select(7))
        platform.telephonyMode = AudioManager.MODE_IN_CALL
        assertFalse(route.select(7))
        assertFalse(route.canReuse(7))

        route.clear()
        route.clear()

        assertEquals(AudioManager.MODE_IN_CALL, platform.mode)
        assertEquals(AudioManager.MODE_NORMAL, platform.requestedMode)
        assertEquals(1, platform.stops)
        assertTrue(platform.scoOn)
    }

    @Test fun legacyCleanupInCommunicationModeTurnsOffItsSco() {
        val platform = Platform()
        val route = BluetoothCallRoute(platform) { 0L }
        route.select(7)
        route.clear()
        assertFalse(platform.scoOn)
        assertEquals(1, platform.stops)
        assertEquals(AudioManager.MODE_NORMAL, platform.mode)
    }

    @Test fun modernRouteChecksEffectiveDeviceAndModeAndClearsOnlyItsDeviceRequest() {
        val platform = Platform(Build.VERSION_CODES.S)
        val route = BluetoothCallRoute(platform) { 0L }
        assertTrue(route.select(7))
        assertEquals(7, platform.selectedDevice)
        assertFalse(route.canReuse(7))
        platform.communicationDeviceId = 8
        assertFalse(route.canReuse(7))
        platform.communicationDeviceId = 7
        assertTrue(route.canReuse(7))
        platform.telephonyMode = AudioManager.MODE_RINGTONE
        assertFalse(route.canReuse(7))
        assertFalse(route.select(8))

        route.clear()

        assertEquals(1, platform.modernClears)
        assertEquals(0, platform.stops)
        assertEquals(AudioManager.MODE_RINGTONE, platform.mode)
        assertEquals(AudioManager.MODE_NORMAL, platform.requestedMode)
    }

    @Test fun lateClearCannotUndoTheNewServicesCommunicationDevice() {
        val platform = Platform(Build.VERSION_CODES.S)
        val ownership = BluetoothCallRoute.Ownership()
        val oldRoute = BluetoothCallRoute(platform, ownership) { 0L }
        val newRoute = BluetoothCallRoute(platform, ownership) { 0L }
        assertTrue(oldRoute.select(7))
        assertTrue(newRoute.select(8))
        platform.communicationDeviceId = 8

        oldRoute.clear()

        assertTrue(newRoute.canReuse(8))
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, platform.requestedMode)
        assertEquals(8, platform.selectedDevice)
        assertEquals(0, platform.modernClears)
        newRoute.clear()
        assertEquals(1, platform.modernClears)
    }

    @Test fun legacyHandoverBalancesEachRequestWithoutStoppingTheNewOwner() {
        val platform = Platform(Build.VERSION_CODES.O_MR1)
        val ownership = BluetoothCallRoute.Ownership()
        val oldRoute = BluetoothCallRoute(platform, ownership) { 0L }
        val newRoute = BluetoothCallRoute(platform, ownership) { 0L }
        assertTrue(oldRoute.select(7))
        assertTrue(newRoute.select(7))
        assertEquals(1, platform.stops)

        oldRoute.clear()
        assertTrue(newRoute.canReuse(7))
        assertEquals(1, platform.stops)
        newRoute.clear()
        assertEquals(platform.starts, platform.stops)
        assertFalse(platform.scoOn)
    }

    private class Platform(override val sdkInt: Int = Build.VERSION_CODES.R) : BluetoothCallPlatform {
        var requestedMode = AudioManager.MODE_NORMAL
        var telephonyMode: Int? = null
        override var mode: Int
            get() = telephonyMode ?: requestedMode
            set(value) {
                requestedMode = value
            }
        override var scoOn = false
        override var scoState: Int? = null
        override var communicationDeviceId: Int? = null
        var starts = 0
        var stops = 0
        var modernClears = 0
        var selectedDevice: Int? = null

        override fun startSco() {
            starts++
        }

        override fun stopSco() {
            stops++
        }

        override fun selectCommunicationDevice(routeId: Int): Boolean {
            selectedDevice = routeId
            return true
        }

        override fun clearCommunicationDevice() {
            modernClears++
            selectedDevice = null
        }
    }
}
