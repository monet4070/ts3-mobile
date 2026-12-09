package io.github.ts3mobile.app.updates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.UiIcon
import java.util.Locale

@Composable
internal fun ReleaseNotesPreview(
    release: UpdateRelease,
    onExpand: () -> Unit,
) {
    val preferChinese = isChineseLocale()
    val localized = remember(release.notes) { parseLocalizedReleaseNotes(release.notes) }
    SettingsSection(stringResource(R.string.updates_release_notes), UiIcon.Info) {
        ReleaseNotesMarkdown(localized.resolve(preferChinese), Modifier.fillMaxWidth(), preview = true)
        OutlinedButton(onClick = onExpand, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.updates_expand_notes))
        }
    }
}

/** The reader replaces the body, keeping close and collapse outside the scrollable notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReleaseNotesReader(
    release: UpdateRelease,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultChinese = isChineseLocale()
    val localized = remember(release.notes) { parseLocalizedReleaseNotes(release.notes) }
    var showChinese by rememberSaveable(release.versionCode, release.notes, defaultChinese) {
        mutableStateOf(defaultChinese)
    }
    val scrollState = rememberScrollState()
    LaunchedEffect(showChinese) {
        scrollState.scrollTo(0)
    }
    Column(modifier) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(R.string.updates_release_notes),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            release.versionName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onCollapse) { Text(stringResource(R.string.updates_collapse_notes)) }
                }
                if (localized.isBilingual) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected = !showChinese,
                            onClick = { showChinese = false },
                            label = { Text(stringResource(R.string.updates_notes_lang_en)) },
                        )
                        FilterChip(
                            selected = showChinese,
                            onClick = { showChinese = true },
                            label = { Text(stringResource(R.string.updates_notes_lang_zh)) },
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.weight(1f).verticalScroll(scrollState).padding(20.dp)) {
            ReleaseNotesMarkdown(localized.resolve(showChinese), Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun isChineseLocale(): Boolean {
    val locales = LocalConfiguration.current.locales
    val primary = if (locales.isEmpty) Locale.getDefault() else locales[0]
    return primary?.language.equals("zh", ignoreCase = true)
}
