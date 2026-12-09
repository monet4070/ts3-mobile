package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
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
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = UnifiedMenuShape,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            MicrophoneMode.entries.forEach { option ->
                val selected = mode == option
                DropdownMenuItem(
                    text = {
                        Text(
                            microphoneModeLabel(option),
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    leadingIcon = {
                        if (selected) {
                            AppIcon(UiIcon.Check, null, tint = MaterialTheme.colorScheme.primary)
                        } else {
                            Spacer(Modifier.size(20.dp))
                        }
                    },
                    onClick = {
                        expanded = false
                        onMicrophoneModeChanged(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun microphoneModeLabel(mode: MicrophoneMode): String =
    stringResource(
        when (mode) {
            MicrophoneMode.OFF -> R.string.microphone_mode_off
            MicrophoneMode.PUSH_TO_TALK -> R.string.microphone_mode_push_to_talk
            MicrophoneMode.CONTINUOUS -> R.string.microphone_mode_continuous
            MicrophoneMode.VOLUME_GATE -> R.string.microphone_mode_gate
        },
    )
