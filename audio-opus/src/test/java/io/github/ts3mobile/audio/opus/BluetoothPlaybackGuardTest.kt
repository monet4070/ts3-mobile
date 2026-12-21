package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import org.junit.Assert.assertEquals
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
