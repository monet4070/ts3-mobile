package io.github.ts3mobile.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.matchesModerationTarget
import io.github.ts3mobile.app.settings.ModerationPreferences
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.KickScope
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.TalkerGrantRequest
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

internal data class SessionModerationHostState(
    val enabled: Boolean,
    val openCreateChannel: (() -> Unit)?,
    val participantActions: ((Ts3Participant) -> List<ParticipantMenuExtraAction>)?,
    val moveParticipantToChannel: ((Ts3Participant, Int) -> Unit)? = null,
    val openMoveChannelPicker: ((Ts3Participant) -> Unit)? = null,
    val toggleParticipantTalker: (suspend (Ts3Participant, Boolean) -> ControlOutcome)? = null,
)

@Composable
internal fun rememberSessionModerationHost(
    serviceState: TeamSpeakServiceState,
    callbacks: ModerationCallbacks?,
    snackbar: SnackbarHostState,
    refreshKey: Any?,
    connectionAttempt: Long? = null,
    onBeforeAction: () -> Unit,
): SessionModerationHostState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = remember(refreshKey) { ModerationPreferences.isEnabled(context) }
    val connected = serviceState.status.phase == ConnectionPhase.CONNECTED
    val token = serviceState.bookmarkConnection?.token
    var kickTarget by remember(token, connectionAttempt, connected) {
        mutableStateOf<Pair<Ts3Participant, KickScope>?>(null)
    }
    var moveTarget by remember(token, connectionAttempt, connected) {
        mutableStateOf<Ts3Participant?>(null)
    }
    var showCreateChannel by remember(token, connectionAttempt, connected) { mutableStateOf(false) }

    if (!enabled || !connected || callbacks == null) {
        return SessionModerationHostState(enabled = enabled, openCreateChannel = null, participantActions = null)
    }

    val channels = serviceState.snapshot.channels
    val participants = serviceState.snapshot.participants

    fun currentTarget(target: Ts3Participant): Ts3Participant? = participants.firstOrNull { it.matchesModerationTarget(target) }
    LaunchedEffect(participants, kickTarget, moveTarget) {
        if (kickTarget?.first?.let { currentTarget(it) == null } == true) kickTarget = null
        if (moveTarget?.let { currentTarget(it) == null } == true) moveTarget = null
    }
    val currentChannelId = serviceState.snapshot.currentChannelId
    val currentChannelName = channels.firstOrNull { it.id == currentChannelId }?.name

    val showMoveFeedback: (String?, ControlOutcome) -> Unit = { channelName, outcome ->
        val message =
            if (outcome.status == ControlStatus.ACCEPTED && !channelName.isNullOrBlank()) {
                context.getString(R.string.moderation_moved_to_channel_success, channelName)
            } else {
                context.getString(outcome.moderationFeedbackRes(R.string.moderation_moved_success))
            }
        scope.launch { snackbar.showSnackbar(message) }
    }

    moveTarget?.let(::currentTarget)?.let { participant ->
        MoveToChannelDialog(
            participant = participant,
            channels = channels,
            onSubmit = callbacks.moveClient,
            onResult = { channel, outcome -> showMoveFeedback(channel.name, outcome) },
            onDismiss = { moveTarget = null },
        )
    }

    kickTarget?.let { (participant, kickScope) ->
        val current = currentTarget(participant) ?: return@let
        KickClientDialog(
            participant = current,
            scope = kickScope,
            onSubmit = callbacks.kickClient,
            onResult = { outcome ->
                val message = context.getString(outcome.moderationFeedbackRes(R.string.moderation_kicked_success))
                scope.launch { snackbar.showSnackbar(message) }
            },
            onDismiss = { kickTarget = null },
        )
    }

    if (showCreateChannel) {
        CreateTemporaryChannelDialog(
            currentChannelId = currentChannelId,
            currentChannelName = currentChannelName,
            onSubmit = callbacks.createTemporaryChannel,
            onResult = { outcome ->
                if (outcome.status == ControlStatus.ACCEPTED) {
                    val message = context.getString(outcome.moderationFeedbackRes(R.string.moderation_channel_created))
                    scope.launch { snackbar.showSnackbar(message) }
                }
            },
            onDismiss = { showCreateChannel = false },
        )
    }

    val moveParticipantToChannel: (Ts3Participant, Int) -> Unit = { participant, targetChannelId ->
        val target = currentTarget(participant)
        if (target != null && target.channelId != targetChannelId) {
            onBeforeAction()
            val targetName = channels.firstOrNull { it.id == targetChannelId }?.name
            scope.launch {
                val outcome = callbacks.moveClient(MoveClientRequest(participant.id, targetChannelId))
                showMoveFeedback(targetName, outcome)
            }
        }
    }

    val openMoveChannelPicker: ((Ts3Participant) -> Unit)? =
        if (channels.size > 1) {
            { participant ->
                onBeforeAction()
                moveTarget = participant
            }
        } else {
            null
        }

    val toggleParticipantTalker: suspend (Ts3Participant, Boolean) -> ControlOutcome = { participant, grant ->
        onBeforeAction()
        scope.async {
            val outcome = callbacks.setClientTalker(TalkerGrantRequest(participant.id, grant))
            val message = context.getString(outcome.talkerFeedbackRes(grant))
            scope.launch { snackbar.showSnackbar(message) }
            outcome
        }.await()
    }

    val participantActions: (Ts3Participant) -> List<ParticipantMenuExtraAction> = { participant ->
        listOf(
            ParticipantMenuExtraAction(R.string.moderation_kick_channel, UiIcon.Power, destructive = true) {
                onBeforeAction()
                kickTarget = participant to KickScope.CHANNEL
            },
            ParticipantMenuExtraAction(R.string.moderation_kick_server, UiIcon.Power, destructive = true) {
                onBeforeAction()
                kickTarget = participant to KickScope.SERVER
            },
        )
    }

    return SessionModerationHostState(
        enabled = true,
        openCreateChannel = {
            onBeforeAction()
            showCreateChannel = true
        },
        participantActions = participantActions,
        moveParticipantToChannel = moveParticipantToChannel,
        openMoveChannelPicker = openMoveChannelPicker,
        toggleParticipantTalker = toggleParticipantTalker,
    )
}
