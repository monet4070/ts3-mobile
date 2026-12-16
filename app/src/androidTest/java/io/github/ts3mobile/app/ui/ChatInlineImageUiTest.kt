package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.app.chat.ChatConversation
import io.github.ts3mobile.app.chat.ChatMessage
import io.github.ts3mobile.app.chat.ChatMessageKind
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.settings.ChatImagePreviewMode
import io.github.ts3mobile.app.settings.ChatImagePreviewPreferences
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.protocol.AttachmentDownload
import io.github.ts3mobile.protocol.ChannelAttachment
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.VirtualServerUid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ChatInlineImageUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun turningOnAutoPreviewLoadsExistingImagesAndTabSwitchReusesThePreview() {
        val context = rule.activity
        val previousMode = ChatImagePreviewPreferences.read(context)
        ChatImagePreviewPreferences.write(context, ChatImagePreviewMode.MANUAL)
        val attempts = AtomicInteger()
        val png = fixturePng(64)
        val state = fixtureAttachmentState(checkNotNull(VirtualServerUid.parse(UID)))
        val body = "[url=${imageReference("image.png")}]Image attachment[/url]"
        val chat =
            mutableStateOf(
                ChatState(
                    binding = ChatBinding(1, 1, 1, 4),
                    connected = true,
                    established = true,
                    conversations =
                        listOf(
                            ChatConversation(messages = listOf(ChatMessage(1, 1, 0, ChatMessageKind.INCOMING, 1, "Fixture", body))),
                        ),
                ),
            )

        try {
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
                        chat = chat.value,
                        openChatAttachment = { _, _, _ ->
                            attempts.incrementAndGet()
                            stagedImage(png)
                        },
                    )
                }
            }
            val chatTab = rule.onNodeWithText(context.getString(R.string.tab_chat))
            val channelsTab = rule.onNodeWithText(context.getString(R.string.tab_channels))
            chatTab.performClick()
            rule.onNodeWithText(context.getString(R.string.chat_inline_image_tap_preview)).assertIsDisplayed()
            assertEquals(0, attempts.get())

            channelsTab.performClick()
            ChatImagePreviewPreferences.write(context, ChatImagePreviewMode.ALWAYS)
            chatTab.performClick()
            rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("image.png").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, attempts.get())

            channelsTab.performClick()
            chatTab.performClick()
            rule.onNodeWithContentDescription("image.png").assertIsDisplayed()
            assertEquals(1, attempts.get())

            rule.runOnIdle { chat.value = chat.value.copy(binding = ChatBinding(1, 2, 1, 4)) }
            rule.waitUntil(5_000) { attempts.get() == 2 }
            rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("image.png").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            ChatImagePreviewPreferences.write(context, previousMode)
        }
    }

    @Test
    fun tappingALoadingThumbnailWaitsForItsTransferToCloseBeforeOpeningTheOriginal() {
        val context = rule.activity
        val previousMode = ChatImagePreviewPreferences.read(context)
        ChatImagePreviewPreferences.write(context, ChatImagePreviewMode.ALWAYS)
        val state = fixtureAttachmentState(checkNotNull(VirtualServerUid.parse(UID)))
        val attachment = checkNotNull(ChannelAttachment.parse(imageReference("handoff.png")))
        val requested = AtomicInteger()
        val inCleanup = AtomicBoolean()
        val permitCleanup = CompletableDeferred<Unit>()
        val png = fixturePng(64)
        try {
            rule.setContent {
                TestVerifiedFileSaveHost {
                    val actions =
                        checkNotNull(
                            rememberChatAttachmentActions(state, ChatBinding(1, 1, 1, 4)) { _, _, _ ->
                                AttachmentDownload { directory ->
                                    if (requested.incrementAndGet() == 1) {
                                        try {
                                            awaitCancellation()
                                        } finally {
                                            withContext(NonCancellable) {
                                                inCleanup.set(true)
                                                permitCleanup.await()
                                            }
                                        }
                                    }
                                    stagedImage(png).stage(directory)
                                }
                            },
                        )
                    ChatInlineImageCard(attachment, checkNotNull(actions.inlineImages), actions::open)
                }
            }
            rule.waitUntil(5_000) { requested.get() == 1 }
            rule.onNodeWithTag("chat_inline_image_handoff.png").performClick()
            rule.onNodeWithText(context.getString(R.string.chat_attachment_title)).assertExists()
            rule.waitUntil(5_000) { inCleanup.get() }
            assertEquals(1, requested.get())
            permitCleanup.complete(Unit)
            rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("handoff.png").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(2, requested.get())
            rule.onNodeWithText(context.getString(R.string.action_close)).performClick()
            rule.onNodeWithText(context.getString(R.string.chat_inline_image_tap_preview)).assertExists()
        } finally {
            permitCleanup.complete(Unit)
            ChatImagePreviewPreferences.write(context, previousMode)
        }
    }

    @Test
    fun evictedBitmapsReturnToTapToPreviewWithoutAnAutomaticRetry() =
        runBlocking {
            val png = fixturePng(720)
            val downloads = AtomicInteger()
            withContext(Dispatchers.Main) {
                val previews =
                    ChatInlineImageScope(this, rule.activity.cacheDir, autoPreviewEnabled = { true }) {
                        downloads.incrementAndGet()
                        stagedImage(png)
                    }
                try {
                    val files = List(10) { checkNotNull(ChannelAttachment.parse(imageReference("image-$it.png"))) }
                    for (file in files) {
                        previews.request(file)
                        withTimeout(5_000) {
                            while (previews.stateFor(file) == ChatInlineImageState.Loading) delay(10)
                        }
                        assertTrue(previews.stateFor(file) is ChatInlineImageState.Ready)
                    }
                    assertEquals(ChatInlineImageState.Manual, previews.stateFor(files.first()))
                    assertEquals(files.size, downloads.get())
                } finally {
                    previews.clear()
                }
            }
        }

    @Test
    fun previewQueueCancelsWhenLastCardLeavesAndRechecksNetworkBeforeStarting() =
        runBlocking {
            val png = fixturePng(64)
            val first = checkNotNull(ChannelAttachment.parse(imageReference("first.png")))
            val removed = checkNotNull(ChannelAttachment.parse(imageReference("removed.png")))
            val metered = checkNotNull(ChannelAttachment.parse(imageReference("metered.png")))
            val started = CompletableDeferred<Unit>()
            val finishFirst = CompletableDeferred<Unit>()
            withContext(Dispatchers.Main) {
                val opened = mutableListOf<String>()
                var unmetered = true
                val previews =
                    ChatInlineImageScope(this, rule.activity.cacheDir, autoPreviewEnabled = { unmetered }) { file ->
                        opened += file.fileName
                        AttachmentDownload { directory ->
                            if (file.fileName == first.fileName) {
                                started.complete(Unit)
                                finishFirst.await()
                            }
                            stagedImage(png).stage(directory)
                        }
                    }
                try {
                    previews.observeVisible(first)
                    withTimeout(3_000) { started.await() }

                    val removeFirstCard = previews.observeVisible(removed)
                    val removeSecondCard = previews.observeVisible(removed)
                    removeFirstCard()
                    assertEquals(ChatInlineImageState.Loading, previews.stateFor(removed))
                    removeSecondCard()
                    assertEquals(ChatInlineImageState.Manual, previews.stateFor(removed))
                    previews.observeVisible(metered)

                    unmetered = false
                    finishFirst.complete(Unit)
                    withTimeout(5_000) {
                        while (previews.stateFor(metered) == ChatInlineImageState.Loading) delay(10)
                    }
                    assertEquals(listOf(first.fileName), opened)
                    assertEquals(ChatInlineImageState.Manual, previews.stateFor(metered))
                } finally {
                    finishFirst.complete(Unit)
                    previews.clear()
                }
            }
        }

    @Test
    fun loadingOneImageDoesNotRecomposeUnrelatedImageCardReaders() {
        val png = fixturePng(64)
        val first = checkNotNull(ChannelAttachment.parse(imageReference("card-a.png")))
        val second = checkNotNull(ChannelAttachment.parse(imageReference("card-b.png")))
        val releaseSecond = CompletableDeferred<Unit>()
        val firstCompositions = AtomicInteger()
        val secondCompositions = AtomicInteger()
        lateinit var previews: ChatInlineImageScope

        rule.setContent {
            val coroutineScope = rememberCoroutineScope()
            previews =
                remember {
                    ChatInlineImageScope(coroutineScope, rule.activity.cacheDir, autoPreviewEnabled = { true }) { file ->
                        AttachmentDownload { directory ->
                            if (file.fileName == second.fileName) releaseSecond.await()
                            stagedImage(png).stage(directory)
                        }
                    }
                }
            Column {
                ObservedImageReader(previews, first, firstCompositions)
                ObservedImageReader(previews, second, secondCompositions)
            }
        }
        try {
            rule.runOnIdle { previews.request(first) }
            rule.waitUntil(5_000) { previews.stateFor(first) is ChatInlineImageState.Ready }
            rule.waitForIdle()
            val firstCountAfterReady = firstCompositions.get()

            rule.runOnIdle { previews.request(second) }
            rule.waitUntil(5_000) { previews.stateFor(second) == ChatInlineImageState.Loading }
            // Let the reader compose Loading before the download can publish Ready.
            rule.waitForIdle()
            releaseSecond.complete(Unit)
            rule.waitUntil(5_000) { previews.stateFor(second) is ChatInlineImageState.Ready }
            rule.waitForIdle()

            assertEquals(firstCountAfterReady, firstCompositions.get())
            assertTrue(secondCompositions.get() >= 3)
        } finally {
            releaseSecond.complete(Unit)
            rule.runOnIdle { previews.clear() }
        }
    }

    @Composable
    private fun ObservedImageReader(
        previews: ChatInlineImageScope,
        file: ChannelAttachment,
        counter: AtomicInteger,
    ) {
        previews.stateFor(file)
        SideEffect { counter.incrementAndGet() }
    }

    private fun stagedImage(png: ByteArray): AttachmentDownload =
        AttachmentDownload { directory ->
            withContext(Dispatchers.IO) {
                val staged = Files.createTempFile(directory, "fixture-image", ".png")
                ChannelFileResult.Success(Files.write(staged, png))
            }
        }

    private fun fixturePng(edge: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun imageReference(name: String): String = fixtureAttachmentReference(UID, 1).replace("filename=probe.txt", "filename=$name")

    private companion object {
        const val UID = "AAECAwQFBgcICQoLDA0ODxAREhM="
    }
}
