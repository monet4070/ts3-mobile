package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ChannelMoveUnconfirmedException
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.SessionSnapshot
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val CHANNEL_CONFIRMATION_MS = 1_000L

/** A command reply can precede the server event, or the event may already have arrived. */
internal suspend fun StateFlow<TeamSpeakServiceState>.awaitOwnChannel(target: Int) {
    val observed =
        withTimeoutOrNull(CHANNEL_CONFIRMATION_MS) {
            first { it.switchingChannelId != target || it.snapshot.currentChannelId == target }
        }
    if (observed?.snapshot?.currentChannelId != target) throw ChannelMoveUnconfirmedException()
}

internal val TeamSpeakServiceState.waitingForVoiceChannel: Boolean
    get() = status.phase == ConnectionPhase.CONNECTED && (switchingChannelId != null || (snapshot.currentChannelId ?: 0) <= 0)

internal val TeamSpeakServiceState.canUseChannelMicrophone: Boolean
    get() = status.phase == ConnectionPhase.CONNECTED && !waitingForVoiceChannel && !microphonePausedForChannel

internal val TeamSpeakServiceState.needsTalkPowerToSpeak: Boolean
    get() {
        if (status.phase != ConnectionPhase.CONNECTED) return false
        val currentChannel = snapshot.channels.firstOrNull { it.id == snapshot.currentChannelId } ?: return false
        val ownParticipant = snapshot.participants.firstOrNull { it.id == snapshot.ownClientId } ?: return false
        return currentChannel.neededTalkPower > 0 &&
            !ownParticipant.isTalker &&
            ownParticipant.talkPower < currentChannel.neededTalkPower
    }

/** A return to the same channel ID must not authorize frames from the previous visit. */
internal class VoiceVisit(state: TeamSpeakServiceState) {
    private val revision = state.voiceChannelVisit
    private val connection = state.bookmarkConnection?.token

    fun matches(state: TeamSpeakServiceState): Boolean =
        revision == state.voiceChannelVisit && connection == state.bookmarkConnection?.token
}

internal fun TeamSpeakServiceState.observeVoiceChannel(next: SessionSnapshot): TeamSpeakServiceState {
    val previous = snapshot.currentChannelId
    val observed = next.currentChannelId
    if (previous == observed) return withObservedChannel(next)
    val unexpected = (previous ?: 0) > 0 && (switchingChannelId == null || switchingChannelId != observed)
    val pause = status.phase == ConnectionPhase.CONNECTED && unexpected && microphoneMode.requiresContinuousCapture
    val lateArrival = (channelError as? UserMessage.ChannelMoveUnconfirmed)?.channelId == observed && observed != null
    val newVisit = unexpected && status.phase == ConnectionPhase.CONNECTED && !restoringChannelAfterReconnect && !lateArrival
    return withObservedChannel(next).copy(
        voiceChannelVisit = voiceChannelVisit + 1,
        channelBeforeReconnect = if (newVisit) null else channelBeforeReconnect,
        networkCheck = networkCheck?.takeIf { it == NetworkCheck.CHECKING },
        microphonePausedForChannel = microphonePausedForChannel || pause,
        microphonePausedByServerMove = if (pause) true else microphonePausedByServerMove,
    )
}
