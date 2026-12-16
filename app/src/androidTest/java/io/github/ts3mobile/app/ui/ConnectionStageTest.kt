package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.appearance.StageAppearance
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConnectionStageTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun connectionScreenRendersStageHeaderAndWarmPaperSheet() {
        val fixture = UiFixture(connected = false)
        rule.setContent { fixture.Render(locale = "zh-CN") }
        rule.onNodeWithTag(CONNECTION_STAGE_HEADER_TAG).assertIsDisplayed()
        rule.onNodeWithTag(CONNECTION_SHEET_TAG).assertIsDisplayed()
        rule.onNodeWithText("TS3 Mobile").assertIsDisplayed()
        rule.onNodeWithContentDescription("更多选项").assertIsDisplayed()
        rule.onNodeWithText("连接服务器").assertIsDisplayed()
        rule.onNodeWithText("连接").assertIsDisplayed()
    }

    @Test fun coverGrowsWithTheWindowAndKeepsTheActionOnShortScreens() {
        val fixture = UiFixture()
        var height by mutableStateOf(640.dp)
        var statusBarTop = 0.dp
        rule.setContent {
            val density = LocalDensity.current
            statusBarTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
            Box(Modifier.requiredWidth(378.dp).requiredHeight(height)) { fixture.Render(locale = "zh-CN", showInvite = true) }
        }
        val header = rule.onNodeWithTag(CONNECTION_STAGE_HEADER_TAG)

        fun coverHeightBelowStatusBar() = header.getUnclippedBoundsInRoot().let { it.bottom - it.top - statusBarTop }
        val compact = coverHeightBelowStatusBar()
        rule.onNodeWithTag("connection_action").assertIsDisplayed()
        rule.onNodeWithText("最近连接").assertIsDisplayed()

        rule.runOnIdle { height = 760.dp }
        val reference = coverHeightBelowStatusBar()
        assertTrue("Reference cover was out of range: $reference", reference in 166.dp..198.dp)
        assertTrue("Short screens need less artwork", compact < reference)
        rule.runOnIdle { height = 910.dp }
        val tall = coverHeightBelowStatusBar()
        assertTrue("Tall screens need room for the scenery", tall - reference in 48.dp..72.dp)
        rule.onNodeWithTag("connection_action").assertIsDisplayed()
    }

    @Test fun largeTextConnectionStageKeepsHeaderAndPrimaryActionAccessible() {
        val fixture = UiFixture(connected = false)
        rule.setContent { fixture.Render(locale = "zh-CN", fontScale = 1.8f) }
        rule.onNodeWithTag(CONNECTION_STAGE_HEADER_TAG).assertIsDisplayed()
        rule.onNodeWithText("TS3 Mobile").assertIsDisplayed()
        rule.onNodeWithContentDescription("更多选项").assertIsDisplayed()
        rule.onNodeWithText("连接").performScrollTo().assertIsDisplayed()
    }

    @Test fun launchIntroSkipsImmediatelyWhenReduceMotionIsEnabled() {
        var revealStarted = false
        var finished = false
        var visible by mutableStateOf(true)
        rule.setContent {
            Ts3MobileTheme {
                CompositionLocalProvider(LocalStage provides StageAppearance(reduceMotion = true)) {
                    LaunchIntroOverlay(
                        visible = visible,
                        onRevealStart = { revealStarted = true },
                        onFinished = {
                            finished = true
                            visible = false
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue(revealStarted)
        assertTrue(finished)
        rule.onNodeWithTag(LAUNCH_INTRO_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test fun launchIntroFinishesAndRevealsUnderlyingContent() {
        var revealStarted = false
        var finished = false
        var visible by mutableStateOf(true)
        rule.setContent {
            Ts3MobileTheme {
                CompositionLocalProvider(LocalStage provides StageAppearance(reduceMotion = false)) {
                    LaunchIntroOverlay(
                        visible = visible,
                        onRevealStart = { revealStarted = true },
                        onFinished = {
                            finished = true
                            visible = false
                        },
                    )
                }
            }
        }
        rule.waitUntil(timeoutMillis = 3_000) { finished }
        assertTrue(revealStarted)
        rule.onNodeWithTag(LAUNCH_INTRO_OVERLAY_TAG).assertDoesNotExist()
    }
}
