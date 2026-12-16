package io.github.ts3mobile.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.protocol.ChannelDetails
import io.github.ts3mobile.protocol.ChannelInfoResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChannelDetailsAndTalkPowerTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun moreMenuOffersTalkPowerForModeratedChannelsOrOutstandingRequests() {
        val fixture = UiFixture(connected = true)
        compose.setContent { fixture.Render(onSetTalkPowerRequest = { _, _ -> ControlOutcome(ControlStatus.ACCEPTED) }) }
        compose.onNodeWithContentDescription("More options").performClick()
        val talkPower = compose.onNodeWithText("Talk power")
        talkPower.assertDoesNotExist()

        compose.runOnIdle {
            val state = fixture.state.value
            val snapshot = state.snapshot
            fixture.state.value =
                state.copy(
                    snapshot =
                        snapshot.copy(
                            participants =
                                snapshot.participants.map {
                                    if (it.id == snapshot.ownClientId) it.copy(talkRequest = true) else it
                                },
                        ),
                )
        }
        talkPower.assertIsDisplayed()

        compose.runOnIdle {
            val state = fixture.state.value
            val snapshot = state.snapshot
            fixture.state.value =
                state.copy(
                    snapshot =
                        snapshot.copy(
                            channels =
                                snapshot.channels.map {
                                    if (it.id == snapshot.currentChannelId) it.copy(neededTalkPower = 50) else it
                                },
                            participants = snapshot.participants.map { it.copy(talkRequest = false) },
                        ),
                )
        }
        talkPower.assertIsDisplayed()
    }

    @Test fun channelDetailsDialogRendersMetadataBbcodeAndRetryOnFailure() {
        var attempts = 0
        val channel = Ts3Channel(2, 0, 0, "Command", 1, false, false, neededTalkPower = 50)
        compose.setContent {
            ApplicationTheme {
                ChannelDetailsDialog(
                    channel = channel,
                    loadDetails = {
                        attempts++
                        if (attempts == 1) {
                            ChannelInfoResult(ControlOutcome(ControlStatus.UNKNOWN))
                        } else {
                            ChannelInfoResult(
                                ControlOutcome(ControlStatus.ACCEPTED),
                                ChannelDetails(2, "Command", "Match rules", "[b]Stay muted[/b]", 8, false, neededTalkPower = 50),
                            )
                        }
                    },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.channel_details_failed)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.action_retry_control)).performClick()
        compose.onNodeWithText("Stay muted").assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.channel_details_needed_talk_power, 50)).assertIsDisplayed()
        assertEquals(2, attempts)
    }

    @Test fun moderatedChannelShowsTalkPowerBannerAndParticipantBadges() {
        var submitted: Pair<Boolean, String>? = null
        val channel = Ts3Channel(2, 0, 0, "Command", 2, false, false, neededTalkPower = 50)
        val self = Ts3Participant(1, 2, "Alex", false, false, false, talkPower = 0, isTalker = false, talkRequest = false)
        val peer =
            Ts3Participant(
                2,
                2,
                "Maya",
                false,
                false,
                false,
                talkPower = 0,
                isTalker = false,
                talkRequest = true,
                talkRequestMessage = "Question",
            )
        val state =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                serverLabel = "voice.example.com:9987",
                snapshot = SessionSnapshot(listOf(channel), listOf(self, peer), ownClientId = 1),
            )
        compose.setContent {
            ApplicationTheme {
                ConnectedContent(
                    state = state,
                    onDisconnect = {},
                    onPlaybackMutedChange = {},
                    onParticipantMutedChange = { _, _ -> },
                    onParticipantVolumeChange = { _, _ -> },
                    onAudioRouteSelected = {},
                    onMicrophoneModeChanged = {},
                    onPushToTalkChanged = {},
                    onJoinChannel = { _, _ -> },
                    onOpenTalkPower = { submitted = true to "" },
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.talk_power_banner_required, 50)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.participant_badge_talk_request)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.talk_power_action_request_short)).performClick()
        assertEquals(true to "", submitted)
    }

    @Test fun talkPowerRequestDialogSubmitsRequestAndCancel() {
        var lastSubmission: Pair<Boolean, String>? = null
        compose.setContent {
            ApplicationTheme {
                TalkPowerRequestDialog(
                    channelName = "Command",
                    neededTalkPower = 50,
                    currentlyRequested = true,
                    currentMessage = "Ready",
                    onSubmit = { requested, msg ->
                        lastSubmission = requested to msg
                        ControlOutcome(ControlStatus.ACCEPTED)
                    },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.talk_power_status_requested)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.talk_power_status_reason, "Ready")).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.talk_power_action_cancel_request)).performClick()
        assertEquals(false to "", lastSubmission)
    }

    @Test fun memberDetailsShowsTalkPowerRequestReason() {
        val peer =
            Ts3Participant(
                id = 2,
                channelId = 2,
                nickname = "Maya",
                isTalking = false,
                isInputMuted = false,
                isOutputMuted = false,
                talkRequest = true,
                talkRequestMessage = "May I speak?",
            )
        compose.setContent {
            ApplicationTheme {
                ParticipantTalkRequestNotice(peer)
            }
        }
        compose.onNodeWithText(resources.getString(R.string.member_details_talk_request_with_msg, "May I speak?")).assertIsDisplayed()
    }
}
