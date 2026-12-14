package io.github.ts3mobile.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.BuildConfig
import io.github.ts3mobile.app.R

@Composable
internal fun AboutUpdatesScreen(
    onCheckUpdates: () -> Unit,
    onOpenRepository: () -> Unit,
    onBack: () -> Unit,
    onOpenIssues: () -> Unit = {},
) {
    SettingsPage(R.string.about_updates_title, onBack) {
        SettingsSection(stringResource(R.string.app_name), UiIcon.Info) {
            Text(
                stringResource(R.string.about_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.about_open_source_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.about_contribute_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SettingsActionGroup(
            listOf(
                SettingsAction(R.string.updates_title, UiIcon.Refresh, onClick = onCheckUpdates),
                SettingsAction(R.string.about_feedback_action, UiIcon.Chat, external = true, onClick = onOpenIssues),
                SettingsAction(R.string.about_github_action, UiIcon.Star, external = true, onClick = onOpenRepository),
            ),
        )
    }
}
