package io.github.ts3mobile.app.updates

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class UpdateInstallScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun activeInstallLocksChannelAndCheckWithoutHidingCancelOrBrowserFallback() {
        val release = updateUiRelease()
        val installed = InstalledAppVersion("1.0.0", 14, OFFICIAL_APPLICATION_ID, 35, setOf("b".repeat(64)))
        val apk = File("cached.apk")
        val install = mutableStateOf<UpdateInstallState>(UpdateInstallState.Idle)
        val check = mutableStateOf<UpdateCheck>(UpdateCheck.Complete(release))
        var browser = 0
        var cancels = 0
        var confirmations = 0
        rule.setContent {
            Ts3MobileTheme(false) {
                UpdatesScreen(
                    state = UpdateState(preferenceStatus = UpdatePreferenceStatus.SAVED, check = check.value),
                    installed = installed,
                    onSelect = {},
                    onCheck = {},
                    onRetryPreference = {},
                    onReleasePage = {},
                    onDownload = {},
                    onClose = {},
                    installState = install.value,
                    onCancelInstall = { cancels++ },
                    onOpenInstallConfirmation = { confirmations++ },
                    onBrowserDownload = { browser++ },
                )
            }
        }
        rule.onNodeWithText("Download in browser").performScrollTo().performClick()
        rule.runOnIdle {
            install.value = UpdateInstallState.Downloading(release, 2, 5)
            check.value = UpdateCheck.Checking
        }
        assertChannelLocked()
        rule.onNodeWithText("Download in browser").performScrollTo().performClick()
        rule.runOnIdle { install.value = UpdateInstallState.Installing(release, apk) }
        assertChannelLocked()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.runOnIdle { install.value = UpdateInstallState.AwaitingConfirmation(release, apk, 42, UpdateInstallConfirmation {}) }
        assertChannelLocked()
        rule.onNodeWithText("Open install confirmation").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(2, browser)
            assertEquals(2, cancels)
            assertEquals(1, confirmations)
        }
    }

    private fun assertChannelLocked() {
        rule.onNodeWithText("Include prereleases").assertIsNotEnabled()
        rule.onNodeWithText("Check again").assertIsNotEnabled()
    }
}
