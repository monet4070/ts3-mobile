package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.flow.Flow

@Composable
internal fun MicrophoneTuningCapture(
    state: TeamSpeakServiceState,
    levels: Flow<MicrophoneLevel?>,
    onPushToTalkChanged: (Boolean) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onThresholdChange: (Int) -> Unit = {},
    onThresholdCommit: () -> Unit = {},
) {
    ReleasePushToTalkEffect(onPushToTalkChanged)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MicrophoneLevelIndicator(
            levels,
            state.isCapturing,
            state.isTransmitting,
            state.microphoneSettings.gateThresholdDb,
            onThresholdChange,
            onThresholdCommit,
        )
        if (state.status.phase == ConnectionPhase.CONNECTED && state.microphoneMode == MicrophoneMode.PUSH_TO_TALK) {
            Text(
                stringResource(R.string.microphone_tuning_send_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PushToTalkButton(state.isTransmitting, onPushToTalkChanged)
        } else if (state.isCapturing || state.microphoneMode.requiresContinuousCapture) {
            OutlinedButton(onClick = { onMicrophoneModeChanged(MicrophoneMode.OFF) }) {
                Text(stringResource(R.string.chat_stop_microphone))
            }
        }
    }
}
