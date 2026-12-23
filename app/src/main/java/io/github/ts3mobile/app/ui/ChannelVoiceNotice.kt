package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.waitingForVoiceChannel

@Composable
internal fun ChannelVoiceNotice(
    state: TeamSpeakServiceState,
    changeMode: (MicrophoneMode) -> Unit,
) {
    val waiting = state.waitingForVoiceChannel
    val currentId = state.snapshot.currentChannelId
    val channelName = currentId?.takeIf { it > 0 }?.let { id -> state.snapshot.channels.firstOrNull { it.id == id }?.name ?: "#$id" }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                waiting && state.restoringChannelAfterReconnect -> stringResource(R.string.recovery_restoring)
                waiting && state.microphoneMode == MicrophoneMode.OFF -> stringResource(R.string.stage_wait_off)
                waiting -> stringResource(R.string.voice_channel_waiting)
                state.microphonePausedByServerMove && channelName != null ->
                    stringResource(R.string.voice_channel_moved_paused, channelName)
                else -> stringResource(R.string.voice_channel_paused)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.microphoneMode.requiresContinuousCapture) {
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { changeMode(MicrophoneMode.OFF) }) {
                    Text(stringResource(R.string.notification_mute_microphone))
                }
                if (!waiting && channelName != null) {
                    Button(onClick = { changeMode(state.microphoneMode) }) {
                        Text(
                            stringResource(R.string.voice_channel_resume, channelName),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
