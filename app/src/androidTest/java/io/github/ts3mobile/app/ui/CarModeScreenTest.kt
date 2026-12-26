package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.NetworkCheck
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

    private fun openCarModeFromMoreMenu() {
        rule.onNodeWithContentDescription("More options").assertIsDisplayed().performClick()
        rule.onNodeWithText("Car mode").performScrollTo().assertIsDisplayed().performClick()
    }

    @Test fun carModeOpensFromMoreMenuTracksTelemetryAndExitsBackToSession() {
        val fixture = UiFixture(connected = true)
        fixture.state.value =
            fixture.state.value.copy(
                snapshot =
                    fixture.state.value.snapshot.copy(
                        participants = fixture.state.value.snapshot.participants.map { it.copy(isTalking = false) },
                    ),
            )
        rule.setContent { fixture.Render() }

        // Car mode is in More options rather than adding a 4th bottom tab.
        rule.onNodeWithText("Car").assertDoesNotExist()
        openCarModeFromMoreMenu()

        rule.onNodeWithTag("car_current_tx_card").assertIsDisplayed()
        rule.onNodeWithText("Standby").assertIsDisplayed()
        rule.onNodeWithText("Channel clear").assertIsDisplayed()
        rule.onNodeWithText("LIVE RX").assertDoesNotExist()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(activeSpeakerIds = setOf(2))
        }
        rule.onNodeWithText("Speaking").assertIsDisplayed()
        rule.onNodeWithText("LIVE RX").assertDoesNotExist()
        rule.onNodeWithText("Sam").assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(activeSpeakerIds = emptySet())
        }
        rule.onNodeWithText("Channel clear").assertIsDisplayed()
        rule.onNodeWithText("LIVE RX").assertDoesNotExist()
        rule.onNode(hasText("Sam") and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "car_last_tx_card")))
            .assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(isTransmitting = true)
        }
        rule.onNodeWithText("Transmitting").assertIsDisplayed()
        rule.onNodeWithText("Alex (Me)").assertIsDisplayed()

        rule.onNodeWithTag("car_mode_back").performClick()
        rule.onNodeWithTag("car_current_tx_card").assertDoesNotExist()
        rule.onNodeWithText("Channels").assertIsDisplayed()
    }

    @Test fun recoveryWarningStaysVisibleWithTheCurrentChannelAcrossVoiceStates() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        openCarModeFromMoreMenu()
        val initial = fixture.state.value
        val channel = initial.snapshot.channels.first { it.id == initial.snapshot.currentChannelId }.name
        val changed = rule.activity.getString(R.string.recovery_different, channel)
        val unverified = rule.activity.getString(R.string.car_recovery_unverified, channel)
        for (warning in listOf(changed, unverified)) {
            val state =
                initial.copy(
                    channelBeforeReconnect = if (warning == changed) 999 else null,
                    networkCheck = if (warning == unverified) NetworkCheck.NOT_SUBMITTED else null,
                )
            val variants =
                listOf(
                    state.copy(activeSpeakerIds = setOf(2)) to R.string.car_mode_talking,
                    state.copy(playbackMuted = true) to R.string.car_mode_muted,
                    state.copy(isTransmitting = true) to R.string.car_mode_live_tx,
                )
            for ((variant, label) in variants) {
                rule.runOnIdle { fixture.state.value = variant }
                rule.onNodeWithText(warning).assertIsDisplayed()
                rule.onNodeWithText(rule.activity.getString(label)).assertIsDisplayed()
                rule.onNodeWithTag("car_ptt_pad").assertIsDisplayed()
            }
        }
        rule.runOnIdle { fixture.state.value = initial }
        rule.onNodeWithTag("car_recovery").assertDoesNotExist()
    }

    @Test fun tapToToggleAndHoldToTalkShowPreparingUntilConfirmedTransmitting() {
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
        openCarModeFromMoreMenu()
        rule.runOnIdle { fixture.transmission.clear() }

        rule.onNodeWithTag("car_ptt_pad").assertIsDisplayed()
        rule.onNodeWithText("Tap to talk").assertIsDisplayed()
        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.runOnIdle {
            assertEquals(MicrophoneMode.PUSH_TO_TALK, fixture.state.value.microphoneMode)
            assertEquals(listOf(true), fixture.transmission)
        }
        rule.onNodeWithText("Transmitting").assertDoesNotExist()
        rule.onNodeWithText("Opening microphone…").assertIsDisplayed()

        rule.runOnIdle { fixture.state.value = fixture.state.value.copy(isTransmitting = true) }
        rule.onNodeWithText("Transmitting").assertIsDisplayed()
        rule.onNodeWithText("Tap to stop").assertIsDisplayed()

        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.runOnIdle {
            assertEquals(listOf(true, false), fixture.transmission)
            fixture.state.value = fixture.state.value.copy(isTransmitting = false)
        }
        rule.onNodeWithText("Tap to talk").assertIsDisplayed()

        rule.onNodeWithTag("car_trigger").performClick()
        rule.onNodeWithTag("car_mode_hold").performClick()
        rule.onNodeWithText("Hold to talk").assertIsDisplayed()
        rule.onNodeWithTag("car_ptt_pad").performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(listOf(true, false, true), fixture.transmission) }
        rule.onNodeWithText("Transmitting").assertDoesNotExist()
        rule.runOnIdle { fixture.state.value = fixture.state.value.copy(isTransmitting = true) }
        rule.onNodeWithText("Transmitting").assertIsDisplayed()
        rule.onNodeWithText("Release to stop").assertIsDisplayed()
        rule.onNodeWithTag("car_ptt_pad").performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), fixture.transmission) }
    }

    @Test fun largeChannelListUsesLazyRowsAndScrollsToTheLastChannel() {
        val fixture = UiFixture(connected = true)
        val channels = (1..300).map { id -> Ts3Channel(id, 0, id - 1, "Channel $id", 0, false, id == 1) }
        fixture.state.value =
            fixture.state.value.copy(
                snapshot = fixture.state.value.snapshot.copy(channels = channels),
            )
        rule.setContent { fixture.Render() }
        openCarModeFromMoreMenu()
        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.onNodeWithText("Switch Channel").assertIsDisplayed()
        rule.onNodeWithTag("car_channel_picker_list").performScrollToNode(hasText("# Channel 300"))
        rule.onNodeWithText("# Channel 300").assertIsDisplayed()
    }

    @Test fun channelOptionsSwitchOpenAndProtectedChannels() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        openCarModeFromMoreMenu()

        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.onNodeWithText("Switch Channel").assertIsDisplayed()
        rule.onNodeWithText("# Design studio").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(2 to ""), fixture.joins) }

        rule.onNodeWithTag("car_channel_switcher").performClick()
        rule.onNodeWithText("# Private room").performScrollTo().performClick()
        rule.onNodeWithText("Channel password").performClick().performTextInput("car-secret")
        rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).assertHeightIsAtLeast(48.dp)
        rule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.onNode(hasText("Join") and hasAnyAncestor(isDialog())).performClick()
        rule.runOnIdle { assertEquals(listOf(2 to "", 3 to "car-secret"), fixture.joins) }
    }

    @Test fun bluetoothAndPlaybackMuteControlsWorkAndTalkPowerBlocksPtt() {
        val routes =
            listOf(
                AudioRouteOption(SYSTEM_AUDIO_ROUTE_ID, AudioRouteKind.SYSTEM),
                AudioRouteOption(10, AudioRouteKind.SPEAKER),
                AudioRouteOption(20, AudioRouteKind.BLUETOOTH, deviceName = "Car Audio"),
            )
        val pttEvents = mutableListOf<Boolean>()
        var serviceState by mutableStateOf(
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                serverLabel = "Squad Server",
                audioRouting = AudioRoutingState(routes = routes, selectedRouteId = 10),
                snapshot =
                    SessionSnapshot(
                        channels = listOf(Ts3Channel(1, 0, 0, "Squad Alpha", 1, false, true, neededTalkPower = 50)),
                        participants =
                            listOf(
                                Ts3Participant(1, 1, "Alex", false, false, false, talkPower = 0, uniqueIdentifier = "u-1"),
                            ),
                        ownClientId = 1,
                    ),
            ),
        )
        rule.setContent {
            TestVerifiedFileTheme(darkTheme = true) {
                Box(Modifier.width(320.dp).height(640.dp)) {
                    CarModeScreen(
                        state = serviceState,
                        telemetry = SpeakerTelemetryState(),
                        onBack = {},
                        onPlaybackMutedChange = { muted -> serviceState = serviceState.copy(playbackMuted = muted) },
                        onAudioRouteSelected = { routeId ->
                            serviceState = serviceState.copy(audioRouting = serviceState.audioRouting.copy(selectedRouteId = routeId))
                        },
                        onMicrophoneModeChanged = {},
                        onPushToTalkChanged = { pttEvents += it },
                        onJoinChannel = { _, _ -> },
                    )
                }
            }
        }

        rule.onNodeWithTag("car_bluetooth_toggle").performClick()
        rule.onNodeWithTag("car_route_20").performClick()
        rule.runOnIdle { assertEquals(20, serviceState.audioRouting.selectedRouteId) }
        rule.onNodeWithTag("car_bluetooth_toggle").performClick()
        rule.onNodeWithTag("car_route_10").performClick()
        rule.runOnIdle { assertEquals(10, serviceState.audioRouting.selectedRouteId) }

        rule.onNodeWithTag("car_playback_mute").performClick()
        rule.runOnIdle { assertTrue(serviceState.playbackMuted) }

        rule.onNodeWithTag("car_ptt_pad").assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.microphone_talk_power_required)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.car_mode_ptt_blocked_subtitle)).assertIsDisplayed()
        rule.runOnIdle { assertTrue(pttEvents.isEmpty()) }
    }
}
