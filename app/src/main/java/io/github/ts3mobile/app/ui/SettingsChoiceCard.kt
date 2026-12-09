package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsChoiceCard(
    title: String,
    selected: Boolean,
    enabled: Boolean = true,
    preview: @Composable () -> Unit,
    onSelect: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.48f
    val borderColor = if (selected) palette.primary.copy(alpha = alpha) else palette.outlineVariant
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) palette.primaryContainer else palette.surface,
        contentColor = (if (selected) palette.onPrimaryContainer else palette.onSurface).copy(alpha = alpha),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 76.dp)
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            preview()
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
    }
}

/** Unified rich radio card with 1.5 dp selected border and trailing indicator. */
@Composable
internal fun SettingsOptionCard(
    title: String,
    summary: String? = null,
    selected: Boolean,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    onSelect: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.48f
    val contentColor = (if (selected) palette.onPrimaryContainer else palette.onSurface).copy(alpha = alpha)
    val borderColor = if (selected) palette.primary.copy(alpha = alpha) else palette.outlineVariant
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) palette.primaryContainer else palette.surface,
        contentColor = contentColor,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = contentColor)
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant.copy(alpha = alpha))
                }
            }
            trailingAction?.invoke()
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
    }
}

/** Unified lightweight radio row without nested white card backgrounds. */
@Composable
internal fun SettingsFlatRadioRow(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.48f
    val textColor =
        (if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface).copy(alpha = alpha)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
        )
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}
