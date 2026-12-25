package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothPlaybackGuardTest {
    private val guard = BluetoothPlaybackGuard()
    private val media = RoutedOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 7)
    private val speaker = RoutedOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, 8)
    private val earpiece = RoutedOutput(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, 9)

    @Test fun bluetoothCallRequiresScoRatherThanAnyBluetoothOutput() {
        val mediaOnCallPort = RoutedOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 5)
        guard.select(5, requireBluetooth = true, bluetoothCall = true)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(mediaOnCallPort))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(RoutedOutput(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 5)))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(mediaOnCallPort))
        guard.select(7, requireBluetooth = true)
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media))
    }

    @Test fun standardOutputExperimentChangesOnlyExpectedBluetooth() {
        guard.select(7, true)
        assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, PlaybackOutputProfile.select(guard.expectsBluetooth(), false).performanceMode)
        assertEquals(AudioTrack.PERFORMANCE_MODE_NONE, PlaybackOutputProfile.select(guard.expectsBluetooth(), true).performanceMode)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(speaker))
        guard.select(8, false)
        assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, PlaybackOutputProfile.select(guard.expectsBluetooth(), true).performanceMode)
    }

    @Test fun requestedBluetoothBlocksSpeakerAndUnknownRoutesUntilBluetoothIsReady() {
        guard.select(7, true)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(null))
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(speaker))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media))
    }

    @Test fun expiredMediaRouteWaitLatchesMuteInsteadOfAllowingSpeaker() {
        guard.select(7, true)
        val retiredRevision = guard.revision()
        guard.beginBluetoothAttempt()
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(speaker, retiredRevision, timedOut = true))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(null, timedOut = true))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(speaker, timedOut = true))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media, timedOut = true))
    }

    @Test fun bluetoothFallbackStaysBlockedAcrossTalkspurtsAndRepeatedStateUpdates() {
        guard.select(7, true)
        guard.evaluate(media)
        guard.select(7, true)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(null))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(speaker))
        guard.acknowledgeSafetyMute()
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(earpiece))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(earpiece, timedOut = true))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(earpiece))
    }

    @Test fun systemSelectedBluetoothAlsoCannotSuddenlyFallBackToSpeaker() {
        guard.evaluate(media)
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(speaker))
        guard.acknowledgeSafetyMute()
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(speaker))
    }

    @Test fun explicitSelectionAllowsTheChosenBuiltInRoute() {
        guard.select(7, true)
        guard.evaluate(media)
        guard.select(8, false)
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(speaker))
    }

    @Test fun anOldOutputsBluetoothCallbackCannotOverrideANewSpeakerSelection() {
        guard.select(7, true)
        val oldRevision = guard.revision()
        guard.select(8, false)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(media, oldRevision))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(speaker))
    }

    @Test fun systemRouteProtectsSeenWiredAndUsbOutputsFromBuiltInFallback() {
        for (type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)) {
            val auto = BluetoothPlaybackGuard()
            val headset = RoutedOutput(type, 11)
            assertEquals(PlaybackRouteDecision.ALLOW, auto.evaluate(headset))
            assertEquals(PlaybackRouteDecision.MUTE, auto.evaluate(speaker))
            assertEquals(PlaybackRouteDecision.MUTE, auto.evaluate(earpiece))
            assertEquals(headset, auto.protectedOutput())
        }
    }

    @Test fun systemRouteOnSpeakerOnlyNeverLatchesPrivateProtection() {
        val auto = BluetoothPlaybackGuard()
        assertEquals(PlaybackRouteDecision.ALLOW, auto.evaluate(speaker))
        assertEquals(PlaybackRouteDecision.ALLOW, auto.evaluate(earpiece))
        assertFalse(auto.expectsProtectedOutput())
        assertEquals(PlaybackRouteDecision.ALLOW, auto.evaluate(RoutedOutput(AudioDeviceInfo.TYPE_WIRED_HEADSET, 11)))
        assertEquals(PlaybackRouteDecision.MUTE, auto.evaluate(speaker))
    }

    @Test fun explicitWiredAndUsbRoutesRequireLiveChecksAndBlockBuiltInFallback() {
        val privateOutputs =
            listOf(
                AudioRouteKind.WIRED to AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioRouteKind.USB to AudioDeviceInfo.TYPE_USB_HEADSET,
            )
        for ((kind, type) in privateOutputs) {
            val wiredGuard = BluetoothPlaybackGuard()
            assertTrue(wiredGuard.select(11, requireBluetooth = false, selectedKind = kind))
            assertTrue(wiredGuard.requiresLiveRouteCheck())
            assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, wiredGuard.evaluate(speaker))
            assertEquals(PlaybackRouteDecision.ALLOW, wiredGuard.evaluate(RoutedOutput(type, 11)))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(speaker))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(earpiece))
            wiredGuard.acknowledgeSafetyMute()
            assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, wiredGuard.evaluate(speaker))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(speaker, timedOut = true))
        }
    }

    @Test fun confirmedExplicitWiredAndUsbRecoveryWaitsForRouteBeforeTimeoutOrFallback() {
        val privateOutputs =
            listOf(
                AudioRouteKind.WIRED to AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioRouteKind.USB to AudioDeviceInfo.TYPE_USB_HEADSET,
            )
        for ((kind, type) in privateOutputs) {
            val wiredGuard = BluetoothPlaybackGuard()
            wiredGuard.select(11, requireBluetooth = false, selectedKind = kind)
            val headset = RoutedOutput(type, 11)
            assertEquals(PlaybackRouteDecision.ALLOW, wiredGuard.evaluate(headset))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(speaker))
            val retiredRevision = wiredGuard.revision()
            wiredGuard.acknowledgeSafetyMute()
            assertTrue(wiredGuard.revision() > retiredRevision)
            assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, wiredGuard.evaluate(speaker))
            assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, wiredGuard.evaluate(earpiece))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(earpiece, timedOut = true))
            assertEquals(PlaybackRouteDecision.ALLOW, wiredGuard.evaluate(headset))
            assertEquals(PlaybackRouteDecision.MUTE, wiredGuard.evaluate(speaker))
        }
    }

    @Test fun aFreshBluetoothAttemptWaitsWithoutReusingTheRetiredOutputsConfirmation() {
        guard.select(7, true)
        guard.evaluate(media)
        val retiredRevision = guard.revision()
        guard.beginBluetoothAttempt()
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(media, retiredRevision))
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(earpiece))
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, guard.evaluate(speaker))
        assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(media))
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(speaker))
    }
}
