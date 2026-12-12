package io.github.ts3mobile.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.appearance.StageAppearance
import io.github.ts3mobile.app.appearance.StageBackground
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.history.ServerHistoryEntry
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

class ConnectionFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val studio = ServerBookmark("d", 1, "星环电台", "voice.example.org", nickname = "林小屿")
    private val coast =
        ServerBookmark("b", 1, "潮汐俱乐部", "tide.example.org", nickname = "小海风", password = "fixture", rememberPasswords = true)

    private fun fixture() =
        UiFixture().apply {
            form.value = form.value.copy(host = studio.host, nickname = studio.nickname)
            history.value = listOf(studio.endpoint(), coast.endpoint(), ServerHistoryEntry("echo.example.net", 9991))
            bookmarks.value = BookmarkState(listOf(studio, coast), loading = false)
        }

    @Test fun recentOnlyFillsEndpointAndBookmarkExplicitlyFillsTheRestWithoutConnecting() {
        val fixture = fixture()
        rule.setContent { fixture.Render(locale = "zh-CN", showInvite = true) }
        rule.onNodeWithText("粘贴邀请").assertIsDisplayed()
        rule.onNodeWithText("连接到 星环电台").assertIsDisplayed()
        rule.onNodeWithText("潮汐俱乐部").performScrollTo().performClick()
        // Selecting from Recent clears bookmark credentials/nickname, so the primary CTA stays generic "连接".
        rule.onNodeWithText("连接").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals("", fixture.form.value.password)
            assertEquals(studio.nickname, fixture.form.value.nickname)
        }
        rule.onNodeWithContentDescription("显示密码").performClick()
        rule.onNodeWithText("我的收藏").performScrollTo().performClick()
        rule.onNodeWithText("潮汐俱乐部").performScrollTo().performClick()
        rule.onNodeWithContentDescription("显示密码").assertExists()
        rule.runOnIdle {
            assertEquals(coast.nickname, fixture.form.value.nickname)
            assertEquals(coast.password, fixture.form.value.password)
            assertEquals(0, fixture.connects)
            assertTrue(fixture.bookmarkConnections.isEmpty())
        }
        rule.onNodeWithText("连接到 潮汐俱乐部").performClick()
        rule.runOnIdle { assertEquals(1, fixture.connects) }
    }

    @Test fun bookmarksTabSignalsHiddenEntriesBeyondThreeAndOpensFullList() {
        val extras =
            (1..5).map { idx ->
                ServerBookmark("bk-$idx", 1, "收藏房间 $idx", "room$idx.example.org", nickname = "成员$idx")
            }
        val fixture = UiFixture().apply { bookmarks.value = BookmarkState(extras, loading = false) }
        rule.setContent { fixture.Render(locale = "zh-CN") }
        rule.onNodeWithText("我的收藏").performScrollTo().performClick()
        rule.onNodeWithText("收藏房间 1").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("收藏房间 3").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("还有 2 个收藏服务器").performScrollTo().performClick()
        rule.onNodeWithText("收藏房间 5").performScrollTo().assertIsDisplayed()
    }

    @Test fun legacySplashBlocksEarlyTapsUntilTheFormIsRevealed() {
        val fixture = fixture()
        var overlayVisible by mutableStateOf(true)
        var ready by mutableStateOf(false)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Box {
                fixture.Render(revealReady = ready)
                LaunchIntroOverlay(
                    visible = overlayVisible,
                    onRevealStart = { ready = true },
                    onFinished = { overlayVisible = false },
                )
            }
        }
        val action = rule.onNodeWithTag("connection_action")
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            rule.mainClock.advanceTimeBy(160)
            rule.onNodeWithTag(LAUNCH_INTRO_OVERLAY_TAG).assertIsDisplayed()
            action.performTouchInput { click() }
            rule.runOnIdle { assertEquals(0, fixture.connects) }
        }
        rule.mainClock.advanceTimeBy(1_100)
        rule.mainClock.autoAdvance = true
        rule.onNodeWithTag(LAUNCH_INTRO_OVERLAY_TAG).assertDoesNotExist()
        action.assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertEquals(1, fixture.connects) }
    }

    @Test fun cancellationRetryAndSessionHandoffKeepOnlyOneLiveAction() {
        val fixture = fixture()
        var ready by mutableStateOf(false)
        rule.setContent { fixture.Render(showInvite = true, revealReady = ready) }
        rule.runOnIdle { ready = true }
        val action = rule.onNodeWithTag("connection_action")
        val resting = action.fetchSemanticsNode().boundsInRoot
        val cover = rule.onNodeWithTag(CONNECTION_STAGE_HEADER_TAG)
        val headerBounds = cover.fetchSemanticsNode().boundsInRoot

        fun phase(next: ConnectionPhase) {
            rule.runOnIdle { fixture.state.value = fixture.state.value.copy(status = ConnectionStatus(next)) }
        }
        phase(ConnectionPhase.CONNECTING)
        assertEquals(headerBounds, cover.fetchSemanticsNode().boundsInRoot)
        assertEquals(resting, action.fetchSemanticsNode().boundsInRoot)
        rule.onNodeWithText("Bookmarks").assertIsNotEnabled()
        rule.onNodeWithText("Paste invite").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(1, fixture.disconnects) }
        phase(ConnectionPhase.DISCONNECTING)
        action.assertIsNotEnabled()
        phase(ConnectionPhase.ERROR)
        rule.onNodeWithText("Reconnect").performClick()
        rule.runOnIdle { assertEquals(1, fixture.connects) }
        phase(ConnectionPhase.CONNECTING)
        rule.runOnIdle { fixture.state.value = UiFixture(connected = true).state.value }
        rule.onNodeWithText("Disconnect").assertIsEnabled()
        rule.onNodeWithTag(CONNECTION_SHEET_TAG).assertDoesNotExist()
        action.assertDoesNotExist()
        phase(ConnectionPhase.DISCONNECTED)
        rule.onNodeWithText("Disconnect").assertDoesNotExist()
        action.assertIsEnabled()
    }

    @Test fun largeTypeAndShortViewportCanReachAllFieldsAndBothServerSources() {
        val fixture = fixture()
        rule.setContent {
            Box(Modifier.width(320.dp).height(340.dp)) { fixture.Render(fontScale = 1.8f, dark = true, showInvite = true) }
        }
        rule.onNodeWithText("Paste invite").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Server address").performScrollTo().performTextReplacement("other.example.net")
        rule.onNodeWithText("Port").performScrollTo().performTextReplacement("65535")
        rule.onNodeWithText("Nickname").performScrollTo().performTextReplacement("Sky")
        rule.onNodeWithText("Server password").performScrollTo().performTextReplacement("fixture-only")
        rule.onNodeWithText("Server password").performImeAction()
        rule.onNodeWithText("Connect").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Bookmarks").performScrollTo().performClick()
        rule.onNodeWithText("All bookmarks").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Recent").performScrollTo().performClick()
        rule.onNodeWithText("Manage").performScrollTo().assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(65535, fixture.form.value.toServerConfigOrNull()?.port)
            assertEquals(0, fixture.connects)
        }
    }

    @Test fun lightConnectionPreview() = preview(false)

    @Test fun reducedMotionDarkPreviewDoesNotWaitForSplashAnimation() = preview(true)

    private fun preview(dark: Boolean) {
        val fixture = fixture()
        val config = Configuration(rule.activity.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        val context = rule.activity.createConfigurationContext(config)
        rule.setContent {
            Ts3MobileTheme(darkTheme = dark) {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalConfiguration provides config,
                    LocalStage provides StageAppearance(background = StageBackground.TIDE, reduceMotion = dark),
                ) {
                    ConnectionForm(
                        form = fixture.form.value,
                        history = fixture.history.value,
                        historyError = false,
                        phase = ConnectionPhase.DISCONNECTED,
                        onHostChanged = {}, onPortChanged = {}, onNicknameChanged = {}, onPasswordChanged = {},
                        onHistorySelected = {}, onHistoryRemoved = {}, onConnect = {}, onDisconnect = {},
                        bookmarks = fixture.bookmarks.value, onBookmarkSelect = {}, guideToBookmarks = false,
                        revealReady = !dark,
                        moreMenu = { MainScreenMoreMenu({}, emptyList(), null, onDarkStage = true) },
                        actions = { PasteInviteAction(true) {} },
                    )
                }
            }
        }
        rule.onNodeWithTag("connection_action").assertIsDisplayed()
        val output = File(rule.activity.getExternalFilesDir(null), "ui-previews").apply { mkdirs() }
        File(output, "connection-direct-$dark.png").outputStream().use {
            check(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
