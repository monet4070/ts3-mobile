package io.github.ts3mobile.app.appearance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.FeatureAction
import io.github.ts3mobile.app.ui.FeatureNotice
import io.github.ts3mobile.app.ui.SectionLabel
import io.github.ts3mobile.app.ui.SettingsChoiceCard
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.UiIcon

@Composable
internal fun InlineAppearanceSection(
    state: ThemePreferenceState,
    onSelect: (ThemeMode) -> Unit,
    onRetry: () -> Unit,
    onReset: () -> Unit,
    enabled: Boolean = true,
) {
    val interactive = enabled && !state.busy && state.status != ThemePreferenceStatus.READ_FAILED
    val failed = state.status == ThemePreferenceStatus.READ_FAILED || state.status == ThemePreferenceStatus.WRITE_FAILED
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.appearance_title), Modifier.padding(start = 4.dp).semantics { heading() })
        SettingsSection(stringResource(R.string.appearance_mode_title), UiIcon.Sliders) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stacked = LocalDensity.current.fontScale > 1.35f || maxWidth < 290.dp
                if (stacked) {
                    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            SettingsChoiceCard(
                                title = stringResource(mode.label()),
                                selected = mode == state.mode,
                                enabled = interactive,
                                preview = { ThemeSwatch(mode) },
                                onSelect = { onSelect(mode) },
                            )
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            CompactThemePreviewCard(
                                mode = mode,
                                selected = mode == state.mode,
                                enabled = interactive,
                                modifier = Modifier.weight(1f),
                                onSelect = { onSelect(mode) },
                            )
                        }
                    }
                }
            }
            if (failed) {
                FeatureNotice(UiIcon.Info, stringResource(state.status.label()), error = true)
                FeatureAction(UiIcon.Refresh, stringResource(R.string.action_retry_control), onRetry, Modifier.fillMaxWidth())
                FeatureAction(UiIcon.Sliders, stringResource(R.string.appearance_reset), onReset, Modifier.fillMaxWidth())
            } else if (state.busy) {
                FeatureNotice(UiIcon.Refresh, stringResource(state.status.label()))
            }
        }
    }
}

@Composable
private fun CompactThemePreviewCard(
    mode: ThemeMode,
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
        Column(
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemeSwatch(mode, Modifier.fillMaxWidth().height(54.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selected) {
                    AppIcon(UiIcon.Check, null, Modifier.size(14.dp), tint = palette.primary.copy(alpha = alpha))
                }
                Text(
                    text = stringResource(mode.label()),
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
