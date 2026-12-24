package io.github.ts3mobile.app.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.NetworkCheck
import io.github.ts3mobile.app.service.UserMessage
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

class CarModeSafetyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val restoration by lazy { StateRestorationTester(rule) }
    private val connected = UiFixture(true).state.value
    private var state by mutableStateOf(connected)
    private var visible by mutableStateOf(true)
    private lateinit var host: View
    private val events = mutableListOf<Boolean>()
    private val playback = mutableListOf<Boolean>()
    private val choices = mutableListOf<Int>()
    private val modes = mutableListOf<MicrophoneMode>()
    private var requests = 0
    private val pad get() = rule.onNodeWithTag("car_ptt_pad")

    private fun render() {
        restoration.setContent {
            host = LocalView.current
            TestVerifiedFileTheme(darkTheme = false) {
                if (visible) {
                    CarModeScreen(
                        state = state,
                        telemetry = rememberSpeakerTelemetryState(state),
                        onBack = { visible = false },
                        onPlaybackMutedChange = { playback += it },
                        onAudioRouteSelected = { choices += it },
                        onMicrophoneModeChanged = { modes += it },
                        onPushToTalkChanged = { events += it },
                        onJoinChannel = { _, _ -> },
                        onOpenTalkPower = { requests++ },
                    )
                }
            }
        }
    }

    @Test fun screenAwakeAndPressAreScopedToTheResumedPage() {
        render()
        pad.performClick()
        rule.runOnIdle {
            assertTrue(host.keepScreenOn)
            assertEquals(listOf(true), events)
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.runOnUiThread {
            assertFalse(host.keepScreenOn)
            assertEquals(listOf(true, false), events)
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.runOnIdle {
            assertTrue(host.keepScreenOn)
            assertEquals(listOf(true, false), events)
        }
        pad.performClick()
        rule.onNodeWithTag("car_mode_back").performClick()
        rule.runOnIdle {
            assertFalse(host.keepScreenOn)
            assertEquals(listOf(true, false, true, false), events)
        }
    }

    @Test fun existingKeepAwakeOwnerIsPreservedOnDisposal() {
        visible = false
        render()
        rule.runOnIdle {
            host.keepScreenOn = true
            visible = true
        }
        pad.performClick()
        rule.runOnIdle { visible = false }
        rule.runOnIdle {
            assertTrue(host.keepScreenOn)
            assertEquals(listOf(true, false), events)
        }
    }

    @Test fun cancelledHoldCannotStartOnLateModeAcknowledgement() {
        state = state.copy(microphoneMode = MicrophoneMode.OFF)
        render()
        rule.onNodeWithTag("car_trigger").performClick()
        rule.onNodeWithTag("car_mode_hold").performClick()
        pad.performTouchInput {
            down(center)
            cancel()
        }
        rule.runOnIdle {
            assertEquals(listOf(MicrophoneMode.PUSH_TO_TALK), modes)
            state = connected
        }
        rule.runOnIdle { assertEquals(listOf(false), events) }
        pad.performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(true, events.last()) }
        pad.performTouchInput { cancel() }
        rule.runOnIdle { assertEquals(listOf(false, true, false), events) }
    }

    @Test fun channelSheetAndNewVisitsCancelBothPendingAndConfirmedTalk() {
        render()
        pad.performClick()
        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        rule.onNodeWithText("# Lobby").performClick()
        pad.performClick()
        rule.runOnIdle { state = state.copy(isTransmitting = true) }
        rule.runOnIdle { state = connected.copy(voiceChannelVisit = 2) }
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), events) }
        pad.performClick()
        rule.runOnIdle { state = state.copy(switchingChannelId = 2) }
        pad.assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(false, events.last())
            state = state.copy(switchingChannelId = null, status = ConnectionStatus(ConnectionPhase.RECONNECTING))
        }
        rule.onNodeWithTag("car_channel_switcher").assertIsNotEnabled()
        pad.assertIsNotEnabled()
        rule.runOnIdle { state = connected }
        rule.runOnIdle { assertEquals(listOf(true, false, true, false, true, false), events) }
    }

    @Test fun revokedTalkPowerShowsRequestWithoutMovingThePadAndNeverResumesOnGrant() {
        render()
        val before = pad.fetchSemanticsNode().boundsInRoot
        pad.performClick()
        rule.runOnIdle {
            state = state.copy(snapshot = state.snapshot.copy(channels = state.snapshot.channels.map { it.copy(neededTalkPower = 50) }))
        }
        pad.assertIsNotEnabled()
        rule.onNodeWithTag("car_request_power").assertIsDisplayed().performClick()
        assertEquals(before, pad.fetchSemanticsNode().boundsInRoot)
        rule.runOnIdle {
            assertEquals(1, requests)
            state = connected
        }
        rule.onNodeWithTag("car_request_power").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun outputChangeDuringSafetyConfirmationRequiresASecondExplicitChoice() {
        val speaker = AudioRouteOption(10, AudioRouteKind.SPEAKER)
        val bluetooth = AudioRouteOption(20, AudioRouteKind.BLUETOOTH)
        val routing = AudioRoutingState(listOf(speaker, bluetooth), 20, safetyMuted = true)
        state =
            state.copy(
                playbackMuted = true,
                audioRouting = routing.copy(error = AudioRoutingError(AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST)),
            )
        render()
        rule.onNodeWithTag("car_restore").performClick()
        rule.onNodeWithTag("car_route_10").performClick()
        rule.runOnIdle {
            assertEquals(listOf(10), choices)
            state = state.copy(audioRouting = routing.copy(selectedRouteId = 10, switching = true))
        }
        rule.onNodeWithTag("car_confirm_resume").assertDoesNotExist()
        rule.runOnIdle { state = state.copy(audioRouting = routing.copy(selectedRouteId = 10)) }
        rule.onNodeWithTag("car_confirm_resume").assertIsDisplayed()
        rule.runOnIdle { state = state.copy(audioRouting = routing) }
        rule.onNodeWithTag("car_confirm_resume").assertDoesNotExist()
        rule.runOnIdle { assertTrue(playback.isEmpty()) }
        rule.onNodeWithTag("car_route_20").performClick()
        rule.onNodeWithTag("car_confirm_resume").performClick()
        rule.runOnIdle { assertEquals(listOf(false), playback) }
    }

    @Test fun recreationNeverRestoresAnActivePressOrRestartsOnGrant() {
        render()
        pad.performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_tap_title)).assertIsDisplayed()
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        rule.onNodeWithTag("car_trigger").performClick()
        rule.onNodeWithTag("car_mode_hold").performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_hold_title)).assertIsDisplayed()
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun aNetworkCheckDoesNotDisableTalkOrReportAnOfflineWait() {
        state = connected.copy(networkCheck = NetworkCheck.CHECKING)
        render()
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_talking)).assertIsDisplayed()
        rule.runOnIdle {
            val quiet = connected.snapshot.participants.map { it.copy(isTalking = false) }
            state = state.copy(snapshot = state.snapshot.copy(participants = quiet))
        }
        rule.onNodeWithText(rule.activity.getString(R.string.recovery_checking)).assertIsDisplayed()
        pad.assertIsEnabled()
        rule.runOnIdle { state = connected.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING)) }
        pad.assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_waiting)).assertDoesNotExist()
        rule.runOnIdle { state = state.copy(statusMessage = UserMessage.WaitingForNetwork) }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_waiting)).assertIsDisplayed()
    }

    @Test fun reconnectDuringTransmissionAndServerMoveClearPressAndHistory() {
        render()
        pad.performClick()
        rule.runOnIdle { state = state.copy(isTransmitting = true) }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_tap_stop_subtitle)).assertIsDisplayed()
        rule.runOnIdle { state = connected.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING)) }
        pad.assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(listOf(true, false), events)
            state = connected
        }
        pad.performClick()
        rule.runOnIdle {
            val moved = connected.snapshot.participants.map { if (it.id == 1) it.copy(channelId = 2) else it }
            state = connected.copy(snapshot = connected.snapshot.copy(participants = moved), voiceChannelVisit = 1)
        }
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_channel_clear)).assertIsDisplayed()
        rule.onNodeWithTag("car_last_tx_card").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), events) }
    }
}
