package io.github.ts3mobile.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.history.ServerHistoryEntry
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.UserMessage
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

class IntegratedScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    // Match UiFixture's explicit English locale, independently of the phone language.
    private fun text(
        id: Int,
        vararg arguments: Any,
    ): String {
        val configuration = Configuration(rule.activity.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        return rule.activity.createConfigurationContext(configuration).getString(id, *arguments)
    }

    @Test fun historySelectionClearsAnotherServersPasswordAndRemovalRemainsWired() {
        val fixture = UiFixture()
        val entry = ServerHistoryEntry("saved.example.com", 10000)
        fixture.history.value = listOf(entry)
        fixture.form.value = fixture.form.value.copy(password = "fixture-only")
        rule.setContent { fixture.Render() }
        rule.onNodeWithText(text(R.string.connection_port, entry.port.toString())).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(entry.host, fixture.form.value.host)
            assertEquals(entry.port.toString(), fixture.form.value.port)
            assertEquals("", fixture.form.value.password)
            assertEquals("Alex", fixture.form.value.nickname)
        }
        rule.onNodeWithText("Manage").performScrollTo().performClick()
        rule.onNodeWithContentDescription(text(R.string.action_remove_history_entry, entry.label))
            .performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf(entry), fixture.removedHistory) }
        rule.onNodeWithText(text(R.string.connection_port, entry.port.toString())).assertDoesNotExist()
    }

    @Test fun busyConnectionDisablesHistorySelectionAndRemoval() {
        val fixture = UiFixture()
        val entry = ServerHistoryEntry("saved.example.com", 9987)
        fixture.history.value = listOf(entry)
        fixture.state.value = fixture.state.value.copy(status = ConnectionStatus(ConnectionPhase.CONNECTING))
        rule.setContent { fixture.Render() }
        rule.onNodeWithText(text(R.string.connection_port, entry.port.toString())).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Manage").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription(text(R.string.action_remove_history_entry, entry.label)).assertDoesNotExist()
    }

    @Test fun failedHistoryStillShowsTheErrorAndConnectAction() {
        val fixture = UiFixture()
        fixture.historyError.value = true
        rule.setContent { fixture.Render() }
        rule.onNodeWithText(text(R.string.history_remove_failed)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Connect").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, fixture.connects) }
    }

    @Test fun backgroundPageRefreshesReleasesTransmissionAndPreservesAllActions() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Push to talk").performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.onNodeWithContentDescription(text(R.string.action_more)).performClick()
        val output = File(rule.activity.getExternalFilesDir(null), "ui-previews").apply { mkdirs() }
        File(output, "background-menu-open.png").outputStream().use {
            check(rule.onNode(hasTestTag("session_sheet")).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        rule.onNodeWithText(text(R.string.settings_title)).performClick()
        rule.onNodeWithText(text(R.string.background_and_notifications_title)).performScrollTo().performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, fixture.refreshes)
            assertEquals(true, fixture.transmission.first())
            assertEquals(false, fixture.transmission.last())
        }
        rule.onNode(isToggleable()).performScrollTo().performClick()
        rule.onNodeWithText(text(R.string.background_battery_exempt)).performScrollTo().performClick()
        rule.onNodeWithText(text(R.string.background_open_app_settings)).performScrollTo().performClick()
        rule.onNodeWithText(text(R.string.private_message_notification_settings)).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(listOf(true), fixture.keepCpuAwakeRequests)
            assertEquals(1, fixture.batterySettings)
            assertEquals(1, fixture.appSettings)
            assertEquals(1, fixture.notificationSettings)
        }
        rule.onNodeWithContentDescription(text(R.string.settings_back)).performClick()
        rule.onNodeWithText(text(R.string.settings_title)).assertIsDisplayed()
    }

    @Test fun deferredMicrophoneShowsTheRemotePausedState() {
        val fixture = UiFixture(connected = true)
        fixture.state.value =
            fixture.state.value.copy(
                microphoneMode = MicrophoneMode.CONTINUOUS,
                microphoneError = UserMessage.MicrophoneResumeInApp,
            )
        rule.setContent { fixture.Render() }
        rule.onNodeWithText(text(R.string.microphone_state_deferred)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.microphone_state_starting)).assertDoesNotExist()
    }

    @Test fun integratedHistoryChinesePreview() {
        val fixture = UiFixture()
        fixture.history.value = listOf(ServerHistoryEntry("saved.example.com", 9987))
        rule.setContent { fixture.Render(locale = "zh-CN") }
        rule.onNodeWithText("端口 9987").performScrollTo().assertIsDisplayed()
        val output = File(rule.activity.getExternalFilesDir(null), "ui-previews").apply { mkdirs() }
        File(output, "integrated-history-zh.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
