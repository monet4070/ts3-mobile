package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelVoicePolicyTest {
    private fun ownChannel(channelId: Int) =
        SessionSnapshot(ownClientId = 1, participants = listOf(Ts3Participant(1, channelId, "Fixture", false, false, false)))

    private val connected =
        TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED), snapshot = ownChannel(1))

    @Test fun aMissingOrInvalidLocationNeverAuthorizesCapture() {
        assertTrue(connected.canUseChannelMicrophone)
        assertFalse(connected.copy(snapshot = SessionSnapshot.Empty).canUseChannelMicrophone)
        assertFalse(connected.copy(snapshot = ownChannel(0)).canUseChannelMicrophone)
        assertFalse(connected.copy(switchingChannelId = 2).canUseChannelMicrophone)
        assertFalse(connected.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING)).canUseChannelMicrophone)
    }

    @Test fun aPermissionResultOrPressCannotFollowAnAwayAndBackVisit() {
        val request = VoiceVisit(connected)
        assertTrue(request.matches(connected.observeVoiceChannel(ownChannel(1))))
        val returned = connected.observeVoiceChannel(ownChannel(7)).observeVoiceChannel(ownChannel(1))
        assertFalse(request.matches(returned))
        assertTrue(returned.canUseChannelMicrophone)
    }

    @Test fun anUnexpectedIntermediateChannelRequiresConsentEvenWhenTheTargetArrivesLater() {
        val moving = connected.copy(switchingChannelId = 7, microphoneMode = MicrophoneMode.CONTINUOUS)
        val arrived = moving.observeVoiceChannel(ownChannel(7)).copy(switchingChannelId = null)
        assertTrue(arrived.canUseChannelMicrophone)
        assertFalse(arrived.microphonePausedByServerMove)
        val detour = moving.observeVoiceChannel(ownChannel(9)).observeVoiceChannel(ownChannel(7))
        assertFalse(detour.copy(switchingChannelId = null).canUseChannelMicrophone)
        assertTrue(detour.microphonePausedByServerMove)
    }

    @Test fun talkPowerPolicyRequiresKnownModerationAndSuppressesOwnSpeakingIndicator() {
        val moderated = Ts3Channel(2, 0, 0, "Command", 1, false, false, neededTalkPower = 50)
        val mutedSelf = Ts3Participant(1, 2, "Alex", false, false, false, talkPower = 0, isTalker = false)
        val grantedSelf = mutedSelf.copy(isTalker = true)
        val moderatorSelf = mutedSelf.copy(talkPower = 50)

        val blocked =
            connected.copy(
                snapshot = SessionSnapshot(listOf(moderated), listOf(mutedSelf), ownClientId = 1),
                isTransmitting = true,
            )
        assertTrue(blocked.needsTalkPowerToSpeak)
        assertFalse(blocked.isParticipantSpeaking(mutedSelf))

        val talker = blocked.copy(snapshot = SessionSnapshot(listOf(moderated), listOf(grantedSelf), ownClientId = 1))
        assertFalse(talker.needsTalkPowerToSpeak)
        assertTrue(talker.isParticipantSpeaking(grantedSelf))

        val moderator = blocked.copy(snapshot = SessionSnapshot(listOf(moderated), listOf(moderatorSelf), ownClientId = 1))
        assertFalse(moderator.needsTalkPowerToSpeak)
        assertTrue(moderator.isParticipantSpeaking(moderatorSelf))

        val disconnected = blocked.copy(status = ConnectionStatus(ConnectionPhase.DISCONNECTED))
        assertFalse(disconnected.needsTalkPowerToSpeak)
    }
}
