package io.github.ts3mobile.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioInputKind
import io.github.ts3mobile.audio.opus.AudioInputOption
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.audio.opus.BuiltInMicrophonePosition

@Composable
internal fun AudioDeviceSettingsScreen(
    state: TeamSpeakServiceState,
    onInputSelected: (Int) -> Unit,
    onOutputSelected: (Int) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(R.string.audio_device_settings_title, onBack) {
        MicrophoneInputSection(state, onInputSelected)
        PlaybackOutputSection(state, onOutputSelected)
        ActualAudioDevicesPanel(state)
    }
}

@Composable
internal fun MicrophoneInputSection(
    state: TeamSpeakServiceState,
    onInputSelected: (Int) -> Unit,
) {
    val routing = state.audioRouting
    val context = LocalContext.current
    SettingsSection(stringResource(R.string.audio_device_input_title), UiIcon.Mic) {
        if (routing.selectedRoute.bluetoothCall) {
            Text(
                stringResource(R.string.audio_device_bluetooth_call_mic),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(R.string.audio_device_bluetooth_call_mic_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val labeled = routing.input.routes.labeledInputs(context)
            Column(Modifier.selectableGroup()) {
                labeled.forEachIndexed { index, (device, label) ->
                    key(device.id) {
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsFlatRadioRow(label, device.id == routing.input.selectedId) { onInputSelected(device.id) }
                    }
                }
            }
            routing.input.error?.let { error ->
                val message =
                    if (error == AudioRoutingErrorKind.DEVICE_DISCONNECTED) {
                        R.string.audio_device_input_disconnected
                    } else {
                        R.string.audio_device_input_unavailable
                    }
                Text(stringResource(message), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun PlaybackOutputSection(
    state: TeamSpeakServiceState,
    onOutputSelected: (Int) -> Unit,
) {
    val routing = state.audioRouting
    val context = LocalContext.current
    SettingsSection(stringResource(R.string.audio_device_output_title), UiIcon.Headphones) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            routing.routes.forEach { device ->
                key(device.id) {
                    val selected = device.id == routing.selectedRouteId
                    SettingsOptionCard(
                        title = device.resolveLabel(context),
                        summary = device.outputSummary()?.let { stringResource(it) },
                        selected = selected,
                        leading = {
                            AppIcon(
                                device.outputIcon(),
                                null,
                                Modifier.size(18.dp),
                                tint =
                                    if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                        },
                        onSelect = { onOutputSelected(device.id) },
                    )
                }
            }
        }
        routing.error?.let { Text(it.resolve(context), color = MaterialTheme.colorScheme.error) }
    }
}

private fun AudioRouteOption.outputIcon(): UiIcon =
    when (kind) {
        AudioRouteKind.SPEAKER -> UiIcon.Volume
        AudioRouteKind.BLUETOOTH -> UiIcon.Radio
        AudioRouteKind.WIRED, AudioRouteKind.USB, AudioRouteKind.EARPIECE -> UiIcon.Headphones
        AudioRouteKind.SYSTEM, AudioRouteKind.OTHER -> UiIcon.Audio
    }

private fun AudioRouteOption.outputSummary(): Int? =
    when {
        kind == AudioRouteKind.SYSTEM -> R.string.audio_route_system_summary
        kind == AudioRouteKind.BLUETOOTH && bluetoothCall -> R.string.audio_route_bluetooth_call_summary
        kind == AudioRouteKind.BLUETOOTH -> R.string.audio_route_bluetooth_media_summary
        kind == AudioRouteKind.SPEAKER -> R.string.audio_route_speaker_summary
        kind == AudioRouteKind.EARPIECE -> R.string.audio_route_earpiece_summary
        else -> null
    }

private fun List<AudioInputOption>.labeledInputs(context: Context): List<Pair<AudioInputOption, String>> {
    val entries = map { it to it.inputLabel(context) }
    val counts = entries.groupingBy { it.second.lowercase() }.eachCount()
    val usedLabels = counts.keys.toMutableSet()
    val occurrences = mutableMapOf<String, Int>()
    return entries.map { (device, label) ->
        val labelKey = label.lowercase()
        val displayedLabel =
            if (counts.getValue(labelKey) > 1) {
                var occurrence = occurrences.getOrDefault(labelKey, 0)
                var candidate: String
                do {
                    occurrence++
                    candidate = context.getString(R.string.audio_device_input_numbered, label, occurrence)
                } while (!usedLabels.add(candidate.lowercase()))
                occurrences[labelKey] = occurrence
                candidate
            } else {
                label
            }
        device to displayedLabel
    }
}

private fun AudioInputOption.inputLabel(context: Context): String {
    val label =
        context.getString(
            when (kind) {
                AudioInputKind.AUTOMATIC -> R.string.audio_device_input_auto
                AudioInputKind.BUILTIN ->
                    when (builtInPosition) {
                        BuiltInMicrophonePosition.BOTTOM -> R.string.audio_device_builtin_microphone_bottom
                        BuiltInMicrophonePosition.BACK -> R.string.audio_device_builtin_microphone_back
                        BuiltInMicrophonePosition.FRONT -> R.string.audio_device_builtin_microphone_front
                        BuiltInMicrophonePosition.TOP -> R.string.audio_device_builtin_microphone_top
                        null -> R.string.audio_device_builtin_microphone
                    }
                AudioInputKind.WIRED -> R.string.audio_route_wired
                AudioInputKind.USB -> R.string.audio_route_usb
                AudioInputKind.LE_AUDIO -> R.string.audio_device_bluetooth_le_mic
                AudioInputKind.OTHER -> R.string.audio_route_other
            },
        )
    val name = deviceName?.takeUnless { it.equals(label, ignoreCase = true) }
    return name?.let { context.getString(R.string.audio_route_with_device, label, it) } ?: label
}
