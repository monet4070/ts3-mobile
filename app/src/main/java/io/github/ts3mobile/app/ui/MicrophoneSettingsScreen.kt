package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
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
    searchTarget: Int? = null,
) {
    val commit by rememberUpdatedState(onCommit)
    DisposableEffect(Unit) { onDispose { commit() } }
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
                modifier = Modifier.testTag("microphone_gate_section").searchTarget(searchTarget == R.string.microphone_gate_threshold),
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
            }
            SettingsSection(
                stringResource(R.string.microphone_mode_section_title),
                UiIcon.Mic,
                Modifier.searchTarget(searchTarget == R.string.microphone_mode_section_title),
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stacked = LocalDensity.current.fontScale > 1.35f || maxWidth < 280.dp
                    if (stacked) {
                        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MicrophoneMode.entries.forEach { mode ->
                                SettingsOptionCard(
                                    title = stringResource(mode.settingsLabelResource),
                                    selected = state.microphoneMode == mode,
                                    onSelect = { onMicrophoneModeChanged(mode) },
                                )
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            MicrophoneMode.entries.chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { mode ->
                                        MicrophoneModePill(
                                            label = stringResource(mode.settingsLabelResource),
                                            selected = state.microphoneMode == mode,
                                            modifier = Modifier.weight(1f),
                                            onSelect = { onMicrophoneModeChanged(mode) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            MicrophoneInputSection(state, onAudioInputSelected)
            SettingsSection(
                title = volumeLabel,
                modifier = Modifier.searchTarget(searchTarget == R.string.microphone_input_volume),
                icon = UiIcon.Mic,
                infoTitle = volumeLabel,
                infoBody = stringResource(R.string.microphone_gain_info),
            ) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    ) {
                        Text(
                            stringResource(R.string.microphone_volume_value, settings.volumePercent),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (settings.volumePercent != 100) {
                        OutlinedButton(
                            onClick = {
                                onChange(MicrophonePreferenceField.VOLUME, settings.copy(volumePercent = 100))
                                onCommit()
                            },
                            shape = CircleShape,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        ) {
                            Text(stringResource(R.string.microphone_volume_reset_100))
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MicrophoneInputVolumeSlider(
                        volumePercent = settings.volumePercent,
                        onVolumeChanged = { onChange(MicrophonePreferenceField.VOLUME, settings.copy(volumePercent = it)) },
                        onCommit = onCommit,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("0%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("100%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("200%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SettingsSection(
                title = stringResource(R.string.microphone_processing_title),
                icon = UiIcon.Sliders,
                infoTitle = stringResource(R.string.microphone_processing_title),
                infoBody = stringResource(R.string.microphone_processing_info),
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.microphone_noise_suppression),
                    modifier = Modifier.searchTarget(searchTarget == R.string.microphone_noise_suppression),
                    checked = settings.noiseSuppression,
                    onCheckedChange = { onChange(MicrophonePreferenceField.NOISE_SUPPRESSION, settings.copy(noiseSuppression = it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = stringResource(R.string.microphone_echo_cancellation),
                    modifier = Modifier.searchTarget(searchTarget == R.string.microphone_echo_cancellation),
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

@Composable
private fun MicrophoneModePill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val contentColor = if (selected) palette.onPrimaryContainer else palette.onSurface
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = if (selected) palette.primaryContainer else palette.surface,
        contentColor = contentColor,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) palette.primary else palette.outlineVariant),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            if (selected) {
                AppIcon(UiIcon.Check, null, Modifier.size(14.dp), tint = palette.primary)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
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
