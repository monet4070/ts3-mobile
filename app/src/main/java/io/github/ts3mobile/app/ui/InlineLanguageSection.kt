package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.AppLanguage

@Composable
internal fun InlineLanguageSection(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.language_section_title), Modifier.padding(start = 4.dp).semantics { heading() })
        SettingsSection(stringResource(R.string.language_title), UiIcon.Settings) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stacked = LocalDensity.current.fontScale > 1.35f || maxWidth < 310.dp
                if (stacked) {
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppLanguage.entries.forEach { language ->
                            SettingsOptionCard(
                                title = languageLabel(language),
                                selected = language == selected,
                                enabled = enabled,
                                onSelect = { onSelect(language) },
                            )
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppLanguage.entries.forEach { language ->
                            CompactLanguageOption(
                                label = languageLabel(language),
                                selected = language == selected,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onSelect = { onSelect(language) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun languageLabel(language: AppLanguage): String =
    when (language) {
        AppLanguage.FOLLOW_SYSTEM -> stringResource(R.string.language_follow_system)
        AppLanguage.ZH_CN -> stringResource(R.string.language_zh_cn)
        AppLanguage.EN -> stringResource(R.string.language_en)
    }

@Composable
private fun CompactLanguageOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else 0.48f
    val contentColor = (if (selected) palette.onPrimaryContainer else palette.onSurface).copy(alpha = alpha)
    val borderColor = if (selected) palette.primary.copy(alpha = alpha) else palette.outlineVariant
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (selected) palette.primaryContainer else palette.surface,
        contentColor = contentColor,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            if (selected) {
                AppIcon(UiIcon.Check, null, Modifier.size(14.dp), tint = palette.primary.copy(alpha = alpha))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
