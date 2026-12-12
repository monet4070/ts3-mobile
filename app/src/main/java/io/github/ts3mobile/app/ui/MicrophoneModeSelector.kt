package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode

@Composable
internal fun MicrophoneModeSelector(
    mode: MicrophoneMode,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onOpenMicrophoneSettings: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(role = Role.Button) { expanded = true }
                    .heightIn(min = 48.dp),
            shape = RoundedCornerShape(16.dp),
            color =
                if (expanded) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            contentColor =
                if (expanded) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    microphoneModeLabel(mode),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.width(4.dp))
                AppIcon(UiIcon.ChevronDown, null, Modifier.size(14.dp))
            }
        }
        if (expanded) {
            SessionSheet(stringResource(R.string.microphone_mode_section_title), { expanded = false }) {
                MicrophoneMode.entries.forEach { option ->
                    val selected = mode == option
                    val (icon, hint) =
                        when (option) {
                            MicrophoneMode.OFF -> UiIcon.MicOff to R.string.ptt_off_hint
                            MicrophoneMode.PUSH_TO_TALK -> UiIcon.Mic to R.string.ptt_hold_hint
                            MicrophoneMode.CONTINUOUS -> UiIcon.Radio to R.string.ptt_open_hint
                            MicrophoneMode.VOLUME_GATE -> UiIcon.Audio to R.string.ptt_gate_hint
                        }
                    val colors = MaterialTheme.colorScheme
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(if (selected) colors.primaryContainer else colors.surface)
                            .selectable(selected, role = Role.RadioButton) {
                                expanded = false
                                onMicrophoneModeChanged(option)
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIcon(icon, null, tint = colors.onPrimaryContainer)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(microphoneModeLabel(option), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        if (selected) AppIcon(UiIcon.Check, null, tint = colors.onPrimaryContainer)
                    }
                }
                if (onOpenMicrophoneSettings != null) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            expanded = false
                            onOpenMicrophoneSettings()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.stage_full_mic_settings),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(4.dp))
                        AppIcon(UiIcon.ChevronRight, null, Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun microphoneModeLabel(mode: MicrophoneMode): String =
    stringResource(
        when (mode) {
            MicrophoneMode.OFF -> R.string.microphone_mode_off
            MicrophoneMode.PUSH_TO_TALK -> R.string.microphone_mode_push_to_talk
            MicrophoneMode.CONTINUOUS -> R.string.microphone_mode_continuous
            MicrophoneMode.VOLUME_GATE -> R.string.microphone_mode_gate
        },
    )
