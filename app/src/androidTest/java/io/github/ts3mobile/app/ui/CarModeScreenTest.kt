package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.audio.opus.SYSTEM_AUDIO_ROUTE_ID
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CarModeScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun carTabAppearsAfterChatAndDisplaysTelemetryHistory() {
        val fixture = UiFixture(connected = true)
        fixture.state.value =
            fixture.state.value.copy(
                snapshot =
                    fixture.state.value.snapshot.copy(
                        participants = fixture.state.value.snapshot.participants.map { it.copy(isTalking = false) },
                    ),
            )
        rule.setContent { fixture.Render() }

        val chatBounds = rule.onNodeWithText("Chat").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val carBounds = rule.onNodeWithText("Car").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Car tab should appear after Chat", carBounds.left >= chatBounds.right)

        rule.onNodeWithText("Car").performClick()
        rule.onNodeWithTag("car_current_tx_card").assertIsDisplayed()
        rule.onNodeWithText("STANDBY").assertIsDisplayed()
        rule.onNodeWithText("Channel clear").assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(activeSpeakerIds = setOf(2))
        }
        rule.onNodeWithText("TALKING").assertIsDisplayed()
        rule.onNodeWithText("Sam").assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(activeSpeakerIds = emptySet())
        }
        rule.onNodeWithText("Channel clear").assertIsDisplayed()
        rule.onNode(hasText("Sam") and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "car_last_tx_card")))
            .assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(isTransmitting = true)
        }
        rule.onAllNodesWithText("LIVE TX")[0].assertIsDisplayed()
        rule.onNodeWithText("Alex (Me)").assertIsDisplayed()
    }

    @Test fun tapToToggleAndHoldToTalkBothControlPtt() {
        val fixture = UiFixture(connected = true)
        fixture.state.value =
            fixture.state.value.copy(
                microphoneMode = MicrophoneMode.OFF,
                snapshot =
                    fixture.state.value.snapshot.copy(
                        participants = fixture.state.value.snapshot.participants.map { it.copy(isTalking = false) },
                    ),
            )
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Car").performClick()

        rule.onNodeWithText("Tap to talk").assertIsDisplayed()
        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.runOnIdle {
            assertEquals(MicrophoneMode.PUSH_TO_TALK, fixture.state.value.microphoneMode)
            assertEquals(listOf(true), fixture.transmission)
        }
        rule.onNodeWithText("Transmitting").assertIsDisplayed()

        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.runOnIdle { assertEquals(listOf(true, false), fixture.transmission) }
        rule.onNodeWithText("Tap to talk").assertIsDisplayed()

        rule.onNodeWithTag("car_mode_hold").performClick()
        rule.onNodeWithText("Hold to talk").assertIsDisplayed()
        rule.onNodeWithTag("car_ptt_pad").performTouchInput {
            down(center)
        }
        rule.runOnIdle { assertEquals(listOf(true, false, true), fixture.transmission) }
        rule.onNodeWithTag("car_ptt_pad").performTouchInput {
            up()
        }
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), fixture.transmission) }
    }

    @Test fun channelOptionsSwitchOpenAndProtectedChannels() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Car").performClick()

        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.onNodeWithText("Switch Channel").assertIsDisplayed()
        rule.onNodeWithText("# Design studio").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(2 to ""), fixture.joins) }

        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.onNodeWithText("# Private room").performClick()
        rule.onNodeWithText("Channel password").performTextInput("car-secret")
        rule.onNode(hasText("Join") and hasAnyAncestor(isDialog())).performClick()
        rule.runOnIdle { assertEquals(listOf(2 to "", 3 to "car-secret"), fixture.joins) }
    }

    @Test fun bluetoothToggleSwitchesBetweenBluetoothAndSpeakerRoute() {
        val routes =
            listOf(
                AudioRouteOption(SYSTEM_AUDIO_ROUTE_ID, AudioRouteKind.SYSTEM),
                AudioRouteOption(10, AudioRouteKind.SPEAKER),
                AudioRouteOption(20, AudioRouteKind.BLUETOOTH, deviceName = "Car Audio"),
            )
        var serviceState by mutableStateOf(
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                serverLabel = "Squad Server",
                audioRouting = AudioRoutingState(routes = routes, selectedRouteId = 10),
                snapshot =
                    SessionSnapshot(
                        channels = listOf(Ts3Channel(1, 0, 0, "Squad Alpha", 1, false, true)),
                        participants = listOf(Ts3Participant(1, 1, "Alex", false, false, false, uniqueIdentifier = "u-1")),
                        ownClientId = 1,
                    ),
            ),
        )
        rule.setContent {
            TestVerifiedFileTheme(darkTheme = false) {
                ConnectedContent(
                    state = serviceState,
                    onDisconnect = {},
                    onPlaybackMutedChange = {},
                    onParticipantMutedChange = { _, _ -> },
                    onParticipantVolumeChange = { _, _ -> },
                    onAudioRouteSelected = { routeId ->
                        serviceState = serviceState.copy(audioRouting = serviceState.audioRouting.copy(selectedRouteId = routeId))
                    },
                    onMicrophoneModeChanged = {},
                    onPushToTalkChanged = {},
                    onJoinChannel = { _, _ -> },
                )
            }
        }

        rule.onNodeWithText("Car").performClick()
        rule.onNodeWithTag("car_bluetooth_toggle").assert(hasText("Speaker")).performClick()
        rule.runOnIdle { assertEquals(20, serviceState.audioRouting.selectedRouteId) }
        rule.onNodeWithTag("car_bluetooth_toggle").assert(hasText("Bluetooth")).performClick()
        rule.runOnIdle { assertEquals(10, serviceState.audioRouting.selectedRouteId) }
    }
}
