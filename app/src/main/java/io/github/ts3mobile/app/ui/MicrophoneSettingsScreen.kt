package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.HardwarePttKey
import io.github.ts3mobile.app.settings.MicrophonePreferenceField
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import io.github.ts3mobile.audio.opus.EchoCancellationState
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MicrophoneSettingsScreen(
    state: TeamSpeakServiceState,
    snackbar: SnackbarHostState,
    onChange: (MicrophonePreferenceField, MicrophoneSettings) -> Unit,
    onBack: () -> Unit,
    preferenceStatus: MicrophonePreferenceStatus = MicrophonePreferenceStatus.SAVED,
    onCommit: () -> Unit = {},
    onRetry: () -> Unit = {},
    onReset: () -> Unit = {},
    levels: Flow<MicrophoneLevel?> = emptyFlow(),
    onPushToTalkChanged: (Boolean) -> Unit = {},
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit = {},
    onAudioInputSelected: (Int) -> Unit = {},
    trialController: MicrophoneTrialController? = null,
    hardwarePttKey: HardwarePttKey? = null,
    onHardwarePttKeyChanged: ((HardwarePttKey) -> Unit)? = null,
) {
    val commit by rememberUpdatedState(onCommit)
    DisposableEffect(Unit) { onDispose { commit() } }
    val appHardwarePtt = (LocalContext.current.applicationContext as? Ts3MobileApplication)?.hardwarePttPreferences
    val observedHardwarePttKey = appHardwarePtt?.key?.collectAsStateWithLifecycle()?.value ?: HardwarePttKey.OFF
    val activeHardwarePttKey = hardwarePttKey ?: observedHardwarePttKey
    val selectHardwarePttKey: (HardwarePttKey) -> Unit = onHardwarePttKeyChanged ?: { appHardwarePtt?.select(it) }
    val settings = state.microphoneSettings
    val preferenceFailed =
        preferenceStatus == MicrophonePreferenceStatus.READ_FAILED ||
            preferenceStatus == MicrophonePreferenceStatus.WRITE_FAILED
    val volumeLabel = stringResource(R.string.microphone_input_volume)
    var confirmReset by remember { mutableStateOf(false) }

    SettingsPage(R.string.microphone_settings, onBack, snackbar) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (preferenceFailed) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MicrophonePreferenceControls(preferenceStatus, onRetry, onReset = { confirmReset = true })
                    }
                }
            }
            SettingsSection(
                title = stringResource(R.string.microphone_trial_and_gate_title),
                icon = UiIcon.Activity,
                modifier = Modifier.testTag("microphone_gate_section"),
                infoTitle = stringResource(R.string.microphone_trial_title),
                infoBody = stringResource(R.string.microphone_trial_description),
            ) {
                InlineMicrophoneTrialSection(
                    state = state,
                    preferenceStatus = preferenceStatus,
                    trialController = trialController,
                    levels = levels,
                    onPushToTalkChanged = onPushToTalkChanged,
                    onMicrophoneModeChanged = onMicrophoneModeChanged,
                    onThresholdChange = {
                        onChange(MicrophonePreferenceField.GATE_THRESHOLD, settings.copy(gateThresholdDb = it))
                    },
                    onThresholdCommit = onCommit,
                )
                Text(
                    stringResource(R.string.microphone_gate_visual_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsSection(stringResource(R.string.microphone_mode_section_title), UiIcon.Mic) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MicrophoneMode.entries.forEach { mode ->
                        val selected = state.microphoneMode == mode
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            contentColor =
                                if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            border =
                                BorderStroke(
                                    if (selected) 1.5.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        ) {
                            Text(
                                text = stringResource(mode.settingsLabelResource),
                                modifier =
                                    Modifier
                                        .heightIn(min = 40.dp)
                                        .selectable(selected = selected, role = Role.RadioButton) { onMicrophoneModeChanged(mode) }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    stringResource(R.string.hardware_ptt_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HardwarePttKey.entries.forEach { option ->
                        val selected = activeHardwarePttKey == option
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            contentColor =
                                if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            border =
                                BorderStroke(
                                    if (selected) 1.5.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        ) {
                            Text(
                                text = stringResource(option.labelResource()),
                                modifier =
                                    Modifier
                                        .heightIn(min = 40.dp)
                                        .selectable(selected = selected, role = Role.RadioButton) { selectHardwarePttKey(option) }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.hardware_ptt_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MicrophoneInputSection(state, onAudioInputSelected)
            SettingsSection(volumeLabel, UiIcon.Mic) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        stringResource(R.string.microphone_volume_value, settings.volumePercent),
                        modifier = Modifier.align(Alignment.CenterVertically),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (settings.volumePercent != 100) {
                        OutlinedButton(
                            onClick = {
                                onChange(MicrophonePreferenceField.VOLUME, settings.copy(volumePercent = 100))
                                onCommit()
                            },
                            modifier = Modifier.align(Alignment.CenterVertically),
                        ) {
                            Text(stringResource(R.string.microphone_volume_reset_100))
                        }
                    }
                }
                MicrophoneInputVolumeSlider(
                    volumePercent = settings.volumePercent,
                    onVolumeChanged = { onChange(MicrophonePreferenceField.VOLUME, settings.copy(volumePercent = it)) },
                    onCommit = onCommit,
                )
                Text(
                    stringResource(R.string.microphone_gain_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsSection(stringResource(R.string.microphone_processing_title), UiIcon.Sliders) {
                SettingsToggleRow(
                    title = stringResource(R.string.microphone_noise_suppression),
                    checked = settings.noiseSuppression,
                    onCheckedChange = { onChange(MicrophonePreferenceField.NOISE_SUPPRESSION, settings.copy(noiseSuppression = it)) },
                    detail = stringResource(R.string.microphone_noise_suppression_summary),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = stringResource(R.string.microphone_echo_cancellation),
                    checked = settings.echoCancellation,
                    onCheckedChange = { onChange(MicrophonePreferenceField.ECHO_CANCELLATION, settings.copy(echoCancellation = it)) },
                    detail =
                        stringResource(
                            when (state.echoCancellationState) {
                                EchoCancellationState.PENDING -> R.string.microphone_echo_pending
                                EchoCancellationState.ENABLED -> R.string.microphone_echo_enabled
                                EchoCancellationState.DISABLED -> R.string.microphone_echo_disabled
                                EchoCancellationState.UNAVAILABLE -> R.string.microphone_echo_unavailable
                                EchoCancellationState.FAILED -> R.string.microphone_echo_failed
                            },
                        ),
                )
            }
            if (!preferenceFailed) {
                MicrophonePreferenceControls(preferenceStatus, onRetry, onReset = { confirmReset = true })
            }
        }
    }
    if (confirmReset) {
        InputDialog(
            onDismissRequest = { confirmReset = false },
            title = { FeatureTitle(UiIcon.Refresh, stringResource(R.string.microphone_reset_confirm_title)) },
            text = { FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_reset_confirm_body)) },
            confirmButton = {
                FeatureAction(
                    UiIcon.Refresh,
                    stringResource(R.string.microphone_reset_confirm_action),
                    {
                        confirmReset = false
                        onReset()
                    },
                    style = FeatureActionStyle.DESTRUCTIVE,
                )
            },
            dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), { confirmReset = false }) },
        )
    }
}

internal val MicrophoneMode.settingsLabelResource: Int
    get() =
        when (this) {
            MicrophoneMode.OFF -> R.string.microphone_mode_off
            MicrophoneMode.PUSH_TO_TALK -> R.string.microphone_mode_push_to_talk
            MicrophoneMode.CONTINUOUS -> R.string.microphone_mode_continuous
            MicrophoneMode.VOLUME_GATE -> R.string.microphone_mode_gate
        }

private fun HardwarePttKey.labelResource(): Int =
    when (this) {
        HardwarePttKey.OFF -> R.string.hardware_ptt_off
        HardwarePttKey.VOLUME_DOWN -> R.string.hardware_ptt_volume_down
        HardwarePttKey.VOLUME_UP -> R.string.hardware_ptt_volume_up
    }
