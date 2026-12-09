package io.github.ts3mobile.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.ActualAudioDevice
import io.github.ts3mobile.audio.opus.PlaybackStatus

private data class ActualDeviceLabels(
    val output: Int,
    val input: Int,
    val mute: Int,
)

private fun TeamSpeakServiceState.actualDeviceLabels(): ActualDeviceLabels {
    val devices = actualAudioDevices.activeInput(isCapturing)
    val stopped = playbackStatus == PlaybackStatus.STOPPED || playbackStatus == PlaybackStatus.FAILED
    val output =
        when {
            playbackMuted || audioRouting.safetyMuted || stopped -> R.string.audio_device_idle
            else -> devices.output.labelId()
        }
    val input = if (devices.recording) devices.input.labelId() else R.string.audio_device_not_recording
    val mute =
        when {
            !devices.recording -> R.string.audio_device_not_recording
            devices.systemMicMuted == true -> R.string.audio_device_muted
            devices.systemMicMuted == false -> R.string.audio_device_not_muted
            else -> R.string.audio_device_unknown
        }
    return ActualDeviceLabels(output, input, mute)
}

@Composable
internal fun ActualAudioDevicesPanel(state: TeamSpeakServiceState) {
    val labels = state.actualDeviceLabels()
    SettingsSection(stringResource(R.string.audio_device_actual_title), UiIcon.Audio) {
        ActualAudioDeviceReadouts(state, labels)
    }
}

/** Collapsible compact status strip used on the merged Listening & audio devices screen. */
@Composable
internal fun CompactAudioDevicesStrip(state: TeamSpeakServiceState) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val labels = state.actualDeviceLabels()
    val context = LocalContext.current
    val selectedRoute = state.audioRouting.selectedRoute.resolveLabel(context)
    val outputSummary =
        stringResource(
            when {
                state.audioRouting.safetyMuted -> R.string.audio_device_safety_muted
                state.playbackMuted -> R.string.audio_device_listening_muted
                else -> labels.output
            },
        )
    val inputSummary = stringResource(labels.input)
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppIcon(UiIcon.Audio, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.audio_device_compact_summary, outputSummary, inputSummary),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.audio_device_selected_output_summary, selectedRoute),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(if (expanded) R.string.audio_device_hide_details else R.string.audio_device_show_details),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ActualAudioDeviceReadouts(state, labels)
            }
        }
    }
}

@Composable
private fun ActualAudioDeviceReadouts(
    state: TeamSpeakServiceState,
    labels: ActualDeviceLabels,
) {
    SettingsReadout(
        stringResource(R.string.audio_device_selected_output),
        state.audioRouting.selectedRoute.resolveLabel(LocalContext.current),
    )
    SettingsReadout(stringResource(R.string.audio_device_actual_output), stringResource(labels.output))
    SettingsReadout(stringResource(R.string.audio_device_actual_input), stringResource(labels.input))
    SettingsReadout(stringResource(R.string.audio_device_system_mute), stringResource(labels.mute))
}

private fun ActualAudioDevice?.labelId(): Int =
    when (this) {
        null -> R.string.audio_device_unknown
        ActualAudioDevice.BUILTIN_MIC -> R.string.audio_device_builtin_microphone
        ActualAudioDevice.EARPIECE -> R.string.audio_route_earpiece
        ActualAudioDevice.SPEAKER -> R.string.audio_route_speaker
        ActualAudioDevice.WIRED -> R.string.audio_route_wired
        ActualAudioDevice.USB -> R.string.audio_route_usb
        ActualAudioDevice.BLUETOOTH_A2DP -> R.string.audio_device_bluetooth_media
        ActualAudioDevice.BLUETOOTH_SCO -> R.string.audio_device_bluetooth_call
        ActualAudioDevice.BLUETOOTH_LE -> R.string.audio_device_bluetooth_le
        ActualAudioDevice.BLUETOOTH_OTHER -> R.string.audio_device_bluetooth_other
        ActualAudioDevice.OTHER -> R.string.audio_route_other
    }
