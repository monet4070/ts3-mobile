package io.github.ts3mobile.app.ui

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.bookmarks.BookmarkBackupState
import io.github.ts3mobile.app.bookmarks.BookmarkBackupStatus
import io.github.ts3mobile.app.bookmarks.BookmarkImportPreview
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.settings.AppLanguage
import io.github.ts3mobile.app.settings.AppLocaleController
import io.github.ts3mobile.app.settings.LOCALE_MIGRATION_KEY
import io.github.ts3mobile.app.settings.LOCALE_PREFS_NAME
import io.github.ts3mobile.app.settings.readCurrentAppLanguage
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LanguageAndBookmarkBackupTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun emptyBookmarksDefaultToImportAndRequireAValidPassphrase() {
        rule.setContent { BackupDialog(BookmarkState(loading = false)) }
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_tab_import)).assertIsSelected()
        val importAction = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_import_action))
        importAction.assertIsNotEnabled()
        val passphrase = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase))
        passphrase.performTextReplacement("short")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_invalid_passphrase)).performScrollTo().assertIsDisplayed()
        importAction.assertIsNotEnabled()
        passphrase.performTextReplacement("fixture exact passphrase")
        importAction.assertIsEnabled()
    }

    @Test
    fun invalidOrMismatchedExportPassphrasesShowErrorsWithoutSubmitting() {
        rule.setContent { BackupDialog(savedBookmarks()) }
        val exportAction = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_export_action))
        val passphrase = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase))
        val confirmation = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase_confirm))
        passphrase.performScrollTo().performTextReplacement("short")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_invalid_passphrase)).performScrollTo().assertIsDisplayed()
        exportAction.assertIsNotEnabled()
        passphrase.performScrollTo().performTextReplacement("fixture exact passphrase")
        confirmation.performScrollTo().performTextReplacement("fixture wrong passphrase")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase_mismatch)).performScrollTo().assertIsDisplayed()
        exportAction.assertIsNotEnabled()
        confirmation.performScrollTo().performTextReplacement("fixture exact passphrase")
        exportAction.assertIsEnabled()
    }

    @Test
    fun importTabIsRestoredWithoutSavingThePassphrase() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { BackupDialog(savedBookmarks()) }
        val importTab = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_tab_import))
        importTab.performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase))
            .performTextReplacement("fixture exact passphrase")
        val importAction = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_import_action))
        importAction.assertIsEnabled()

        restoration.emulateSavedInstanceStateRestore()

        importTab.assertIsSelected()
        importAction.assertIsNotEnabled()
    }

    @Test
    fun exportStillExcludesSavedPasswordsAfterConfigurationRestoration() {
        val saved = savedBookmarks()
        val withPasswords =
            saved.copy(
                entries =
                    listOf(
                        saved.entries.single().copy(
                            rememberPasswords = true,
                            password = "fixture-server",
                            channelPassword = "fixture-channel",
                        ),
                    ),
            )
        var includedPasswords: Boolean? = null
        val restoration = StateRestorationTester(rule)
        restoration.setContent { BackupDialog(withPasswords, onExportPasswords = { includedPasswords = it }) }
        val include = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords))
        include.performScrollTo().assertIsOff()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_exclude_passwords_hint))
            .assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()

        include.performScrollTo().assertIsOff()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase))
            .performScrollTo().performTextReplacement("fixture backup passphrase")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase_confirm))
            .performScrollTo().performTextReplacement("fixture backup passphrase")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_export_action))
            .assertIsEnabled()
            .performClick()
        rule.runOnIdle { assertEquals(false, includedPasswords) }
    }

    @Test
    fun explicitPasswordOptInRestoresAndExportsSavedPasswords() {
        val saved = savedBookmarks()
        val withPasswords =
            saved.copy(
                entries =
                    listOf(
                        saved.entries.single().copy(
                            rememberPasswords = true,
                            password = "fixture-server",
                            channelPassword = "fixture-channel",
                        ),
                    ),
            )
        var includedPasswords: Boolean? = null
        val restoration = StateRestorationTester(rule)
        restoration.setContent { BackupDialog(withPasswords, onExportPasswords = { includedPasswords = it }) }
        val include = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords))
        include.performScrollTo().performClick().assertIsOn()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords_hint))
            .assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()

        include.performScrollTo().assertIsOn()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase))
            .performScrollTo().performTextReplacement("fixture backup passphrase")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_passphrase_confirm))
            .performScrollTo().performTextReplacement("fixture backup passphrase")
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_export_action))
            .assertIsEnabled()
            .performClick()
        rule.runOnIdle { assertEquals(true, includedPasswords) }
    }

    @Test
    fun openingEncryptedBackupClosesTheBookmarkList() {
        val fixture = UiFixture(connected = true)
        var showBackup by mutableStateOf(false)
        rule.setContent {
            fixture.Render(onOpenBookmarkBackup = { showBackup = true })
            if (showBackup) BackupDialog(savedBookmarks())
        }

        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Server bookmarks").performClick()
        val entry = rule.onNodeWithText("Encrypted backup & restore (.ts3mbkm)")
        entry.assertIsDisplayed().performClick()

        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_title)).assertIsDisplayed()
        entry.assertDoesNotExist()
    }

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

        val include = rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords))
        include.assertIsDisplayed().assertIsOff()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_exclude_passwords_hint))
            .assertIsDisplayed()
        include.performClick().assertIsOn()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_include_passwords_hint))
            .assertIsDisplayed()
        include.performClick().assertIsOff()
        rule.onNodeWithText(rule.activity.getString(R.string.bookmark_backup_exclude_passwords_hint))
            .assertIsDisplayed()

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
        val original = readCurrentAppLanguage(context)
        val controller = AppLocaleController(original)
        try {
            controller.select(context, AppLanguage.ZH_CN)
            assertEquals(AppLanguage.ZH_CN, readCurrentAppLanguage(context))
            assertEquals(AppLanguage.ZH_CN, controller.language.value)

            controller.select(context, AppLanguage.EN)
            assertEquals(AppLanguage.EN, readCurrentAppLanguage(context))
            assertEquals(AppLanguage.EN, controller.language.value)

            controller.select(context, AppLanguage.FOLLOW_SYSTEM)
            assertEquals(AppLanguage.FOLLOW_SYSTEM, readCurrentAppLanguage(context))
            assertEquals(AppLanguage.FOLLOW_SYSTEM, controller.language.value)
        } finally {
            controller.select(context, original)
        }
    }

    @Test
    fun legacyStoredLanguageMigratesOnceToPlatformLocale() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val context = rule.activity.applicationContext
        val manager = context.getSystemService(LocaleManager::class.java) ?: return
        val preferences = context.getSharedPreferences(LOCALE_PREFS_NAME, Context.MODE_PRIVATE)
        val originalLocales = manager.applicationLocales
        val hadLanguage = preferences.contains("language")
        val previousLanguage = preferences.getString("language", null)
        val hadMigration = preferences.contains(LOCALE_MIGRATION_KEY)
        val previousMigration = preferences.getBoolean(LOCALE_MIGRATION_KEY, false)
        try {
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            preferences.edit()
                .remove(LOCALE_MIGRATION_KEY)
                .putString("language", "en")
                .commit()

            assertEquals(AppLanguage.EN, readCurrentAppLanguage(context))
            assertEquals("en", manager.applicationLocales.get(0).toLanguageTag())
            assertTrue(preferences.getBoolean(LOCALE_MIGRATION_KEY, false))

            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            assertEquals(AppLanguage.FOLLOW_SYSTEM, readCurrentAppLanguage(context))
        } finally {
            manager.applicationLocales = originalLocales
            val editor = preferences.edit()
            if (hadLanguage) editor.putString("language", previousLanguage) else editor.remove("language")
            if (hadMigration) {
                editor.putBoolean(LOCALE_MIGRATION_KEY, previousMigration)
            } else {
                editor.remove(LOCALE_MIGRATION_KEY)
            }
            editor.commit()
        }
    }

    @Composable
    private fun BackupDialog(
        bookmarks: BookmarkState,
        onExportPasswords: (Boolean) -> Unit = {},
    ) {
        Ts3MobileTheme {
            BookmarkBackupDialog(
                bookmarkState = bookmarks,
                backupState = BookmarkBackupState(),
                onExport = { includePasswords, passphrase, confirmation ->
                    passphrase.fill('\u0000')
                    confirmation.fill('\u0000')
                    onExportPasswords(includePasswords)
                },
                onImport = { it.fill('\u0000') },
                onConfirmImport = {},
                onCancel = {},
                onReset = {},
                onDismiss = {},
            )
        }
    }

    private fun savedBookmarks() =
        BookmarkState(
            entries = listOf(ServerBookmark(id = "fixture-bookmark", name = "Fixture", host = "voice.example.invalid")),
            loading = false,
        )
}
