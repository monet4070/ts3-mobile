package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
        shape = RoundedCornerShape(14.dp),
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
        shape = RoundedCornerShape(14.dp),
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

internal data class SettingsSegmentedOption(
    val label: String,
    val selected: Boolean,
    val enabled: Boolean = true,
    val onSelect: () -> Unit,
)

/** Compact horizontal segmented choice that stacks gracefully at large text or narrow widths. */
@Composable
internal fun SettingsSegmentedChoice(
    options: List<SettingsSegmentedOption>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = LocalDensity.current.fontScale > 1.35f || maxWidth < 290.dp
        if (stacked) {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option ->
                    SettingsOptionCard(
                        title = option.label,
                        selected = option.selected,
                        enabled = option.enabled,
                        onSelect = option.onSelect,
                    )
                }
            }
        } else {
            val palette = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                options.forEach { option ->
                    val alpha = if (option.enabled) 1f else 0.48f
                    val contentColor = (if (option.selected) palette.onPrimaryContainer else palette.onSurface).copy(alpha = alpha)
                    val borderColor = if (option.selected) palette.primary.copy(alpha = alpha) else palette.outlineVariant
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = CircleShape,
                        color = if (option.selected) palette.primaryContainer else palette.surface,
                        contentColor = contentColor,
                        border = BorderStroke(if (option.selected) 1.5.dp else 1.dp, borderColor),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .selectable(
                                    selected = option.selected,
                                    enabled = option.enabled,
                                    role = Role.RadioButton,
                                    onClick = option.onSelect,
                                )
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        ) {
                            if (option.selected) {
                                AppIcon(UiIcon.Check, null, Modifier.size(14.dp), tint = palette.primary.copy(alpha = alpha))
                            }
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}
