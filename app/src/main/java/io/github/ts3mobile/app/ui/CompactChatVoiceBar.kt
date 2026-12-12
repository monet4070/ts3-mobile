package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
internal fun CompactChatVoiceBar(
    state: TeamSpeakServiceState,
    onMode: (MicrophoneMode) -> Unit,
    onPtt: (Boolean) -> Unit,
    microphoneVolumeShortcut: @Composable () -> Unit,
    talkPowerBlocked: Boolean = false,
    onOpenMicrophoneSettings: (() -> Unit)? = null,
) {
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(22.dp),
        color = capsuleColor(),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (state.microphoneMode == MicrophoneMode.OFF) {
                MicrophoneModeSelector(state.microphoneMode, onMode, onOpenMicrophoneSettings)
            }
            Box(Modifier.weight(1f)) {
                if (state.microphoneMode == MicrophoneMode.PUSH_TO_TALK) {
                    PushToTalkButton(state.isTransmitting, onPtt, talkPowerBlocked, enabled = connected)
                } else {
                    Text(
                        stringResource(
                            if (state.microphoneMode == MicrophoneMode.OFF) {
                                R.string.microphone_state_off
                            } else if (!connected) {
                                R.string.microphone_state_reconnecting
                            } else if (state.isTransmitting && talkPowerBlocked) {
                                R.string.microphone_talk_power_required
                            } else if (state.isTransmitting && state.microphoneMode == MicrophoneMode.VOLUME_GATE) {
                                R.string.microphone_talking
                            } else if (state.isTransmitting) {
                                R.string.microphone_state_continuous
                            } else if (state.microphoneMode == MicrophoneMode.VOLUME_GATE && state.isCapturing) {
                                R.string.microphone_state_listening
                            } else if (state.microphoneError == io.github.ts3mobile.app.service.UserMessage.MicrophoneResumeInApp) {
                                R.string.microphone_state_deferred
                            } else {
                                R.string.microphone_state_starting
                            },
                        ),
                        modifier = Modifier.padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (connected && state.isTransmitting && !talkPowerBlocked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.microphoneMode != MicrophoneMode.OFF) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    IconButton(onClick = {
                        onPtt(false)
                        onMode(MicrophoneMode.OFF)
                    }) {
                        AppIcon(UiIcon.MicOff, stringResource(R.string.chat_stop_microphone))
                    }
                }
            }
            microphoneVolumeShortcut()
        }
    }
}
