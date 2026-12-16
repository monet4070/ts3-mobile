package io.github.ts3mobile.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.settings.ModerationPreferences
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.protocol.ClientDetails
import io.github.ts3mobile.protocol.ClientInfoResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.GroupIconRef
import io.github.ts3mobile.protocol.KickScope
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.TalkerGrantRequest
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3GroupInfo
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

class MemberDetailsAndModerationUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun saveScreenshot(name: String) {
        rule.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val dir = rule.activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: rule.activity.cacheDir
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun sampleSnapshot(): SessionSnapshot {
        val serverAdminIcon = requireNotNull(GroupIconRef.parse("300"))
        val channelAdminIcon = requireNotNull(GroupIconRef.parse("100"))
        val operatorIcon = requireNotNull(GroupIconRef.parse("200"))
        return SessionSnapshot(
            channels =
                listOf(
                    Ts3Channel(1, 0, 0, "Lobby", 1, false, true),
                    Ts3Channel(2, 0, 1, "Squad Alpha", 2, false, false),
                    Ts3Channel(3, 0, 2, "AFK Room", 0, true, false),
                ),
            participants =
                listOf(
                    Ts3Participant(
                        id = 1,
                        channelId = 2,
                        nickname = "Alex",
                        isTalking = false,
                        isInputMuted = false,
                        isOutputMuted = false,
                        uniqueIdentifier = "uid-alex",
                        serverGroupIds = listOf(6),
                        channelGroupId = 5,
                    ),
                    Ts3Participant(
                        id = 2,
                        channelId = 2,
                        nickname = "monet",
                        isTalking = true,
                        isInputMuted = false,
                        isOutputMuted = false,
                        uniqueIdentifier = "uid-monet",
                        serverGroupIds = listOf(6, 7),
                        channelGroupId = 5,
                    ),
                ),
            ownClientId = 1,
            serverGroupIcons = mapOf(6 to serverAdminIcon, 7 to operatorIcon),
            channelGroupIcons = mapOf(5 to channelAdminIcon),
            serverGroups =
                mapOf(
                    6 to Ts3GroupInfo(6, "Server Admin", serverAdminIcon),
                    7 to Ts3GroupInfo(7, "Moderator", operatorIcon),
                ),
            channelGroups =
                mapOf(
                    5 to Ts3GroupInfo(5, "Channel Admin", channelAdminIcon),
                ),
        )
    }

