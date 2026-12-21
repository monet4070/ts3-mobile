package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class CarPttInputTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val connected = UiFixture(true).state.value
    private var state by mutableStateOf(connected)
    private val events = mutableListOf<Boolean>()
    private val pad get() = rule.onNodeWithTag("car_ptt_pad")
    private lateinit var input: InputModeManager
    private var restoreTouchMode = false

    @After
    @Suppress("DEPRECATION")
    fun restoreInputMode() {
        // Requesting keyboard focus changes the display's input mode beyond this Activity.
        if (restoreTouchMode) InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    private fun render() {
        rule.setContent {
            input = LocalInputModeManager.current
            TestVerifiedFileTheme(darkTheme = false) {
                CarModeScreen(
                    state = state,
                    telemetry = rememberSpeakerTelemetryState(state),
                    onBack = {},
                    onPlaybackMutedChange = {},
                    onAudioRouteSelected = {},
                    onMicrophoneModeChanged = {},
                    onPushToTalkChanged = { events += it },
                    onJoinChannel = { _, _ -> },
                )
            }
        }
    }

    @Test fun tapStartedBeforeAChannelChangeCannotOpenTheNewChannel() {
        render()
        pad.performTouchInput { down(center) }
        rule.runOnIdle {
            assertTrue(events.isEmpty())
            val moved = connected.snapshot.participants.map { if (it.id == 1) it.copy(channelId = 2) else it }
            state = connected.copy(snapshot = connected.snapshot.copy(participants = moved), voiceChannelVisit = 1)
        }
        pad.performTouchInput { up() }
        rule.runOnIdle { assertTrue("Old gesture sent $events after the move", events.isEmpty()) }
        pad.performClick()
        rule.runOnIdle { assertEquals(listOf(true), events) }
    }

    @Test fun unfinishedTapCannotSurviveLeavingAndReturningToTheSameChannel() {
        render()
        pad.performTouchInput { down(center) }
        rule.runOnIdle { state = state.copy(voiceChannelVisit = state.voiceChannelVisit + 2) }
        pad.performTouchInput { up() }
        rule.runOnIdle { assertTrue("Old gesture sent $events after a new visit", events.isEmpty()) }
    }

    @Test fun tapOnStopCannotReopenTheMicAfterTransmissionHasAlreadyEnded() {
        render()
        pad.performClick()
        rule.runOnIdle { state = connected.copy(isTransmitting = true) }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_tap_stop_subtitle)).assertIsDisplayed()
        pad.performTouchInput { down(center) }
        rule.runOnIdle { state = connected }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_tap_title)).assertIsDisplayed()
        pad.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun unrelatedSpeakerUpdatesAndSendConfirmationPreserveTheIntendedTap() {
        render()
        pad.performTouchInput { down(center) }
        rule.runOnIdle { state = connected.copy(activeSpeakerIds = setOf(2)) }
        pad.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true), events) }
        pad.performTouchInput { down(center) }
        rule.runOnIdle { state = connected.copy(isTransmitting = true) }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_tap_stop_subtitle)).assertIsDisplayed()
        pad.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun unfinishedTapCannotSurviveAPauseAndResume() {
        render()
        pad.performTouchInput { down(center) }
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        pad.performTouchInput { up() }
        rule.runOnIdle { assertTrue("Old gesture sent $events after resume", events.isEmpty()) }
        pad.performClick()
        rule.runOnIdle { assertEquals(listOf(true), events) }
    }

    @Test fun openingAndDismissingChannelPickerCancelsUnfinishedTap() {
        render()
        pad.performTouchInput { down(center) }
        rule.onNodeWithTag("car_channel_switcher").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("# Lobby").performSemanticsAction(SemanticsActions.OnClick)
        pad.performTouchInput { up() }
        rule.runOnIdle { assertTrue(events.isEmpty()) }
    }

    private fun selectHold() {
        rule.onNodeWithTag("car_trigger").performClick()
        rule.onNodeWithTag("car_mode_hold").performClick()
    }

    @Test fun liftingTheOriginalFingerStopsEvenIfAnotherFingerRemains() {
        render()
        selectHold()
        pad.performTouchInput {
            down(0, center / 2f)
            down(1, center)
        }
        rule.runOnIdle {
            assertEquals(listOf(true), events)
            state = connected.copy(isTransmitting = true)
        }
        pad.performTouchInput { up(0) }
        rule.runOnIdle {
            assertEquals(listOf(true, false), events)
            state = connected
        }
        pad.performTouchInput { up(1) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        pad.performTouchInput {
            down(center)
            up()
        }
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), events) }
    }

    @Test fun liftingOnlyTheOtherFingerKeepsTheOriginalHold() {
        render()
        selectHold()
        pad.performTouchInput {
            down(0, center)
            down(1, center / 2f)
            up(1)
        }
        rule.runOnIdle { assertEquals(listOf(true), events) }
        pad.performTouchInput { up(0) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun twoFingerTapCannotStartTransmission() {
        render()
        for (firstUp in 0..1) {
            pad.performTouchInput {
                down(0, center)
                down(1, center / 2f)
                up(firstUp)
                up(1 - firstUp)
            }
            rule.runOnIdle { assertTrue("Ambiguous tap sent $events", events.isEmpty()) }
        }
        pad.performClick()
        rule.runOnIdle { assertEquals(listOf(true), events) }
    }

    @Test fun movingTheOriginalFingerOutCannotHandOffOrRestart() {
        render()
        selectHold()
        pad.performTouchInput {
            down(0, center)
            down(1, center / 2f)
            moveTo(0, -center)
        }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        pad.performTouchInput {
            moveTo(0, center)
            up(1)
            up(0)
        }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun secondFingerCannotPreventAnIntentionalStop() {
        render()
        pad.performClick()
        rule.runOnIdle { state = connected.copy(isTransmitting = true) }
        pad.performTouchInput {
            down(0, center)
            down(1, center / 2f)
            up(1)
            up(0)
        }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun lateModeApprovalCannotStartAfterTheOwnerLifts() {
        state = connected.copy(microphoneMode = MicrophoneMode.OFF)
        render()
        selectHold()
        pad.performTouchInput {
            down(0, center)
            down(1, center / 2f)
            up(0)
        }
        rule.runOnIdle {
            assertEquals(listOf(false), events)
            state = connected
        }
        pad.performTouchInput { up(1) }
        rule.runOnIdle { assertEquals(listOf(false), events) }
    }

    private fun focusPad() {
        rule.runOnIdle {
            if (input.inputMode == InputMode.Touch) restoreTouchMode = true
            assertTrue(input.requestInputMode(InputMode.Keyboard))
        }
        pad.performSemanticsAction(SemanticsActions.RequestFocus)
    }

    @Test fun keyboardHoldReleasesOnceWhenChannelChangesBeforeKeyUp() {
        render()
        selectHold()
        focusPad()
        pad.assertIsFocused().performKeyInput { keyDown(Key.Spacebar) }
        rule.runOnIdle {
            assertEquals(listOf(true), events)
            state = connected.copy(isTransmitting = true)
        }
        pad.assertIsFocused()
        rule.runOnIdle { state = connected.copy(voiceChannelVisit = 2) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        focusPad()
        pad.performKeyInput { keyUp(Key.Spacebar) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun keyboardCanStopWithoutRefocusingAfterStarting() {
        render()
        focusPad()
        pad.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle {
            assertEquals(listOf(true), events)
            state = connected.copy(isTransmitting = true)
        }
        pad.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }
}
