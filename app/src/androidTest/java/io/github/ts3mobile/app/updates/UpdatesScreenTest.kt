package io.github.ts3mobile.app.updates

import android.content.res.Configuration
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.core.view.descendants
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

class UpdatesScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val installed = InstalledAppVersion("1.0.0", 14, OFFICIAL_APPLICATION_ID, 35, setOf("b".repeat(64)))

    @Test fun availableReleaseExposesExplicitDownloadAndSwitchingChannelsRemovesTheOldResult() {
        val state =
            mutableStateOf(
                UpdateState(UpdateChannel.INCLUDE_PRERELEASES, UpdatePreferenceStatus.SAVED, UpdateCheck.Complete(updateUiRelease())),
            )
        var downloads = 0
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(state.value, installed, {
                    state.value = UpdateState(it, UpdatePreferenceStatus.SAVED, UpdateCheck.Checking)
                }, {}, {}, {}, { downloads++ }, {})
            }
        }
        rule.onNodeWithText("An update is available").performScrollTo().assertIsDisplayed()
        save("updates-en-available")
        rule.onNodeWithText("Download & install").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, downloads) }
        rule.onNodeWithText("Include prereleases").performScrollTo().performClick()
        rule.onNodeWithText("Download & install").assertDoesNotExist()
        rule.onNodeWithText("Checking GitHub Releases…").assertIsDisplayed()
    }

    @Test fun equalAndOlderVersionsNeverOfferADownload() {
        val state =
            mutableStateOf(
                UpdateState(
                    preferenceStatus = UpdatePreferenceStatus.SAVED,
                    check = UpdateCheck.Complete(updateUiRelease().copy(versionCode = 14)),
                ),
            )
        rule.setContent { Ts3MobileTheme(false) { UpdatesScreen(state.value, installed, {}, {}, {}, {}, {}, {}) } }
        rule.onNodeWithText("Your installed version is current or newer").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Download & install").assertDoesNotExist()
        rule.runOnIdle { state.value = state.value.copy(check = UpdateCheck.Complete(updateUiRelease().copy(versionCode = 13))) }
        rule.onNodeWithText("Download & install").assertDoesNotExist()
    }

    @Test fun failuresAndUnavailablePreferencesCannotLookLikeSuccessfulChecks() {
        val state =
            mutableStateOf(UpdateState(preferenceStatus = UpdatePreferenceStatus.SAVED, check = UpdateCheck.Failed(UpdateFailure.NETWORK)))
        var retries = 0
        rule.setContent { Ts3MobileTheme(false) { UpdatesScreen(state.value, installed, {}, {}, { retries++ }, {}, {}, {}) } }
        rule.onNodeWithText("Could not reach GitHub. Check your connection and try again.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Your installed version is current or newer").assertDoesNotExist()
        rule.onNodeWithText("Download & install").assertDoesNotExist()
        rule.runOnIdle { state.value = UpdateState(preferenceStatus = UpdatePreferenceStatus.READ_FAILED) }
        rule.onNodeWithText("Include prereleases").assertIsNotEnabled()
        rule.onNodeWithText("Check again").assertIsNotEnabled()
        rule.onNodeWithText("Retry").performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun chineseLargeTextLongNotesKeepDownloadAndCloseReachable() {
        var downloads = 0
        var closes = 0
        rule.setContent {
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, 1.8f),
            ) {
                Ts3MobileTheme(true) {
                    UpdatesScreen(
                        UpdateState(
                            UpdateChannel.INCLUDE_PRERELEASES,
                            UpdatePreferenceStatus.SAVED,
                            UpdateCheck.Complete(updateUiRelease().copy(notes = longUpdateNotes)),
                        ),
                        installed,
                        {},
                        {},
                        {},
                        {},
                        { downloads++ },
                        { closes++ },
                    )
                }
            }
        }
        val backTop = rule.onNodeWithContentDescription("返回").fetchSemanticsNode().boundsInRoot.top
        rule.onNodeWithText("下载并安装").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("展开更新说明").performScrollTo().performClick()
        repeat(3) { rule.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        rule.onNodeWithContentDescription("返回").assertIsDisplayed()
        rule.onNodeWithText("收起更新说明").assertIsDisplayed()
        assertEquals(backTop, rule.onNodeWithContentDescription("返回").fetchSemanticsNode().boundsInRoot.top)
        save("updates-zh-large-dark")
        rule.onNodeWithText("收起更新说明").performClick()
        rule.onNodeWithText("展开更新说明").assertIsDisplayed()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.runOnIdle { assertEquals(1 to 1, downloads to closes) }
    }

    @Test fun scrollingLongNotesKeepsControlsFixedAndCollapseReturnsToTheSamePosition() {
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    UpdateState(
                        preferenceStatus = UpdatePreferenceStatus.SAVED,
                        check = UpdateCheck.Complete(updateUiRelease().copy(notes = longUpdateNotes)),
                    ),
                    installed,
                    {},
                    {},
                    {},
                    {},
                    {},
                    {},
                )
            }
        }
        val backBounds = rule.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Show full notes").performScrollTo()
        val expandBounds = rule.onNodeWithText("Show full notes").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Show full notes").performClick()
        save("updates-en-markdown-top")
        repeat(3) { rule.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        rule.onNodeWithText("Show less").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").assertIsDisplayed()
        assertEquals(backBounds, rule.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot)
        save("updates-en-markdown-reader")
        rule.onNodeWithText("Show less").performClick()
        rule.onNodeWithText("Show full notes").assertIsDisplayed()
        assertEquals(expandBounds, rule.onNodeWithText("Show full notes").fetchSemanticsNode().boundsInRoot)
        save("updates-en-returned-summary")
    }

    @Test fun chineseReaderArrowReturnsToSummaryBeforeLeavingThePage() {
        var closes = 0
        rule.setContent {
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
            ) {
                Ts3MobileTheme(false) {
                    UpdatesScreen(
                        UpdateState(
                            preferenceStatus = UpdatePreferenceStatus.SAVED,
                            check = UpdateCheck.Complete(updateUiRelease().copy(notes = longUpdateNotes)),
                        ),
                        installed,
                        {},
                        {},
                        {},
                        {},
                        {},
                        { closes++ },
                    )
                }
            }
        }
        save("updates-zh-summary")
        rule.onNodeWithText("展开更新说明").performScrollTo().performClick()
        save("updates-zh-markdown-top")
        rule.onNodeWithText("收起更新说明").assertIsDisplayed()
        val arrow = rule.onNodeWithContentDescription("返回")
        arrow.assertIsDisplayed().performClick()
        rule.onNodeWithText("展开更新说明").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, closes) }
        arrow.performClick()
        rule.runOnIdle { assertEquals(1, closes) }
    }

    @Test fun readingStateSurvivesRecreationAndBackCollapsesBeforeClosingThePage() {
        val restore = StateRestorationTester(rule)
        var closes = 0
        restore.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    UpdateState(
                        preferenceStatus = UpdatePreferenceStatus.SAVED,
                        check = UpdateCheck.Complete(updateUiRelease().copy(notes = longUpdateNotes)),
                    ),
                    installed,
                    {},
                    {},
                    {},
                    {},
                    {},
                    { closes++ },
                )
            }
        }
        rule.onNodeWithText("Show full notes").performScrollTo().performClick()
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Show less").assertIsDisplayed()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Show less").assertDoesNotExist()
        rule.onNodeWithText("Show full notes").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, closes) }
    }

    @Test fun aDifferentResultDoesNotKeepThePreviousNotesReaderOpen() {
        val state =
            mutableStateOf(
                UpdateState(
                    preferenceStatus = UpdatePreferenceStatus.SAVED,
                    check = UpdateCheck.Complete(updateUiRelease().copy(notes = longUpdateNotes)),
                ),
            )
        rule.setContent { Ts3MobileTheme(false) { UpdatesScreen(state.value, installed, {}, {}, {}, {}, {}, {}) } }
        rule.onNodeWithText("Show full notes").performScrollTo().performClick()
        rule.runOnIdle { state.value = state.value.copy(check = UpdateCheck.Checking) }
        rule.onNodeWithText("Show less").assertDoesNotExist()
        rule.onNodeWithText("Checking GitHub Releases…").performScrollTo().assertIsDisplayed()
        rule.runOnIdle { state.value = state.value.copy(check = UpdateCheck.Complete(updateUiRelease().copy(versionCode = 16))) }
        rule.onNodeWithText("Download & install").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Show less").assertDoesNotExist()
    }

    @Test fun inAppInstallProgressPermissionAndFailureFallbackStayReachable() {
        val release = updateUiRelease()
        val installState = mutableStateOf<UpdateInstallState>(UpdateInstallState.Downloading(release, 5_000_000L, 10_000_000L))
        var cancels = 0
        var permissionRequests = 0
        var browserDownloads = 0
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    state = UpdateState(preferenceStatus = UpdatePreferenceStatus.SAVED, check = UpdateCheck.Complete(release)),
                    installed = installed,
                    onSelect = {},
                    onCheck = {},
                    onRetryPreference = {},
                    onReleasePage = {},
                    onDownload = {},
                    onClose = {},
                    installState = installState.value,
                    onCancelInstall = { cancels++ },
                    onOpenInstallPermission = { permissionRequests++ },
                    onBrowserDownload = { browserDownloads++ },
                )
            }
        }
        rule.onNodeWithText("Downloading update… 50%", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, cancels)
            installState.value = UpdateInstallState.PermissionRequired(release, File("cached.apk"), promptPending = false)
        }
        rule.onNodeWithText("Allow app installs").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, permissionRequests)
            installState.value = UpdateInstallState.Failed(release, UpdateInstallFailure.NETWORK)
        }
        rule.onNodeWithText("Try again").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Download in browser").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, browserDownloads) }
    }

    @Test fun unsupportedAndroidDisablesDownloadAndDifferentSigningExplainsCompatibility() {
        val installedState = mutableStateOf(installed.copy(sdk = 25))
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    UpdateState(
                        preferenceStatus = UpdatePreferenceStatus.SAVED,
                        check = UpdateCheck.Complete(updateUiRelease()),
                    ),
                    installedState.value,
                    {
                    },
                    {},
                    {},
                    {},
                    {},
                    {},
                )
            }
        }
        rule.onNodeWithText("Download APK").performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { installedState.value = installed.copy(certificates = setOf("c".repeat(64))) }
        rule.onNodeWithText(
            "This release uses a different app ID or signing certificate. An in-place upgrade may be refused. " +
                "Do not uninstall or clear app data to resolve this.",
        ).performScrollTo().assertIsDisplayed()
    }

    @Test fun starCalloutAppearsWhenRepositoryCallbackIsProvided() {
        var repositoryOpens = 0
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    UpdateState(preferenceStatus = UpdatePreferenceStatus.SAVED, check = UpdateCheck.Complete(updateUiRelease())),
                    installed,
                    {},
                    {},
                    {},
                    {},
                    {},
                    {},
                    onOpenRepository = { repositoryOpens++ },
                )
            }
        }
        rule.onNodeWithText("Star on GitHub").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, repositoryOpens) }
    }

    @Test fun bilingualReleaseNotesMatchDeviceLocaleAndCanToggleInReader() {
        val bilingualNotes =
            """
            [English](#english) · [简体中文](#简体中文)

            <!-- lang:en -->
            ## English

            - English release highlight.

            ---

            <!-- lang:zh -->
            ## 简体中文

            - 中文更新重点说明。
            """.trimIndent()
        rule.setContent {
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.US) }
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
            ) {
                Ts3MobileTheme(false) {
                    UpdatesScreen(
                        UpdateState(
                            preferenceStatus = UpdatePreferenceStatus.SAVED,
                            check = UpdateCheck.Complete(updateUiRelease().copy(notes = bilingualNotes)),
                        ),
                        installed,
                        {},
                        {},
                        {},
                        {},
                        {},
                        {},
                    )
                }
            }
        }
        rule.onNodeWithText("Show full notes").performScrollTo()
        rule.runOnIdle {
            val previewText = renderedNotesText()
            assertTrue(previewText.contains("English release highlight."))
            assertFalse(previewText.contains("中文更新重点说明"))
        }
        rule.onNodeWithText("Show full notes").performClick()
        rule.onNodeWithText("English").assertIsDisplayed()
        rule.onNodeWithText("简体中文").assertIsDisplayed().performClick()
        rule.runOnIdle {
            val zhText = renderedNotesText()
            assertTrue(zhText.contains("中文更新重点说明"))
            assertFalse(zhText.contains("English release highlight."))
        }
        rule.onNodeWithText("English").performClick()
        rule.runOnIdle {
            val enText = renderedNotesText()
            assertTrue(enText.contains("English release highlight."))
            assertFalse(enText.contains("中文更新重点说明"))
        }
    }

    @Test fun chineseLocaleDefaultsToChineseSectionAndSingleLanguageHidesLanguageChips() {
        val bilingualNotes =
            """
            <!-- lang:en -->
            ## English
            - English summary.
            <!-- lang:zh -->
            ## 简体中文
            - 中文摘要内容。
            """.trimIndent()
        val notes = mutableStateOf(bilingualNotes)
        rule.setContent {
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(config),
                LocalConfiguration provides config,
            ) {
                Ts3MobileTheme(false) {
                    UpdatesScreen(
                        UpdateState(
                            preferenceStatus = UpdatePreferenceStatus.SAVED,
                            check = UpdateCheck.Complete(updateUiRelease().copy(notes = notes.value)),
                        ),
                        installed,
                        {},
                        {},
                        {},
                        {},
                        {},
                        {},
                    )
                }
            }
        }
        rule.onNodeWithText("展开更新说明").performScrollTo()
        rule.runOnIdle {
            val previewText = renderedNotesText()
            assertTrue(previewText.contains("中文摘要内容"))
            assertFalse(previewText.contains("English summary."))
        }
        rule.onNodeWithText("展开更新说明").performClick()
        rule.onNodeWithText("English").assertIsDisplayed()
        rule.onNodeWithText("简体中文").assertIsDisplayed()
        rule.runOnIdle { notes.value = "## Notes\n\n- Single language release only." }
        rule.onNodeWithText("展开更新说明").performScrollTo().performClick()
        rule.onNodeWithText("收起更新说明").assertIsDisplayed()
        rule.onNodeWithText("English").assertDoesNotExist()
        rule.onNodeWithText("简体中文").assertDoesNotExist()
    }

    private fun renderedNotesText(): String =
        (rule.activity.window.decorView as ViewGroup)
            .descendants
            .filterIsInstance<TextView>()
            .joinToString("\n") { it.text.toString() }

    private fun save(name: String) {
        val dir = File(rule.activity.getExternalFilesDir(null), "updates-ui").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
