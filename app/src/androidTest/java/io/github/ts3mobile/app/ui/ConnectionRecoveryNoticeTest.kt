package io.github.ts3mobile.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.NetworkCheck
import io.github.ts3mobile.app.service.UserMessage
import io.github.ts3mobile.app.service.withStatus
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.audio.opus.PlaybackStatus
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConnectionRecoveryNoticeTest {
    @get:Rule val rule = createComposeRule()
    private val fixture = UiFixture(connected = true)
    private val online = fixture.state.value
    private val reconnecting = ConnectionStatus(ConnectionPhase.RECONNECTING)
    private val notice get() = rule.onNodeWithTag("recovery_status")

    @Test fun aHandoffIsNotAReconnectAndDetailsReleasePtt() {
        rule.setContent { fixture.Render() }
        notice.assertDoesNotExist()
        rule.onNodeWithContentDescription("Push to talk").performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.runOnIdle { fixture.state.value = online.copy(networkCheck = NetworkCheck.CHECKING) }
        rule.onNodeWithText("Checking connection…").assertIsDisplayed().performClick()
        rule.runOnIdle { assertFalse(fixture.transmission.last()) }
        rule.onNodeWithText("Playback not yet confirmed").assertIsDisplayed()
        rule.onNodeWithText("Press and hold to speak").assertIsDisplayed()
        rule.runOnIdle { fixture.state.value = online.copy(networkCheck = NetworkCheck.NOT_SUBMITTED) }
        rule.onNodeWithText("The connection check could not be sent. The session is still open.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close").performClick()
        rule.runOnIdle { fixture.state.value = online.copy(networkCheck = NetworkCheck.SERVER_REPLIED) }
        rule.onNodeWithText("Still connected after the network change").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(8_000)
        notice.assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, fixture.transmission.count { it }) }
    }

    @Test fun reconnectKeepsDraftAndSeparatesWaitingFromWelcomeBack() {
        fixture.chatStore.updateDraft("unsent")
        fixture.refreshChat()
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Chat").performClick()
        rule.runOnIdle {
            fixture.chatStore.pause(1, 1)
            fixture.refreshChat()
            fixture.state.value = online.withStatus(reconnecting, UserMessage.WaitingForNetwork)
        }
        rule.onNodeWithText("Waiting for a network").assertIsDisplayed()
        rule.runOnIdle { fixture.state.value = online.withStatus(reconnecting, UserMessage.Reconnecting(2)) }
        rule.onNodeWithText("Reconnect attempt 2 under way").assertIsDisplayed().performClick()
        rule.onNodeWithText("Listening paused until reconnection").assertIsDisplayed()
        rule.runOnIdle {
            fixture.state.value = online.copy(channelBeforeReconnect = 1, playbackMuted = true)
        }
        rule.onNodeWithTag("session_sheet").assertDoesNotExist()
        rule.onNodeWithText("Back in Lobby").assertIsDisplayed().performClick()
        rule.onNodeWithText("Listening muted").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals("unsent", fixture.chat.value.draft)
            assertTrue(fixture.state.value.playbackMuted)
            assertFalse(true in fixture.transmission)
        }
    }

    @Test fun temporaryLobbyIsNotTheResultAndReviewNeverJoinsOrRestartsTheMicrophone() {
        val pending = online.copy(channelBeforeReconnect = 2, switchingChannelId = 2, restoringChannelAfterReconnect = true)
        fixture.state.value = pending
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Chat").performClick()
        rule.onNodeWithText("Reconnected. Checking your channel…").assertIsDisplayed()
        notice.assertDoesNotExist()
        rule.runOnIdle { fixture.state.value = online.copy(channelBeforeReconnect = 2, playbackStatus = PlaybackStatus.PLAYING) }
        rule.onNodeWithText("Channel changed to Lobby").assertIsDisplayed().performClick()
        rule.onNodeWithText("Voice playback active").assertIsDisplayed()
        rule.onNodeWithText("View channel").performScrollTo().performClick()
        rule.onNodeWithTag("chat_draft").assertDoesNotExist()
        notice.assertDoesNotExist()
        rule.runOnIdle {
            assertTrue(fixture.joins.isEmpty())
            assertFalse(true in fixture.transmission)
        }
    }

    @Test fun largeChineseChatKeepsStopAndOutputReviewSeparateAfterReconnect() {
        rule.setContent { fixture.Render(locale = "zh", fontScale = 1.8f) }
        rule.onNodeWithText("聊天").performClick()
        rule.runOnIdle {
            fixture.state.value =
                online.copy(
                    channelBeforeReconnect = 2,
                    microphoneMode = MicrophoneMode.CONTINUOUS,
                    microphonePausedForChannel = true,
                    playbackMuted = true,
                    audioRouting = AudioRoutingState(safetyMuted = true),
                )
        }
        notice.assertIsDisplayed().performClick()
        rule.onNodeWithText("关麦").assertIsDisplayed().performClick()
        rule.onNode(hasText("选择收听设备") and hasAnyAncestor(hasTestTag("session_sheet"))).performScrollTo().performClick()
        rule.onNodeWithText("系统自动").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("playback_confirm_resume").assertDoesNotExist()
        rule.runOnIdle {
            assertTrue(fixture.state.value.playbackMuted)
            assertEquals(MicrophoneMode.OFF, fixture.state.value.microphoneMode)
            assertFalse(true in fixture.transmission)
        }
    }
}
