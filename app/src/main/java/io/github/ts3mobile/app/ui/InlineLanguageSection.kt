package io.github.ts3mobile.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.AppLanguage

@Composable
internal fun InlineLanguageSection(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    enabled: Boolean = true,
) {
    SettingsSection(stringResource(R.string.language_title), UiIcon.Settings) {
        SettingsSegmentedChoice(
            options =
                AppLanguage.entries.map { language ->
                    SettingsSegmentedOption(
                        label = languageLabel(language),
                        selected = language == selected,
                        enabled = enabled,
                        onSelect = { onSelect(language) },
                    )
                },
        )
    }
}

@Composable
private fun languageLabel(language: AppLanguage): String =
    when (language) {
        AppLanguage.FOLLOW_SYSTEM -> stringResource(R.string.language_follow_system)
        AppLanguage.ZH_CN -> stringResource(R.string.language_zh_cn)
        AppLanguage.EN -> stringResource(R.string.language_en)
    }
