package io.github.ts3mobile.app.probe

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FloatingPttSettingsScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun showingTheOverlayRequiresPermissionAndAChannel() {
        val permission = mutableStateOf(false)
        val connected = mutableStateOf(false)
        var permissionVisits = 0
        var shows = 0
        rule.setContent {
            Ts3MobileTheme {
                FloatingPttSettingsScreen(
                    permission.value, connected.value, {}, { permissionVisits++ }, { shows++ }, false, {}, FloatingPttStyle.STANDARD, {},
                    notificationBlock = null,
                    onNotificationSettings = { error("must not open notification settings") },
                )
            }
        }
        val show = rule.onNodeWithText(rule.activity.getString(R.string.notification_show_floating_ptt))
        show.assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.ptt_overlay_permission)).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, permissionVisits)
            permission.value = true
        }
        show.performScrollTo().assertIsNotEnabled()
        rule.runOnIdle { connected.value = true }
        show.assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, shows) }
    }

    @Test fun autoShowIsIndependentOfTheManualButtonAndDoesNotRequestPermissions() {
        val autoShow = mutableStateOf(false)
        rule.setContent {
            Ts3MobileTheme {
                FloatingPttSettingsScreen(
                    overlayAllowed = false,
                    channelReady = false,
                    onBack = {},
                    onPermissionSettings = { error("must not request permissions") },
                    onShow = { error("must not show while editing the preference") },
                    autoShow = autoShow.value,
                    onAutoShowChanged = { autoShow.value = it },
                    style = FloatingPttStyle.STANDARD,
                    onStyleChanged = {},
                    notificationBlock = null,
                    onNotificationSettings = { error("must not open notification settings") },
                )
            }
        }
        val toggle = rule.onNodeWithText(rule.activity.getString(R.string.ptt_auto_show)).performScrollTo()
        toggle.assertIsOff().performClick()
        toggle.assertIsOn()
        toggle.performClick()
        toggle.assertIsOff()
    }

    @Test fun livePreviewReactsToStyleAndExpandsListeningMuteOnTap() {
        val style = mutableStateOf(FloatingPttStyle.STANDARD)
        rule.setContent {
            Ts3MobileTheme {
                FloatingPttSettingsScreen(
                    overlayAllowed = true,
                    channelReady = false,
                    onBack = {},
                    onPermissionSettings = {},
                    onShow = {},
                    autoShow = false,
                    onAutoShowChanged = {},
                    style = style.value,
                    onStyleChanged = { style.value = it },
                    notificationBlock = null,
                    onNotificationSettings = {},
                )
            }
        }
        val speakerLabel = rule.activity.getString(R.string.ptt_live_preview_sample_speaker)
        rule.onNodeWithTag(FLOATING_PTT_LIVE_PREVIEW_PILL_TAG).assertIsDisplayed()
        rule.onNodeWithText(speakerLabel).assertIsDisplayed()
        rule.onNodeWithTag(FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG).assertDoesNotExist()

        rule.onNodeWithTag(FLOATING_PTT_LIVE_PREVIEW_PILL_TAG).performClick()
        rule.onNodeWithTag(FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG).assertIsDisplayed().performClick()

        rule.onNodeWithText(rule.activity.getString(R.string.ptt_minimal_style)).performScrollTo().performClick()
        rule.onNodeWithText(speakerLabel).assertDoesNotExist()
    }

    @Test fun bothStylesCanBeSelectedWithoutArmingTheOverlay() {
        val style = mutableStateOf(FloatingPttStyle.STANDARD)
        rule.setContent {
            Ts3MobileTheme {
                FloatingPttSettingsScreen(
                    overlayAllowed = false,
                    channelReady = false,
                    onBack = {},
                    onPermissionSettings = { error("must not request permissions") },
                    onShow = { error("must not show while editing the style") },
                    autoShow = false,
                    onAutoShowChanged = { error("must not change auto-show") },
                    style = style.value,
                    onStyleChanged = { style.value = it },
                    notificationBlock = null,
                    onNotificationSettings = { error("must not open notification settings") },
                )
            }
        }
        val standard = rule.onNodeWithText(rule.activity.getString(R.string.ptt_standard_style))
        val minimal = rule.onNodeWithText(rule.activity.getString(R.string.ptt_minimal_style))
        standard.assertIsSelected()
        minimal.performClick().assertIsSelected()
        standard.performClick().assertIsSelected()
    }

    @Test fun notificationBlockExplainsTheScopeAndOpensTheMatchingSettings() {
        val appBlock = FloatingPttNotificationBlock.App
        val channelBlock = FloatingPttNotificationBlock.Channel("existing-connection-channel")
        val block = mutableStateOf<FloatingPttNotificationBlock?>(appBlock)
        val intents = mutableListOf<Intent>()
        val packageName = rule.activity.packageName
        rule.setContent {
            Ts3MobileTheme {
                FloatingPttSettingsScreen(
                    overlayAllowed = true,
                    channelReady = true,
                    onBack = {},
                    onPermissionSettings = { error("must not open overlay permission settings") },
                    onShow = { error("must not show the overlay") },
                    autoShow = false,
                    onAutoShowChanged = {},
                    style = FloatingPttStyle.STANDARD,
                    onStyleChanged = {},
                    notificationBlock = block.value,
                    onNotificationSettings = { intents += it.settingsIntent(packageName) },
                )
            }
        }
        val openSettings = rule.onNodeWithText(rule.activity.getString(R.string.ptt_open_notification_settings))
        openSettings.performScrollTo()
        rule.onNodeWithText(rule.activity.getString(R.string.ptt_app_notifications_blocked)).assertIsDisplayed()
        openSettings.performClick()
        rule.runOnIdle { block.value = channelBlock }
        openSettings.performScrollTo()
        rule.onNodeWithText(rule.activity.getString(R.string.ptt_connection_notifications_blocked)).assertIsDisplayed()
        openSettings.performClick()
        rule.runOnIdle {
            assertEquals(
                listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS, Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS),
                intents.map { it.action },
            )
            assertEquals(listOf(packageName, packageName), intents.map { it.getStringExtra(Settings.EXTRA_APP_PACKAGE) })
            assertEquals(listOf(null, channelBlock.id), intents.map { it.getStringExtra(Settings.EXTRA_CHANNEL_ID) })
            assertTrue(intents.all { it.flags and Intent.FLAG_ACTIVITY_NO_USER_ACTION != 0 })
            block.value = null
        }
        openSettings.assertDoesNotExist()
    }
}
