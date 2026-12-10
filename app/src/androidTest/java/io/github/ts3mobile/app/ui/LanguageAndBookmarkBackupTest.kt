package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.bookmarks.BookmarkBackupState
import io.github.ts3mobile.app.bookmarks.BookmarkBackupStatus
import io.github.ts3mobile.app.bookmarks.BookmarkImportPreview
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.settings.AppLanguage
import io.github.ts3mobile.app.settings.AppLocaleController
import io.github.ts3mobile.app.settings.readCurrentAppLanguage
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LanguageAndBookmarkBackupTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inlineLanguageSectionShowsOptionsAndUpdatesSelection() {
        var selected by mutableStateOf(AppLanguage.FOLLOW_SYSTEM)
        rule.setContent {
            Ts3MobileTheme {
                InlineLanguageSection(
                    selected = selected,
                    onSelect = { selected = it },
                )
            }
        }

        rule.onNodeWithText(rule.activity.getString(R.string.language_follow_system)).assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText(rule.activity.getString(R.string.language_zh_cn)).performClick()
        rule.waitForIdle()
        assertEquals(AppLanguage.ZH_CN, selected)
        rule.onNodeWithText(rule.activity.getString(R.string.language_zh_cn)).assertIsSelected()
    }

    @Test
    fun bookmarkBackupDialogRendersExportToggleAndImportPreviewConfirmation() {
        var confirmed = false
        var backupState by mutableStateOf(BookmarkBackupState())
        val bookmarks =
            BookmarkState(
                entries =
                    listOf(
                        ServerBookmark(
                            id = "bm-ui-1",
                            name = "Squad",
                            host = "squad.example.invalid",
                            rememberPasswords = true,
                            password = "secret",
                        ),
                    ),
                loading = false,
            )

        rule.setContent {
            Ts3MobileTheme {
                BookmarkBackupDialog(
                    bookmarkState = bookmarks,
                    backupState = backupState,
                    onExport = { _, pass, conf ->
                        pass.fill('\u0000')
                        conf.fill('\u0000')
                    },
                    onImport = { it.fill('\u0000') },
                    onConfirmImport = { confirmed = true },
                    onCancel = {},
                    onReset = {},
                    onDismiss = {},
                )
            }
        }

        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords)).assertIsDisplayed().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_exclude_passwords_hint)).assertIsDisplayed()

        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_tab_import)).performClick()
        backupState =
            BookmarkBackupState(
                status = BookmarkBackupStatus.PREVIEW_READY,
                preview =
                    BookmarkImportPreview(
                        incomingCount = 3,
                        addedCount = 2,
                        updatedCount = 1,
                        skippedCount = 0,
                        overflowCount = 1,
                        incomingWithPasswordsCount = 1,
                        resultingCount = 50,
                    ),
            )
        rule.waitForIdle()

        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_preview_title)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_preview_overflow, 1)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_import_confirm)).performClick()
        assertTrue(confirmed)

        backupState = BookmarkBackupState(status = BookmarkBackupStatus.WRONG_FILE_IDENTITY_BACKUP)
        rule.waitForIdle()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_wrong_file_identity)).assertIsDisplayed()
    }

    @Test
    fun appLocaleControllerAppliesAndReadsBackPlatformLocale() {
        val context = rule.activity.applicationContext
        val controller = AppLocaleController(readCurrentAppLanguage(context))
        try {
            controller.select(context, AppLanguage.ZH_CN)
            assertEquals(AppLanguage.ZH_CN, readCurrentAppLanguage(context))

            controller.select(context, AppLanguage.EN)
            assertEquals(AppLanguage.EN, readCurrentAppLanguage(context))

            controller.select(context, AppLanguage.FOLLOW_SYSTEM)
            assertEquals(AppLanguage.FOLLOW_SYSTEM, readCurrentAppLanguage(context))
        } finally {
            controller.select(context, AppLanguage.FOLLOW_SYSTEM)
        }
    }
}
