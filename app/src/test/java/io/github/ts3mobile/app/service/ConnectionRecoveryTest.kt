package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionRecoveryTest {
    private fun visit(id: Int) =
        SessionSnapshot(ownClientId = 1, participants = listOf(Ts3Participant(1, id, "Fixture", false, false, false)))

    private val connected = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED), snapshot = visit(2))

    @Test fun ordinaryConnectionsAndUnconfirmedLocationsHaveNoSuccessNotice() {
        assertNull(connected.recoveryStep)
        assertNull(connected.copy(snapshot = visit(0)).channelAtLoss())
        assertNull(connected.copy(channelBeforeReconnect = 2, snapshot = SessionSnapshot.Empty).recoveryStep)
        assertNull(connected.copy(channelBeforeReconnect = 2, switchingChannelId = 3).recoveryStep)
    }

    @Test fun repeatedLossDuringRestoreKeepsTheOriginalVisitInsteadOfTheTemporaryLobby() {
        val lobby = connected.copy(channelBeforeReconnect = 5, switchingChannelId = 5, restoringChannelAfterReconnect = true)
        assertEquals(RecoveryStep.RESTORING, lobby.recoveryStep)
        assertEquals(5, lobby.channelAtLoss())
        val retry = lobby.withStatus(ConnectionStatus(ConnectionPhase.RECONNECTING))
        assertEquals(RecoveryStep.RECONNECTING, retry.recoveryStep)
        assertEquals(5, retry.channelAtLoss())
        val arrived = lobby.observeVoiceChannel(visit(5))
        assertEquals(RecoveryStep.RESTORING, arrived.recoveryStep)
        assertEquals(RecoveryStep.RETURNED, arrived.copy(switchingChannelId = null, restoringChannelAfterReconnect = false).recoveryStep)
    }

    @Test fun aLateSnapshotCorrectsTheLocationButDoesNotResumeTheMicrophone() {
        val state =
            connected.copy(
                channelBeforeReconnect = 5,
                channelError = UserMessage.ChannelMoveUnconfirmed(5),
                microphoneMode = MicrophoneMode.CONTINUOUS,
                microphonePausedForChannel = true,
            )
        assertEquals(RecoveryStep.DIFFERENT, state.recoveryStep)
        val arrival = state.observeVoiceChannel(visit(5))
        assertEquals(RecoveryStep.RETURNED, arrival.recoveryStep)
        assertEquals(false, arrival.canUseChannelMicrophone)
        assertNull(arrival.observeVoiceChannel(visit(8)).recoveryStep)
    }

    @Test fun aHealthyProbeCannotHideAnUnresolvedChannelMismatchOrLeakIntoAnotherSession() {
        val state = connected.copy(channelBeforeReconnect = 5, networkCheck = NetworkCheck.SERVER_REPLIED)
        assertEquals(RecoveryStep.DIFFERENT, state.recoveryStep)
        assertNull(state.withStatus(ConnectionStatus(ConnectionPhase.DISCONNECTING)).recoveryStep)
        assertNull(state.resetForDisconnected(DiagnosticsSnapshot.Empty).channelBeforeReconnect)
        assertNull(state.resetForDisconnected(DiagnosticsSnapshot.Empty).networkCheck)
    }
}