    @Test
    fun memberDetailsDialogShowsBadgesVolumeAndAdminActions() {
        val context: Context = rule.activity.applicationContext
        ModerationPreferences.setEnabled(context, true)
        val snapshot = sampleSnapshot()
        val monetKey = snapshot.participants.first { it.id == 2 }.audioControlKey()
        var grantedTalker: TalkerGrantRequest? = null
        var mutedFlag = false
        val snackbar = SnackbarHostState()

        try {
            rule.setContent {
                var audioSettings by remember {
                    mutableStateOf(mapOf(monetKey to ParticipantAudioSettings(muted = false, volumePercent = 120)))
                }
                val state =
                    TeamSpeakServiceState(
                        status = ConnectionStatus(ConnectionPhase.CONNECTED),
                        snapshot = snapshot,
                        participantAudioSettings = audioSettings,
                    )
                val callbacks =
                    remember {
                        ModerationCallbacks(
                            moveClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                            setClientTalker = { req ->
                                grantedTalker = req
                                ControlOutcome(ControlStatus.ACCEPTED)
                            },
                            kickClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                            createTemporaryChannel = { ControlOutcome(ControlStatus.ACCEPTED) },
                        )
                    }
                Ts3MobileTheme(darkTheme = false) {
                    val host = rememberSessionModerationHost(state, callbacks, snackbar, refreshKey = true, onBeforeAction = {})
                    ConnectedContent(
                        state = state,
                        onDisconnect = {},
                        onPlaybackMutedChange = {},
                        onParticipantMutedChange = { key, muted ->
                            mutedFlag = muted
                            audioSettings =
                                audioSettings + (key to (audioSettings[key] ?: ParticipantAudioSettings()).copy(muted = muted))
                        },
                        onParticipantVolumeChange = { key, volume ->
                            audioSettings =
                                audioSettings + (key to (audioSettings[key] ?: ParticipantAudioSettings()).copy(volumePercent = volume))
                        },
                        onAudioRouteSelected = {},
                        onMicrophoneModeChanged = {},
                        onPushToTalkChanged = {},
                        onJoinChannel = { _, _ -> },
                        onLoadClientDetails = { id ->
                            ClientInfoResult(
                                ControlOutcome(ControlStatus.ACCEPTED),
                                ClientDetails(
                                    clientId = id,
                                    nickname = "monet",
                                    version = "3.6.2 [Stable]",
                                    platform = "Windows",
                                    country = "CN",
                                    connectedTimeMs = 4_925_000L,
                                    serverGroupIds = listOf(6, 7),
                                    channelGroupId = 5,
                                ),
                            )
                        },
                        moderationActionsFor = host.participantActions,
                        onMoveParticipantToChannel = host.moveParticipantToChannel,
                        onOpenMoveChannelPicker = host.openMoveChannelPicker,
                        onToggleParticipantTalker = host.toggleParticipantTalker,
                    )
                }
            }
            rule.waitForIdle()

            // Keep the roster destination composed for the later roster + picker assertion.
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("AFK Room"))
            // Even with admin drag-to-move enabled, long-press and release in place opens Member Info.
            rule.onNodeWithText("monet").performTouchInput { longClick() }
            rule.waitForIdle()
            rule.onNodeWithText("Server Admin").assertExists()
            rule.onNodeWithText("Channel Admin").assertExists()
            rule.onNodeWithText("3.6.2 [Stable] · Windows").assertExists()
            rule.onNodeWithText(rule.activity.getString(R.string.member_details_volume_title)).assertExists()
            rule.onAllNodesWithText("120%").assertCountEquals(2)
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_grant_talk_power)).assertExists()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_move_to_channel)).assertExists()
            saveScreenshot("v5_04_polished_icons_details")

            // Mute toggle inside Member Info works live.
            val muteDesc = rule.activity.getString(R.string.action_mute_participant, "monet")
            rule.onNodeWithContentDescription(muteDesc).performClick()
            rule.waitForIdle()
            assertTrue(mutedFlag)

            // Grant Talk Power button inside Member Info fires moderation callback.
            val grantButton = rule.onNodeWithText(rule.activity.getString(R.string.moderation_grant_talk_power))
            grantButton.performScrollTo().performClick()
            val grantedMessage = rule.activity.getString(R.string.moderation_talker_granted)
            rule.onNodeWithText(grantedMessage).assertExists()
            grantButton.assertIsEnabled()
            assertEquals(TalkerGrantRequest(clientId = 2, grant = true), grantedTalker)

            // Move to channel button opens the channel picker dialog.
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_move_to_channel)).performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_move_channel_title, "monet")).assertExists()
            rule.runOnIdle { assertEquals(grantedMessage, snackbar.currentSnackbarData?.visuals?.message) }
            rule.onAllNodesWithText("AFK Room").assertCountEquals(2)
            saveScreenshot("v3_02_move_channel_dialog")
        } finally {
            ModerationPreferences.setEnabled(context, false)
        }
    }

    @Test
    fun adminLongPressDragMovesMemberToTargetChannel() {
        val context: Context = rule.activity.applicationContext
        ModerationPreferences.setEnabled(context, true)
        val snapshot = sampleSnapshot()
        val state = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED), snapshot = snapshot)
        var movedRequest: MoveClientRequest? = null

        try {
            rule.setContent {
                val callbacks =
                    remember {
                        ModerationCallbacks(
                            moveClient = { req ->
                                movedRequest = req
                                ControlOutcome(ControlStatus.ACCEPTED)
                            },
                            setClientTalker = { ControlOutcome(ControlStatus.ACCEPTED) },
                            kickClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                            createTemporaryChannel = { ControlOutcome(ControlStatus.ACCEPTED) },
                        )
                    }
                Ts3MobileTheme(darkTheme = false) {
                    val snackbar = remember { SnackbarHostState() }
                    val host = rememberSessionModerationHost(state, callbacks, snackbar, refreshKey = true, onBeforeAction = {})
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
                        moderationActionsFor = host.participantActions,
                        onMoveParticipantToChannel = host.moveParticipantToChannel,
                        onOpenMoveChannelPicker = host.openMoveChannelPicker,
                        onToggleParticipantTalker = host.toggleParticipantTalker,
                    )
                }
            }
            rule.waitForIdle()

            val monetNode = rule.onAllNodesWithText("monet")[0]
            val lobbyBounds = rule.onNodeWithText("Lobby").fetchSemanticsNode().boundsInRoot
            val monetBounds = monetNode.fetchSemanticsNode().boundsInRoot
            val deltaY = lobbyBounds.center.y - monetBounds.center.y

            monetNode.performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 120L)
                moveBy(Offset.Zero)
            }
            rule.waitForIdle()
            rule.onNodeWithText(rule.activity.getString(R.string.member_peek_hint_admin)).assertExists()
            saveScreenshot("v5_01_member_peek_card")

            monetNode.performTouchInput {
                moveBy(Offset(0f, deltaY / 2f), delayMillis = 40L)
                moveBy(Offset(0f, deltaY / 2f), delayMillis = 40L)
            }
            rule.waitForIdle()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_drag_drop_badge)).assertExists()
            saveScreenshot("v5_02_admin_drag_move")

            monetNode.performTouchInput { up() }
            rule.waitForIdle()
            assertEquals(MoveClientRequest(clientId = 2, targetChannelId = 1), movedRequest)
        } finally {
            ModerationPreferences.setEnabled(context, false)
        }
    }

    @Test
    fun moderationMemberMenuRendersAdminActions() {
        val context: Context = rule.activity.applicationContext
        ModerationPreferences.setEnabled(context, true)
        val participant =
            Ts3Participant(
                id = 2,
                channelId = 1,
                nickname = "Liam",
                isTalking = false,
                isInputMuted = false,
                isOutputMuted = false,
                uniqueIdentifier = "uid-liam",
            )
        val snapshot =
            SessionSnapshot(
                channels =
                    listOf(
                        Ts3Channel(1, 0, 0, "Lobby", 1, false, true),
                        Ts3Channel(2, 0, 1, "Squad Alpha", 1, false, false),
                    ),
                participants =
                    listOf(
                        Ts3Participant(1, 2, "Alex", false, false, false, "uid-alex"),
                        participant,
                    ),
                ownClientId = 1,
            )
        val state = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED), snapshot = snapshot)
        val callbacks =
            ModerationCallbacks(
                moveClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                setClientTalker = { ControlOutcome(ControlStatus.ACCEPTED) },
                kickClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                createTemporaryChannel = { ControlOutcome(ControlStatus.ACCEPTED) },
            )

        try {
            rule.setContent {
                Ts3MobileTheme(darkTheme = false) {
                    val snackbar = remember { SnackbarHostState() }
                    val host = rememberSessionModerationHost(state, callbacks, snackbar, refreshKey = true, onBeforeAction = {})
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
                        moderationActionsFor = host.participantActions,
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText(rule.activity.getString(R.string.tab_participants)).performClick()
            rule.waitForIdle()
            val menuDesc = rule.activity.getString(R.string.chat_user_actions, "Liam")
            rule.onNodeWithContentDescription(menuDesc).performClick()
            rule.waitForIdle()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_move_to_channel)).assertDoesNotExist()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_grant_talk_power)).assertDoesNotExist()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_kick_channel)).assertExists()
            rule.onNodeWithText(rule.activity.getString(R.string.moderation_kick_server)).assertExists()
            Thread.sleep(300)
            saveScreenshot("v5_03_red_kick_menu")
        } finally {
            ModerationPreferences.setEnabled(context, false)
        }
    }

    @Test
    fun welcomeBannerStaysDismissedAcrossTabSwitches() {
        val snapshot = sampleSnapshot().copy(welcomeMessage = "[b]Welcome to Squad Server![/b]\nRead the channel rules.")
        val state = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED), snapshot = snapshot)
        rule.setContent {
            Ts3MobileTheme(darkTheme = false) {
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
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Welcome to Squad Server!", substring = true).assertExists()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_close)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Welcome to Squad Server!", substring = true).assertDoesNotExist()

        rule.onNodeWithText(rule.activity.getString(R.string.tab_participants)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(rule.activity.getString(R.string.tab_channels)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Welcome to Squad Server!", substring = true).assertDoesNotExist()
    }

    @Test
    fun moderationCreateChannelDialogRendersCleanly() {
        rule.setContent {
            Ts3MobileTheme(darkTheme = false) {
                CreateTemporaryChannelDialog(
                    currentChannelId = 2,
                    currentChannelName = "Squad Alpha",
                    onSubmit = { ControlOutcome(ControlStatus.ACCEPTED) },
                    onResult = {},
                    onDismiss = {},
                )
            }
        }
        rule.waitForIdle()
        saveScreenshot("04_create_temp_channel_dialog")
    }

    @Test
    fun moderationKickDialogRendersCleanly() {
        val participant = Ts3Participant(2, 1, "Liam", false, false, false, "uid-liam")
        rule.setContent {
            Ts3MobileTheme(darkTheme = false) {
                KickClientDialog(
                    participant = participant,
                    scope = KickScope.CHANNEL,
                    onSubmit = { ControlOutcome(ControlStatus.ACCEPTED) },
                    onResult = {},
                    onDismiss = {},
                )
            }
        }
        rule.waitForIdle()
        saveScreenshot("05_kick_client_dialog")
    }
}
