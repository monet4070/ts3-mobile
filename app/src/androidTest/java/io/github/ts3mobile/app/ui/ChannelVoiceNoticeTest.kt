package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChannelVoiceNoticeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theResumeButtonRestoresTheChosenGateModeOnlyAfterATap() {
        val fixture = UiFixture(connected = true)
        val state = fixture.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE, microphonePausedForChannel = true)
        val choices = mutableListOf<MicrophoneMode>()
        rule.setContent { ChannelVoiceNotice(state) { choices += it } }
        rule.runOnIdle { assertEquals(emptyList<MicrophoneMode>(), choices) }
        rule.onNodeWithText(rule.activity.getString(R.string.voice_channel_resume, "Lobby")).performClick()
        rule.runOnIdle { assertEquals(listOf(MicrophoneMode.VOLUME_GATE), choices) }
    }

    @Test fun aPendingMoveHasNoResumeButtonAndTheChatTabNamesTheActualChannelOnFailure() {
        val fixture = UiFixture(connected = true)
        fixture.state.value = fixture.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE, switchingChannelId = 2)
        rule.setContent { fixture.Render(fontScale = 1.4f) }
        rule.onNodeWithText("Confirming your channel. Microphone paused.").assertIsDisplayed()
        rule.onNodeWithText("Resume in Lobby").assertDoesNotExist()
        rule.onNodeWithText("Chat").performClick()
        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(switchingChannelId = null, microphonePausedForChannel = true)
        }
        rule.onNodeWithText("Resume in Lobby").assertIsDisplayed()
        rule.onNodeWithText("Resume in Design studio").assertDoesNotExist()
        rule.onNodeWithText("Mute microphone").performClick()
        rule.runOnIdle { assertEquals(MicrophoneMode.OFF, fixture.state.value.microphoneMode) }
    }
}
