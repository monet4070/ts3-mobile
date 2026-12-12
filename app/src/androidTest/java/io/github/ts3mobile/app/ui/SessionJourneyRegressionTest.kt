package io.github.ts3mobile.app.ui

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainViewModel
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.ConnectionSettingsVault
import io.github.ts3mobile.app.settings.ModerationPreferences
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.protocol.AttachmentDownload
import io.github.ts3mobile.protocol.ChannelAttachment
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.KickClientRequest
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SessionJourneyRegressionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun restoredHomeFormSubmitsTheRememberedExtraIdentity() =
        runBlocking {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val vault = ConnectionSettingsVault(app)
            val original = vault.read()
            val bookmark =
                ServerBookmark("fixture", name = "Fixture", host = "profile.example.invalid", identityProfileId = "fixture-profile")
            try {
                withContext(Dispatchers.Main.immediate) {
                    val first = MainViewModel(app)
                    try {
                        first.applyBookmark(bookmark)
                        first.submitAndRemember()
                        withTimeout(5_000) { while (first.pendingConnection == null) delay(20) }
                        assertEquals("fixture-profile", first.pendingConnection!!.identityProfileId)
                    } finally {
                        first.viewModelScope.cancel()
                    }
                    val relaunched = MainViewModel(app)
                    try {
                        withTimeout(5_000) { relaunched.form.first { it.host == bookmark.host } }
                        relaunched.submitAndRemember()
                        withTimeout(5_000) { while (relaunched.pendingConnection == null) delay(20) }
                        assertEquals(bookmark.host, relaunched.pendingConnection!!.config.host)
                        assertEquals(bookmark.identityProfileId, relaunched.pendingConnection!!.identityProfileId)
                    } finally {
                        relaunched.viewModelScope.cancel()
                    }
                }
            } finally {
                if (original == null) vault.clear() else vault.write(original)
            }
        }

    @Test fun readyPhotoResultFromAnOldVisitDoesNotBlockTheNextPicker() {
        val picker = UploadPickerState(SavedStateHandle())
        var originalChannelCurrent = true
        val old = UploadPickerTarget.ChatImage("fixture-connection", 1, 10)
        assertTrue(picker.launch(old, { originalChannelCurrent }) {})
        picker.accept(UploadPickerKind.CHAT_IMAGE, Uri.parse("content://example.invalid/test.jpg"))
        assertTrue(picker.pending?.ready == true)
        originalChannelCurrent = false
        val new = UploadPickerTarget.ChatImage("fixture-connection", 1, 11)
        assertFalse(picker.isCurrent(old))
        assertTrue(picker.launch(new, { true }) {})
        assertEquals(new, picker.pending?.target)
    }

    @Test fun memberDetailsCloseWhenTheNumericClientIdIsReused() = memberDetailsClose(reconnect = false)

    @Test fun memberDetailsCloseWhenTheConnectionAttemptChanges() = memberDetailsClose(reconnect = true)

    private fun memberDetailsClose(reconnect: Boolean) {
        val alice = Ts3Participant(2, 1, "Fixture Alice", false, false, false, "fixture-alice")
        val self = alice.copy(id = 4, nickname = "Fixture Self", uniqueIdentifier = "fixture-self")
        val snapshot =
            SessionSnapshot(
                channels = listOf(Ts3Channel(1, 0, 0, "Fixture Channel", 2, false, true)),
                participants = listOf(self, alice),
                ownClientId = self.id,
            )
        val connected =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = snapshot,
                bookmarkConnection = BookmarkConnection("unchanged", "example.invalid", 9987, "Fixture"),
            )
        val state = mutableStateOf(connected)
        val chat = mutableStateOf(ChatState(binding = ChatBinding(1, 1, 1, 4)))
        rule.setContent {
            Ts3MobileTheme(darkTheme = false) {
                ConnectedContent(
                    state = state.value,
                    onDisconnect = {},
                    onPlaybackMutedChange = {},
                    onParticipantMutedChange = { _, _ -> },
                    onParticipantVolumeChange = { _, _ -> },
                    onAudioRouteSelected = {},
                    onMicrophoneModeChanged = {},
                    onPushToTalkChanged = {},
                    onJoinChannel = { _, _ -> },
                    chat = chat.value,
                )
            }
        }
        val title = rule.activity.getString(R.string.member_details_title)
        rule.onNodeWithText(alice.nickname).performTouchInput { longClick() }
        rule.onNodeWithText(title).assertExists()
        rule.runOnIdle {
            if (reconnect) {
                chat.value = chat.value.copy(binding = ChatBinding(1, 2, 1, 4))
            } else {
                val bob = alice.copy(nickname = "Fixture Bob", uniqueIdentifier = "fixture-bob")
                state.value = connected.copy(snapshot = snapshot.copy(participants = listOf(self, bob)))
            }
        }
        rule.onNodeWithText(title).assertDoesNotExist()
    }

    @Test fun queuedAutoPreviewDoesNotStartAfterWifiIsNoLongerQualified() =
        runBlocking {
            withContext(Dispatchers.Main.immediate) {
                val firstStarted = CompletableDeferred<Unit>()
                val finishFirst = CompletableDeferred<Unit>()
                val secondStartedOnWifi = CompletableDeferred<Boolean>()
                var wifi = true
                val first =
                    checkNotNull(
                        ChannelAttachment.parse(
                            fixtureAttachmentReference("AAECAwQFBgcICQoLDA0ODxAREhM=", 1).replace("probe.txt", "one.png"),
                        ),
                    )
                val second =
                    checkNotNull(
                        ChannelAttachment.parse(
                            fixtureAttachmentReference("AAECAwQFBgcICQoLDA0ODxAREhM=", 1).replace("probe.txt", "two.png"),
                        ),
                    )
                val previews =
                    ChatInlineImageScope(this, rule.activity.cacheDir, autoPreviewEnabled = { wifi }) { attachment ->
                        AttachmentDownload {
                            if (attachment.fileName == "one.png") {
                                firstStarted.complete(Unit)
                                finishFirst.await()
                            } else {
                                secondStartedOnWifi.complete(wifi)
                            }
                            ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                        }
                    }
                try {
                    previews.request(first)
                    withTimeout(5_000) { firstStarted.await() }
                    previews.request(second)
                    wifi = false
                    finishFirst.complete(Unit)
                    withTimeout(5_000) {
                        while (previews.stateFor(second) == ChatInlineImageState.Loading) delay(10)
                    }
                    assertEquals(ChatInlineImageState.Manual, previews.stateFor(second))
                    assertFalse(secondStartedOnWifi.isCompleted)
                } finally {
                    previews.clear()
                }
            }
        }

    @Test fun staleKickConfirmationExpiresWhenAReconnectedClientIdIsReused() {
        val context = rule.activity
        val previous = ModerationPreferences.isEnabled(context)
        ModerationPreferences.setEnabled(context, true)
        val alice = Ts3Participant(7, 2, "Fixture Alice", false, false, false, "fixture-id-a")
        val bob = alice.copy(nickname = "Fixture Bob", uniqueIdentifier = "fixture-id-b")
        val connection = BookmarkConnection("retained-token", "profile.example.invalid", 9987, "Fixture")
        val state =
            mutableStateOf(
                TeamSpeakServiceState(
                    status = ConnectionStatus(ConnectionPhase.CONNECTED),
                    snapshot = SessionSnapshot(participants = listOf(alice)),
                    bookmarkConnection = connection,
                ),
            )
        var observed: KickClientRequest? = null
        val callbacks =
            ModerationCallbacks(
                moveClient = { ControlOutcome(ControlStatus.ACCEPTED) },
                setClientTalker = { ControlOutcome(ControlStatus.ACCEPTED) },
                kickClient = {
                    observed = it
                    ControlOutcome(ControlStatus.ACCEPTED)
                },
                createTemporaryChannel = { ControlOutcome(ControlStatus.ACCEPTED) },
            )
        val snackbar = SnackbarHostState()
        val attempt = mutableStateOf(1L)
        try {
            rule.setContent {
                Ts3MobileTheme(darkTheme = false) {
                    val host = rememberSessionModerationHost(state.value, callbacks, snackbar, true, attempt.value) {}
                    Button(onClick = {
                        host.participantActions?.invoke(alice)?.first { it.labelRes == R.string.moderation_kick_server }?.onClick?.invoke()
                    }) { Text("Open fixture dialogue") }
                }
            }
            rule.onNodeWithText("Open fixture dialogue").performClick()
            val staleLabel = context.getString(R.string.moderation_kick_server_confirm, alice.nickname)
            rule.onNodeWithText(staleLabel).assertExists()
            // The UI can observe the new connected attempt without an intermediate reconnect frame.
            rule.runOnIdle {
                attempt.value = 2L
                state.value =
                    state.value.copy(
                        status = ConnectionStatus(ConnectionPhase.CONNECTED),
                        snapshot = SessionSnapshot(participants = listOf(bob)),
                    )
            }
            rule.onNodeWithText(staleLabel).assertDoesNotExist()
            rule.onNodeWithText(context.getString(R.string.moderation_kick_confirm_button)).assertDoesNotExist()
            rule.runOnIdle { assertNull(observed) }
        } finally {
            ModerationPreferences.setEnabled(context, previous)
        }
    }
}
