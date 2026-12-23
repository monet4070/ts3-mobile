package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.RecoveryStep
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.UserMessage
import io.github.ts3mobile.app.service.hasPlaybackFailure
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.app.service.recoveryStep
import io.github.ts3mobile.app.service.waitingForVoiceChannel
import io.github.ts3mobile.audio.opus.PlaybackStatus
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.delay

@Composable
internal fun ConnectionRecoveryNotice(
    state: TeamSpeakServiceState,
    releasePtt: () -> Unit,
    stopMic: () -> Unit,
    viewChannel: () -> Unit,
    reviewOutput: () -> Unit,
) {
    val step = state.recoveryStep ?: return
    // The existing channel confirmation panel owns the pending automatic join.
    if (step == RecoveryStep.RESTORING) return
    val session = state.bookmarkConnection?.token
    var inspecting by remember(session, state.status.phase, state.voiceChannelVisit) { mutableStateOf(false) }
    var dismissed by rememberSaveable(session, step, state.voiceChannelVisit) { mutableStateOf(false) }
    val accessibility = LocalAccessibilityManager.current
    val transient = step == RecoveryStep.STILL_CONNECTED || step == RecoveryStep.RETURNED || step == RecoveryStep.UNVERIFIED
    LaunchedEffect(session, step, state.voiceChannelVisit, inspecting) {
        if (transient && !inspecting) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(6000L, containsText = true, containsControls = true) ?: 6000L)
            dismissed = true
        }
    }
    if (dismissed) return
    val title = state.recoveryTitle(step)
    val colors = MaterialTheme.colorScheme
    val warning = step == RecoveryStep.DIFFERENT || step == RecoveryStep.UNVERIFIED
    Surface(
        onClick = {
            releasePtt()
            inspecting = true
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("recovery_status"),
        shape = MaterialTheme.shapes.medium,
        color = if (warning) colors.tertiaryContainer else colors.secondaryContainer,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val icon =
                when {
                    warning -> UiIcon.Info
                    transient -> UiIcon.Check
                    else -> UiIcon.Refresh
                }
            AppIcon(icon, null)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AppIcon(UiIcon.ChevronRight, null)
        }
    }
    if (!inspecting) return
    SessionSheet(stringResource(R.string.recovery_title), { inspecting = false }) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (step == RecoveryStep.UNVERIFIED) Text(stringResource(R.string.recovery_check_detail))
        if (step == RecoveryStep.DIFFERENT) Text(stringResource(R.string.recovery_review_channel))
        if (state.waitingForVoiceChannel) Text(stringResource(R.string.recovery_channel_unknown))
        RecoveryReadout(UiIcon.Headphones, stringResource(state.listeningStatus()))
        RecoveryReadout(UiIcon.Mic, state.microphoneStatus())
        if (state.status.phase == ConnectionPhase.RECONNECTING && state.microphoneMode.requiresContinuousCapture) {
            SheetChoice(stringResource(R.string.stage_stop), UiIcon.MicOff, onClick = stopMic)
        }
        if (state.status.phase == ConnectionPhase.CONNECTED && state.audioRouting.safetyMuted) {
            SheetChoice(stringResource(R.string.car_mode_choose_output), UiIcon.Headphones) {
                inspecting = false
                reviewOutput()
            }
        }
        if (step == RecoveryStep.DIFFERENT) {
            SheetChoice(stringResource(R.string.stage_return), UiIcon.Channel) {
                inspecting = false
                dismissed = true
                viewChannel()
            }
        }
    }
}

@Composable
private fun RecoveryReadout(
    icon: UiIcon,
    label: String,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(icon, null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun TeamSpeakServiceState.recoveryTitle(step: RecoveryStep): String =
    when (step) {
        RecoveryStep.CHECKING -> stringResource(R.string.recovery_checking)
        RecoveryStep.STILL_CONNECTED -> stringResource(R.string.recovery_kept)
        RecoveryStep.UNVERIFIED -> stringResource(R.string.recovery_unverified)
        RecoveryStep.WAITING_FOR_NETWORK -> stringResource(R.string.recovery_wait_network)
        RecoveryStep.RECONNECTING ->
            when (val message = statusMessage) {
                is UserMessage.Reconnecting, is UserMessage.ReconnectScheduled, is UserMessage.HandoffIdentityWait ->
                    message.resolve(LocalContext.current)
                else -> stringResource(R.string.status_reconnecting)
            }
        RecoveryStep.RESTORING -> stringResource(R.string.recovery_restoring)
        RecoveryStep.RETURNED, RecoveryStep.DIFFERENT -> {
            val id = snapshot.currentChannelId
            val channel = snapshot.channels.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() } ?: "#$id"
            stringResource(if (step == RecoveryStep.RETURNED) R.string.recovery_returned else R.string.recovery_different, channel)
        }
    }

private fun TeamSpeakServiceState.listeningStatus(): Int =
    when {
        status.phase != ConnectionPhase.CONNECTED -> R.string.recovery_audio_paused
        audioRouting.safetyMuted -> R.string.car_mode_safety
        playbackMuted -> R.string.audio_device_listening_muted
        hasPlaybackFailure -> R.string.playback_failed
        audioRouting.switching || playbackStatus == PlaybackStatus.RETRYING -> R.string.recovery_audio_pending
        playbackStatus == PlaybackStatus.PLAYING -> R.string.recovery_playing
        playbackStatus == PlaybackStatus.BUFFERING -> R.string.recovery_wait_voice
        else -> R.string.recovery_audio_pending
    }

@Composable
private fun TeamSpeakServiceState.microphoneStatus(): String =
    when {
        microphoneMode == MicrophoneMode.OFF -> stringResource(R.string.microphone_state_off)
        status.phase != ConnectionPhase.CONNECTED || waitingForVoiceChannel || microphonePausedForChannel ->
            stringResource(R.string.microphone_state_deferred)
        needsTalkPowerToSpeak -> stringResource(R.string.microphone_talk_power_required)
        microphoneError != null -> microphoneError.resolve(LocalContext.current)
        isTransmitting -> stringResource(R.string.microphone_talking)
        microphoneMode == MicrophoneMode.PUSH_TO_TALK -> stringResource(R.string.recovery_ptt)
        microphoneMode == MicrophoneMode.VOLUME_GATE && isCapturing -> stringResource(R.string.microphone_state_listening)
        else -> stringResource(R.string.microphone_state_starting)
    }
