package io.github.ts3mobile.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTileBridgeTest {
    @Test fun clickPolicyNeverBypassesBluetoothSafetyMute() {
        assertEquals(
            QuickTileClickAction.OPEN_APP,
            QuickTilePolicy.resolveClick(QuickTileSnapshot(connected = false)),
        )
        assertEquals(
            QuickTileClickAction.TOGGLE_MUTE,
            QuickTilePolicy.resolveClick(QuickTileSnapshot(connected = true, playbackMuted = false, safetyMuted = false)),
        )
        assertEquals(
            QuickTileClickAction.TOGGLE_MUTE,
            QuickTilePolicy.resolveClick(QuickTileSnapshot(connected = true, playbackMuted = true, safetyMuted = false)),
        )
        assertEquals(
            QuickTileClickAction.OPEN_APP_FOR_SAFETY_MUTE,
            QuickTilePolicy.resolveClick(QuickTileSnapshot(connected = true, playbackMuted = true, safetyMuted = true)),
        )
    }

    @Test fun bridgeDeduplicatesUpdatesEnforcesSafetyMuteAndClearsOnTeardown() {
        val bridge = QuickTileBridge()
        var toggles = 0
        bridge.attachToggleHandler {
            toggles++
            true
        }

        assertFalse(bridge.requestMuteToggle())
        assertTrue(bridge.update(QuickTileSnapshot(connected = true, channelName = "Lobby", playbackMuted = false, safetyMuted = false)))
        assertFalse(bridge.update(QuickTileSnapshot(connected = true, channelName = "Lobby", playbackMuted = false, safetyMuted = false)))

        assertTrue(bridge.requestMuteToggle())
        assertEquals(1, toggles)

        assertTrue(bridge.update(QuickTileSnapshot(connected = true, channelName = "Lobby", playbackMuted = true, safetyMuted = true)))
        assertFalse(bridge.requestMuteToggle())
        assertEquals(1, toggles)

        bridge.clear()
        assertFalse(bridge.snapshot.value.connected)
        assertFalse(bridge.requestMuteToggle())
    }

    @Test fun rejectedToggleLetsTileOpenTheAppEvenWithAConnectedSnapshot() {
        val bridge = QuickTileBridge()
        bridge.update(QuickTileSnapshot(connected = true))
        var called = false
        bridge.attachToggleHandler {
            called = true
            false
        }

        assertFalse(bridge.requestMuteToggle())
        assertTrue(called)
    }

    @Test fun disconnectResetsTheTileWhileLeavingTheServiceBound() {
        val bridge = QuickTileBridge()
        bridge.attachToggleHandler { error("A disconnected tile must open the app") }
        bridge.update(QuickTileSnapshot(connected = true, channelName = "Lobby", playbackMuted = true))

        assertTrue(bridge.update(TeamSpeakServiceState(playbackMuted = true).quickTileSnapshot(connected = false)))
        assertEquals(QuickTileSnapshot(), bridge.snapshot.value)
        assertEquals(QuickTileClickAction.OPEN_APP, QuickTilePolicy.resolveClick(bridge.snapshot.value))
        assertFalse(bridge.requestMuteToggle())
    }

    @Test fun quickTilePinResultCodesMapCleanly() {
        assertEquals(QuickTilePinOutcome.ADDED, mapQuickTilePinResult(TILE_ADD_RESULT_ADDED))
        assertEquals(QuickTilePinOutcome.ALREADY_ADDED, mapQuickTilePinResult(TILE_ADD_RESULT_ALREADY_ADDED))
        assertEquals(QuickTilePinOutcome.CANCELLED, mapQuickTilePinResult(TILE_ADD_RESULT_NOT_ADDED))
        assertEquals(QuickTilePinOutcome.UNAVAILABLE, mapQuickTilePinResult(1000))
    }
}
