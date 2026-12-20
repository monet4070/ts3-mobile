package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeakerTelemetryTest {
    @Test
    fun standbyToRemoteSpeakerAndBackPromotesLastSpeakerAndTracksDuration() {
        val initial = SpeakerTelemetryState()
        assertEquals(CarVoiceActivityKind.STANDBY, initial.kind)
        assertNull(initial.currentSpeakerName)
        assertNull(initial.lastSpeakerName)

        val talking = initial.advance(CarVoiceActivityKind.LIVE_RX, "Liam", nowMs = 1_000L)
        assertEquals(CarVoiceActivityKind.LIVE_RX, talking.kind)
        assertEquals("Liam", talking.currentSpeakerName)
        assertEquals(8L, talking.activeDurationSeconds(9_000L))
        assertNull(talking.lastSpeakerName)

        val standby = talking.advance(CarVoiceActivityKind.STANDBY, null, nowMs = 9_000L)
        assertEquals(CarVoiceActivityKind.STANDBY, standby.kind)
        assertNull(standby.currentSpeakerName)
        assertEquals("Liam", standby.lastSpeakerName)
        assertEquals(18L, standby.lastElapsedSeconds(27_000L))
    }

    @Test
    fun handoverFromRemoteToOwnTransmissionPromotesPreviousSpeaker() {
        val remote =
            SpeakerTelemetryState().advance(CarVoiceActivityKind.LIVE_RX, "Liam", nowMs = 1_000L)

        val transmitting = remote.advance(CarVoiceActivityKind.LIVE_TX, "Alex (Me)", nowMs = 5_000L)
        assertEquals(CarVoiceActivityKind.LIVE_TX, transmitting.kind)
        assertEquals("Alex (Me)", transmitting.currentSpeakerName)
        assertEquals("Liam", transmitting.lastSpeakerName)
        assertEquals(2L, transmitting.lastElapsedSeconds(7_000L))

        val standby = transmitting.advance(CarVoiceActivityKind.STANDBY, null, nowMs = 8_000L)
        assertEquals("Alex (Me)", standby.lastSpeakerName)
        assertEquals(4L, standby.lastElapsedSeconds(12_000L))
    }

    @Test
    fun blankSpeakerOrStandbyIgnoresEmptyNames() {
        val state = SpeakerTelemetryState().advance(CarVoiceActivityKind.LIVE_RX, "   ", nowMs = 2_000L)
        assertEquals(CarVoiceActivityKind.STANDBY, state.kind)
        assertNull(state.currentSpeakerName)
        assertNull(state.lastSpeakerName)
    }

    @Test
    fun resolveVoiceActivityPrioritizesOwnTxThenCurrentChannelRemoteSpeakers() {
        val baseSnapshot =
            SessionSnapshot(
                channels =
                    listOf(
                        Ts3Channel(1, 0, 0, "Squad Alpha", 2, false, true),
                        Ts3Channel(2, 0, 1, "Lobby", 1, false, false),
                    ),
                participants =
                    listOf(
                        Ts3Participant(1, 1, "Alex", false, false, false, uniqueIdentifier = "u-1"),
                        Ts3Participant(2, 1, "Sam", true, false, false, uniqueIdentifier = "u-2"),
                        Ts3Participant(3, 2, "Morgan", true, false, false, uniqueIdentifier = "u-3"),
                    ),
                ownClientId = 1,
            )
        val connected =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = baseSnapshot,
            )

        val rx = resolveVoiceActivity(connected, "Alex (Me)")
        assertEquals(CarVoiceActivityKind.LIVE_RX, rx.kind)
        assertEquals("Sam", rx.speakerName)

        val tx = resolveVoiceActivity(connected.copy(isTransmitting = true), "Alex (Me)")
        assertEquals(CarVoiceActivityKind.LIVE_TX, tx.kind)
        assertEquals("Alex (Me)", tx.speakerName)

        val reconnecting =
            resolveVoiceActivity(
                connected.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING)),
                "Alex (Me)",
            )
        assertEquals(CarVoiceActivityKind.STANDBY, reconnecting.kind)
        assertNull(reconnecting.speakerName)
    }

    @Test
    fun resolveVoiceActivitySuppressesOwnTxWhenTalkPowerRequiredAndCountsOtherRemoteSpeakers() {
        val snapshot =
            SessionSnapshot(
                channels = listOf(Ts3Channel(1, 0, 0, "Moderated", 3, false, true, neededTalkPower = 50)),
                participants =
                    listOf(
                        Ts3Participant(1, 1, "Alex", false, false, false, talkPower = 0, uniqueIdentifier = "u-1"),
                        Ts3Participant(2, 1, "Sam", false, false, false, uniqueIdentifier = "u-2"),
                        Ts3Participant(3, 1, "Riley", true, false, false, uniqueIdentifier = "u-3"),
                    ),
                ownClientId = 1,
            )
        val state =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                isTransmitting = true,
                activeSpeakerIds = setOf(2),
                snapshot = snapshot,
            )

        val activity = resolveVoiceActivity(state, "Alex (Me)")
        assertEquals(CarVoiceActivityKind.LIVE_RX, activity.kind)
        assertEquals("Sam", activity.speakerName)
        assertEquals(1, activity.otherSpeakers)
    }

    @Test
    fun formatCarTimerFormatsMinutesAndSeconds() {
        assertEquals("00:00", formatCarTimer(-5L))
        assertEquals("00:00", formatCarTimer(0L))
        assertEquals("00:08", formatCarTimer(8L))
        assertEquals("02:05", formatCarTimer(125L))
    }

    @Test
    fun additionalSpeakersDoNotRestartThePrimaryTimerOrSplitNicknames() {
        val first = SpeakerTelemetryState().advance(CarVoiceActivityKind.LIVE_RX, "Lee, Sam", 1000)
        val together = first.advance(CarVoiceActivityKind.LIVE_RX, "Lee, Sam", 4000, others = 2)
        assertEquals("Lee, Sam", together.currentSpeakerName)
        assertEquals(2, together.otherSpeakers)
        assertEquals(3L, together.activeDurationSeconds(4000))
        assertNull(together.lastSpeakerName)
        assertEquals(0, together.advance(CarVoiceActivityKind.STANDBY, null, 5000).otherSpeakers)
    }
}
