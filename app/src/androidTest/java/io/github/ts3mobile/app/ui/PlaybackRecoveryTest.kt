package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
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
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingError
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlaybackRecoveryTest {
    @get:Rule val rule = createComposeRule()
    private val fixture = UiFixture(connected = true)
    private val earpiece = AudioRouteOption(1, AudioRouteKind.EARPIECE)
    private val speaker = AudioRouteOption(2, AudioRouteKind.SPEAKER)
    private val paused = AudioRoutingState(listOf(earpiece, speaker), earpiece.id, safetyMuted = true)
    private val review get() = rule.onNodeWithTag("playback_review")
    private val confirm get() = rule.onNodeWithTag("playback_confirm_resume")

    private fun pause(routing: AudioRoutingState = paused) {
        fixture.state.value = fixture.state.value.copy(playbackMuted = true, audioRouting = routing)
    }

    @Test fun normalMuteStillTogglesDirectly() {
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Mute speaker").performClick()
        rule.runOnIdle { assertTrue(fixture.state.value.playbackMuted) }
        review.assertDoesNotExist()
        rule.onNodeWithContentDescription("Unmute speaker").performClick()
        rule.runOnIdle { assertFalse(fixture.state.value.playbackMuted) }
    }

    @Test fun safetyMuteRequiresAnExplicitChoiceAndCanBeCancelled() {
        pause()
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Unmute speaker").assertDoesNotExist()
        review.assertIsDisplayed().performClick()
        confirm.assertDoesNotExist()
        rule.onNodeWithText("Earpiece").performScrollTo().performClick()
        rule.onNodeWithText("Keep muted").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(fixture.state.value.playbackMuted) }
        review.performClick()
        confirm.assertDoesNotExist()
        rule.onNodeWithText("Earpiece").performScrollTo().performClick()
        confirm.performScrollTo().performClick()
        rule.runOnIdle {
            assertFalse(fixture.state.value.playbackMuted)
            assertFalse(true in fixture.transmission)
        }
    }

    @Test fun selectionMustSucceedAndCannotOutliveTheRouteOrSession() {
        pause(paused.copy(error = AudioRoutingError(AudioRoutingErrorKind.DEVICE_DISCONNECTED)))
        rule.setContent { fixture.Render() }
        review.performClick()
        rule.onNodeWithText("Speaker").performScrollTo().performClick()
        confirm.assertDoesNotExist()
        rule.runOnIdle { pause(paused.copy(selectedRouteId = speaker.id, switching = true)) }
        confirm.assertDoesNotExist()
        rule.runOnIdle { pause(paused.copy(selectedRouteId = speaker.id)) }
        confirm.assertExists()
        rule.runOnIdle { pause(paused.copy(routes = listOf(earpiece))) }
        confirm.assertDoesNotExist()
        rule.onNodeWithText("Earpiece").performScrollTo().performClick()
        confirm.assertExists()
        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(bookmarkConnection = BookmarkConnection("new", "fixture.invalid", 9987, "Test"))
        }
        confirm.assertDoesNotExist()
        rule.onNodeWithTag("session_sheet").assertDoesNotExist()
        rule.runOnIdle { assertTrue(fixture.state.value.playbackMuted) }
    }

    @Test fun usersTabShowsSwitchFailureInTheOpenSheetAndAllowsAnotherChoice() {
        pause()
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Users").performClick()
        review.assertIsDisplayed().performClick()
        rule.onNodeWithText("Speaker").performScrollTo().performClick()
        rule.runOnIdle { pause(paused.copy(error = AudioRoutingError(AudioRoutingErrorKind.SWITCH_DENIED))) }
        rule.onNode(
            hasText("The system refused the switch to that audio device") and hasAnyAncestor(hasTestTag("session_sheet")),
        ).assertIsDisplayed()
        confirm.assertDoesNotExist()
        rule.runOnIdle {
            assertTrue(fixture.state.value.playbackMuted)
            pause()
        }
        confirm.assertDoesNotExist()
        rule.onNodeWithText("Earpiece").performScrollTo().performClick()
        confirm.assertIsDisplayed()
    }

    @Test fun reviewingAutomaticOutputReleasesPttAndWarnsAboutSpeakerPlayback() {
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Push to talk").performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.runOnIdle {
            assertTrue(fixture.transmission.last())
            pause(AudioRoutingState.Default.copy(safetyMuted = true))
        }
        review.performClick()
        rule.runOnIdle { assertFalse(fixture.transmission.last()) }
        rule.onNodeWithText("Automatic").performScrollTo().performClick()
        rule.onNodeWithText("Android will choose the output. Sound may play through the phone speaker.").assertIsDisplayed()
        rule.runOnIdle { assertTrue(fixture.state.value.playbackMuted) }
        confirm.performScrollTo().performClick()
        rule.runOnIdle {
            assertFalse(fixture.state.value.playbackMuted)
            assertEquals(1, fixture.transmission.count { it })
        }
    }

    @Test fun reconnectDiscardsThePendingConfirmationAndKeepsTheChatDraft() {
        fixture.chatStore.updateDraft("unfinished")
        fixture.refreshChat()
        pause()
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Chat").performClick()
        review.performClick()
        rule.onNodeWithText("Earpiece").performScrollTo().performClick()
        confirm.assertExists()
        rule.runOnIdle { fixture.state.value = fixture.state.value.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING)) }
        confirm.assertDoesNotExist()
        review.assertDoesNotExist()
        rule.runOnIdle { fixture.state.value = fixture.state.value.copy(status = ConnectionStatus(ConnectionPhase.CONNECTED)) }
        review.assertIsDisplayed().performClick()
        confirm.assertDoesNotExist()
        rule.runOnIdle {
            assertTrue(fixture.state.value.playbackMuted)
            assertEquals("unfinished", fixture.chat.value.draft)
        }
    }

    @Test fun narrowChineseChatOffersRecoveryAndKeepsStopAvailable() {
        fixture.state.value = fixture.state.value.copy(microphoneMode = MicrophoneMode.CONTINUOUS)
        rule.setContent {
            Box(Modifier.width(320.dp)) { fixture.Render(locale = "zh", fontScale = 1.8f) }
        }
        rule.onNodeWithText("聊天").performClick()
        rule.runOnIdle { pause() }
        review.assertIsDisplayed().assertIsEnabled().performClick()
        rule.onNodeWithText("关麦").assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(MicrophoneMode.OFF, fixture.state.value.microphoneMode)
            assertTrue(fixture.state.value.playbackMuted)
        }
        rule.onNodeWithText("听筒").performScrollTo().performClick()
        confirm.performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertFalse(fixture.state.value.playbackMuted)
            assertEquals(MicrophoneMode.OFF, fixture.state.value.microphoneMode)
            assertFalse(true in fixture.transmission)
        }
    }
}
