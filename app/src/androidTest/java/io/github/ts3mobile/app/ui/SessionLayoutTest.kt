package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.audioControlKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class SessionLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun connectionKeepsConnectAndBookmarksInTheFirstViewport() {
        val fixture = UiFixture()
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("Connect").assertIsDisplayed()
        rule.onNodeWithText("Bookmarks").assertIsDisplayed().performClick()
        rule.onNodeWithText("All bookmarks").assertIsDisplayed().performClick()
        rule.onNodeWithText("Add bookmark").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, fixture.connects) }
    }

    @Test fun narrowConnectionTabsKeepWholeWordsWhenTheActionChanges() {
        val fixture = UiFixture()
        rule.setContent { Box(Modifier.width(360.dp)) { fixture.Render(showInvite = true) } }
        assertTextFits("Recent")
        rule.onNodeWithText("Bookmarks").performScrollTo().performClick()
        assertTextFits("Bookmarks")
        assertTextFits("Recent")
        assertTextFits("All bookmarks")
    }

    @Test fun sessionShortcutsReleasePttBeforeOpeningTheirDialogs() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Push to talk").performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.onNodeWithContentDescription("Find channels and users").performClick()
        rule.onNodeWithText("Channel, topic or nickname").assertIsDisplayed()
        rule.runOnIdle { assertEquals(listOf(true, false), fixture.transmission) }
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithContentDescription("Push to talk").performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.onNodeWithContentDescription("Away and status").performClick()
        rule.onNodeWithText("Set away").assertIsDisplayed()
        rule.runOnIdle { assertEquals(listOf(true, false, true, false), fixture.transmission) }
    }

    @Test fun unreadBadgeLeavesTheChatLabelReadableAndClearsWhenRead() {
        val fixture = UiFixture(connected = true)
        repeat(110) { fixture.receiveText("Fixture incoming $it") }
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("99+").assertIsDisplayed()
        assertTextFits("Chat")
        savePreview("session-unread-badge")
        rule.onNodeWithText("Chat").performClick()
        rule.onNodeWithTag("chat_new_messages").performClick()
        rule.onNodeWithText("Fixture incoming 109").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, fixture.chat.value.totalUnread) }
        rule.onNodeWithText("99+").assertDoesNotExist()
    }

    @Test fun narrowLargeTextKeepsDisconnectAndAllTabsReachable() {
        val fixture = UiFixture(connected = true)
        fixture.state.value = fixture.state.value.copy(serverLabel = "A long fixture server name for narrow layouts")
        rule.setContent {
            Box(Modifier.width(320.dp).height(640.dp)) { fixture.Render(fontScale = 1.8f) }
        }
        assertTextFits("Disconnect")
        assertTextFits("Push to talk")
        rule.onNodeWithContentDescription("More options").assertIsDisplayed().performClick()
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithText("Diagnostics").performScrollTo().performClick()
        rule.onNodeWithText("Copy").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Find channels and users").assertIsDisplayed()
        rule.onNodeWithContentDescription("Away and status").assertIsDisplayed()
        rule.onNodeWithText("Users").performScrollTo().performClick()
        assertTextFits("Users")
        rule.onNodeWithText("Chat").performScrollTo().performClick()
        assertTextFits("Chat")
        rule.onNodeWithText("Channels").performScrollTo().performClick()
        assertTextFits("Channels")
        savePreview("session-narrow-large")
        rule.onNodeWithText("Disconnect").performClick()
        rule.runOnIdle { assertEquals(1, fixture.disconnects) }
    }

    @Test fun chineseLargeTextPttFitsAndOnlyConfirmedVoiceShowsTalking() {
        val fixture = UiFixture(connected = true)
        rule.setContent { Box(Modifier.width(320.dp).height(640.dp)) { fixture.Render(fontScale = 1.8f, locale = "zh-CN") } }
        assertTextFits("按住说话")
        rule.onNodeWithContentDescription("按住说话").performTouchInput { down(center) }
        assertTextFits("准备发言")
        rule.onNodeWithText("正在说话").assertDoesNotExist()
        rule.runOnIdle { fixture.state.value = fixture.state.value.copy(isTransmitting = true) }
        assertTextFits("正在说话")
        rule.onNodeWithText("正在说话").performTouchInput { cancel() }
        rule.runOnIdle { assertEquals(listOf(true, false), fixture.transmission) }
    }

    @Test fun narrowMicrophoneSelectorUsesItsActualAvailableWidth() {
        val fixture = UiFixture(connected = true)
        rule.setContent { Box(Modifier.width(320.dp)) { fixture.Render() } }
        rule.onNodeWithText("Hold").assertIsDisplayed().performClick()
        rule.onNodeWithText("Gate").performClick()
        assertTextFits("Gate")
        rule.runOnIdle { assertEquals(MicrophoneMode.VOLUME_GATE, fixture.state.value.microphoneMode) }
        savePreview("session-narrow-gate")
    }

    @Test fun chineseGateSelectionDoesNotWrapAnyModeLabel() {
        val fixture = UiFixture(connected = true)
        fixture.state.value = fixture.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE, isCapturing = true)
        rule.setContent { fixture.Render(locale = "zh-CN") }
        val usesMenu = rule.onAllNodesWithText("关闭").fetchSemanticsNodes().isEmpty()
        if (usesMenu) rule.onNodeWithText("音量门控").assertIsDisplayed().performClick()
        listOf("关闭", "按住", "常开", "音量门控").forEach { assertTextFits(it, inSheet = usesMenu) }
        savePreview("session-gate-zh", inSheet = usesMenu)
    }

    @Test fun liveSpeakerRailReflectsActiveVoiceAndOwnTransmission() {
        val fixture = UiFixture(connected = true)
        fixture.state.value =
            fixture.state.value.copy(
                snapshot =
                    fixture.state.value.snapshot.copy(
                        participants = fixture.state.value.snapshot.participants.map { it.copy(isTalking = false) },
                    ),
            )
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Adjust volume for Sam").assert(!hasStateDescription("Talking"))
        rule.onNodeWithContentDescription("Me").assert(!hasStateDescription("Talking"))

        rule.runOnIdle {
            fixture.state.value = fixture.state.value.copy(activeSpeakerIds = setOf(2), isTransmitting = true)
        }
        rule.onNodeWithContentDescription("Adjust volume for Sam").assert(hasStateDescription("Talking"))
        rule.onNodeWithContentDescription("Me").assert(hasStateDescription("Talking"))
    }

    @Test fun stagePillVolumeBarTracksContinuousDrag() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("Adjust volume for Sam").performClick()
        rule.onNode(
            hasContentDescription("Adjust volume for Sam") and
                androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress),
        ).performTouchInput {
            swipeRight(startX = width * 0.25f, endX = width * 0.85f, durationMillis = 120L)
        }
        rule.runOnIdle {
            val updated = fixture.state.value.participantAudioSettings.values.single().volumePercent
            assertTrue("Expected volume > 140 after right drag, got $updated", updated > 140)
        }
    }

    @Test fun channelMemberRowShowsOnlyCustomizedLocalVolumeOrMute() {
        val fixture = UiFixture(connected = true)
        val samKey = fixture.state.value.snapshot.participants[1].audioControlKey()
        rule.setContent { fixture.Render() }
        rule.onNodeWithText("100%").assertDoesNotExist()
        rule.onNodeWithText("Muted").assertDoesNotExist()

        rule.runOnIdle {
            fixture.state.value =
                fixture.state.value.copy(
                    participantAudioSettings = mapOf(samKey to ParticipantAudioSettings(volumePercent = 145)),
                )
        }
        rule.onNodeWithText("145%").assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value =
                fixture.state.value.copy(
                    participantAudioSettings = mapOf(samKey to ParticipantAudioSettings(volumePercent = 145, muted = true)),
                )
        }
        rule.onNodeWithText("Muted").assertIsDisplayed()
        rule.onNodeWithText("145%").assertDoesNotExist()
    }

    private fun assertTextFits(
        text: String,
        inSheet: Boolean = false,
    ) {
        val layouts = mutableListOf<TextLayoutResult>()
        val node =
            if (inSheet) {
                rule.onNode(hasText(text) and hasAnyAncestor(hasTestTag("session_sheet")), useUnmergedTree = true)
            } else {
                rule.onNodeWithText(text, useUnmergedTree = true)
            }
        node.assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("No layout for $text", layouts.isNotEmpty())
        layouts.forEach { layout ->
            // Single-line paragraphs can retain their offered width after Text
            // shrinks to its glyphs. Inspect the glyphs, not paragraph width.
            assertFalse("Clipped height: $text", layout.didOverflowHeight)
            assertEquals("Wrapped label: $text", 1, layout.lineCount)
            assertFalse("Ellipsized label: $text", layout.isLineEllipsized(0))
            assertTrue(
                "Clipped glyph: $text; size=${layout.size}",
                (0 until layout.layoutInput.text.length).all { offset ->
                    val glyph = layout.getBoundingBox(offset)
                    glyph.left >= -0.5f && glyph.right <= layout.size.width + 0.5f
                },
            )
        }
    }

    private fun savePreview(
        name: String,
        inSheet: Boolean = false,
    ) {
        val output = File(rule.activity.getExternalFilesDir(null), "ui-previews").apply { mkdirs() }
        File(output, "$name.png").outputStream().use {
            val node = if (inSheet) rule.onNode(hasTestTag("session_sheet")) else rule.onRoot()
            check(node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
