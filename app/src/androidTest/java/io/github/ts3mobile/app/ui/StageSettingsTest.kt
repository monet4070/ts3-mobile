package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.appearance.StageCrop
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class StageSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun appearanceShortcutReturnsToOriginAndCanStopAMicrophoneDuringChannelConfirmation() {
        val fixture = UiFixture(connected = true)
        fixture.state.value = fixture.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE, switchingChannelId = 2)
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Users").performClick()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Appearance").performScrollTo().performClick()
        rule.onNodeWithText("Microphone paused").assertIsDisplayed()
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle {
            assertEquals(MicrophoneMode.OFF, fixture.state.value.microphoneMode)
            fixture.state.value = fixture.state.value.copy(switchingChannelId = null)
        }
        rule.onNodeWithText("Stop").assertDoesNotExist()
        rule.onNodeWithText("Choose a photo").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Classic silhouette").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Sam").assertIsDisplayed()
        rule.runOnIdle { assertTrue(fixture.transmission.none { it }) }
    }

    @Test fun searchFindsTheExactBackgroundWithoutChangingItAndOfflinePreviewHasNoLiveActions() {
        val fixture = UiFixture()
        val store = (rule.activity.application as Ts3MobileApplication).stageAppearance
        rule.setContent { fixture.Render(locale = "zh-CN") }
        rule.openAppSettings("更多选项", "设置")
        rule.waitUntil(5000) { !store.state.value.loading }
        val before = store.state.value
        rule.onNodeWithContentDescription("搜索设置").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("潮汐灯塔")
        rule.onNode(hasText("潮汐灯塔") and !hasSetTextAction()).performClick()
        rule.onNodeWithText("潮汐灯塔").assertIsDisplayed()
        rule.onNodeWithText("查看频道").assertDoesNotExist()
        rule.onNodeWithText("关麦").assertDoesNotExist()
        rule.runOnIdle { assertEquals(before, store.state.value) }
        rule.onNodeWithText("频道预览").performScrollTo()
        save("appearance-overview")
        rule.onNodeWithText("从相册选择").performScrollTo().assertIsDisplayed()
        save("appearance-backgrounds")
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("麦克风设置").assertIsDisplayed()
    }

    @Test fun settingsSearchScrollsToNoiseSuppressionWithoutChangingTheMicrophone() {
        val fixture = UiFixture()
        val before = fixture.state.value.microphoneSettings
        rule.setContent { fixture.Render() }
        rule.openAppSettings()
        rule.onNodeWithContentDescription("Search settings").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("RNNoise")
        rule.onNodeWithText("RNNoise noise suppression").performClick()
        rule.onNodeWithText("RNNoise noise suppression").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(before, fixture.state.value.microphoneSettings)
            assertTrue(fixture.transmission.none { it })
        }
    }

    @Test fun cropDoesNotApplyUntilConfirmedAndStoppingVoiceKeepsZoom() {
        val source = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        var confirmed: StageCrop? = null
        val open = mutableStateOf(true)
        rule.setContent {
            Ts3MobileTheme {
                val microphone = if (open.value) LiveMicrophone(R.string.microphone_talking) { open.value = false } else null
                CompositionLocalProvider(LocalLiveMicrophone provides microphone) {
                    StageCropSheet(source, {}, {}) { crop, _ -> confirmed = crop }
                }
            }
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.stage_zoom))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        rule.onNodeWithText(rule.activity.getString(R.string.stage_stop)).performClick()
        rule.runOnIdle { assertEquals(null, confirmed) }
        rule.onNodeWithText(rule.activity.getString(R.string.stage_apply)).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(2f, confirmed?.zoom) }
    }

    @Test fun microphoneModeSheetOpensMicrophoneSettingsAndReturnsToSession() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Hold").performClick()
        rule.onNodeWithText("Full microphone settings").performScrollTo().performClick()
        rule.onNodeWithText("Microphone settings").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Hold").assertIsDisplayed()
    }

    @Test fun settingsSearchFindsPrioritySpeakerDuckingAndAdminQuickActions() {
        val fixture = UiFixture()
        rule.setContent { fixture.Render() }
        rule.openAppSettings()
        rule.onNodeWithContentDescription("Search settings").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Priority speaker")
        rule.onNodeWithText("Priority speaker ducking").performClick()
        rule.onNodeWithText("Priority speaker ducking").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Search settings").performClick()
        rule.onNodeWithContentDescription("Clear search").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Admin quick")
        rule.onNode(hasText("Admin quick actions") and hasAnyAncestor(hasTestTag("session_sheet"))).performClick()
        rule.onNodeWithText("Admin quick actions").assertIsDisplayed()
    }

    private fun save(name: String) {
        val folder = File(rule.activity.getExternalFilesDir(null), "ui-previews").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
