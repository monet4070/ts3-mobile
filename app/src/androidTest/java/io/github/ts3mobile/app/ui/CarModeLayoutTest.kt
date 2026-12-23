package io.github.ts3mobile.app.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

class CarModeLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var wide by mutableStateOf(true)
    private var tx by mutableStateOf(false)
    private var dark by mutableStateOf(false)
    private var quiet by mutableStateOf(false)
    private var safetyMuted by mutableStateOf(false)
    private var speaker by mutableStateOf("Kadon · Car 2")
    private var otherSpeakers by mutableStateOf(0)
    private val events = mutableListOf<Boolean>()

    private fun render(
        language: String,
        width: Int,
        height: Int,
        scale: Float = 1f,
    ) {
        val fixture = UiFixture(true).state.value
        val snapshot = fixture.snapshot
        val state =
            fixture.copy(
                serverLabel = "TS3 Convoy Server",
                snapshot = snapshot.copy(channels = snapshot.channels.map { it.copy(name = "Highway Convoy · 1") }),
                audioRouting = AudioRoutingState(listOf(AudioRouteOption(10, AudioRouteKind.BLUETOOTH)), 10),
            )
        val now = SystemClock.elapsedRealtime()
        rule.setContent {
            val context = LocalContext.current
            val config = remember { Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) } }
            val localized = remember { context.createConfigurationContext(config) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val w = if (wide) width else height
                val h = if (wide) height else width
                val density = minOf(constraints.maxWidth.toFloat() / w, constraints.maxHeight.toFloat() / h)
                CompositionLocalProvider(
                    LocalDensity provides Density(density, scale),
                    LocalContext provides localized,
                    LocalConfiguration provides config,
                ) {
                    Ts3MobileTheme(darkTheme = dark) {
                        Box(Modifier.size(w.dp, h.dp).consumeWindowInsets(WindowInsets.navigationBars)) {
                            val telemetry =
                                if (quiet && !tx) {
                                    SpeakerTelemetryState()
                                } else {
                                    SpeakerTelemetryState(
                                        if (tx) CarVoiceActivityKind.LIVE_TX else CarVoiceActivityKind.LIVE_RX,
                                        if (tx) "Monet（我）" else speaker,
                                        now - 4000,
                                        "Alex · Lead",
                                        now - 28000,
                                        otherSpeakers = if (tx) 0 else otherSpeakers,
                                    )
                                }
                            CarModeScreen(
                                state.copy(isTransmitting = tx, audioRouting = state.audioRouting.copy(safetyMuted = safetyMuted)),
                                telemetry,
                                onBack = {},
                                onPlaybackMutedChange = {},
                                onAudioRouteSelected = {},
                                onMicrophoneModeChanged = {},
                                onPushToTalkChanged = { events += it },
                                onJoinChannel = { _, _ -> },
                            )
                        }
                    }
                }
            }
        }
    }

    @Test fun landscapeSwapsWithoutScrollingAndRotationReleasesAndRetainsSide() {
        render("zh-CN", 812, 375)
        rule.onNode(hasScrollAction()).assertDoesNotExist()
        assertLayout(onLeft = false)
        fits("点按说话")
        save("landscape")
        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.onNodeWithTag("car_swap").performClick()
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        assertLayout(onLeft = true)
        rule.onNodeWithTag("car_ptt_pad").performClick()
        rule.runOnIdle {
            dark = true
            tx = true
        }
        fits("点按结束")
        save("night")
        assertSpeakerCentered()
        rule.runOnIdle { wide = false }
        rule.onNodeWithTag("car_swap").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(listOf(true, false, true, false), events)
            tx = false
            dark = false
        }
        fits("点按说话")
        save("portrait")
        rule.runOnIdle { wide = true }
        assertLayout(onLeft = true)
        rule.runOnIdle { assertEquals(4, events.size) }
    }

    @Test fun narrowLandscapeKeepsLargeEnglishTalkControlsVisible() {
        render("en", 568, 320, 1.8f)
        assertTouchTargets(568)
        assertLayout(onLeft = false)
        save("large-en")
        fits("Tap to talk")
        rule.onNodeWithTag("car_ptt_pad").performClick()
        fits("Opening microphone…")
        fits("Tap to cancel")
        rule.onNodeWithTag("car_swap").performClick()
        assertLayout(onLeft = true)
        rule.runOnIdle { tx = true }
        fits("Tap to stop")
    }

    @Test fun narrowPortraitRetainsTheChannelNumberAndWholeTalkAction() {
        wide = false
        render("zh-CN", 568, 320, 1.3f)
        assertTouchTargets(320)
        save("narrow-zh")
        assertSpeakerCentered()
        fits("点按说话")
        fits(" · 1")
        rule.onNode(hasScrollAction()).assertDoesNotExist()
    }

    @Test fun shortSpeakerAndAdditionalCountAreCenteredTogetherWithoutClippingTheCount() {
        speaker = "K7"
        render("zh-CN", 812, 375)
        fits("K7")
        save("short-id")
        assertSpeakerCentered()
        rule.runOnIdle { otherSpeakers = 2 }
        save("multi")
        assertSpeakerCentered("+2")
        rule.runOnIdle { speaker = "A long speaker name that cannot fit in the available space" }
        fits("+2")
        assertSpeakerCentered("+2")
    }

    private fun assertSpeakerCentered(count: String? = null) {
        val card = rule.onNodeWithTag("car_current_tx_card").fetchSemanticsNode().boundsInRoot
        val name = rule.onNodeWithTag("car_speaker").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val end =
            if (count == null) {
                name.right
            } else {
                val badge = rule.onNodeWithText(count).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(name.right < badge.left && badge.right <= card.right)
                badge.right
            }
        assertEquals(card.center.x, (name.left + end) / 2, 1f)
    }

    @Test fun wholePadWorksOutsideTheSymbolAndTurnsRedOnlyAfterConfirmation() {
        quiet = true
        render("zh-CN", 812, 375)
        val pad = rule.onNodeWithTag("car_ptt_pad")
        val original = pad.fetchSemanticsNode().boundsInRoot
        fits("频道空闲")
        assertSpeakerCentered()
        save("standby")
        assertFalse(hasRedPad())
        pad.performTouchInput { click(Offset(width * 0.1f, centerY)) }
        fits("正在开麦")
        fits("点按取消")
        assertEquals(original, pad.fetchSemanticsNode().boundsInRoot)
        assertFalse(hasRedPad())
        save("preparing")
        rule.runOnIdle { tx = true }
        fits("点按结束")
        assertTrue(hasRedPad())
        assertEquals(original, pad.fetchSemanticsNode().boundsInRoot)
        pad.performTouchInput { click(Offset(width * 0.9f, centerY)) }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun nightOutputWarningKeepsChannelAndTalkControlsInPlace() {
        dark = true
        render("zh-CN", 640, 320)
        assertTouchTargets(640)
        val pad = rule.onNodeWithTag("car_ptt_pad").fetchSemanticsNode().boundsInRoot
        val channel = rule.onNodeWithTag("car_channel_switcher").fetchSemanticsNode().boundsInRoot
        fits("Highway Convoy")
        fits("正在说话")
        assertSpeakerCentered()
        save("night-listening")
        rule.runOnIdle { safetyMuted = true }
        fits("收听已暂停")
        fits("请检查设备")
        assertSpeakerCentered()
        fits("选择收听设备")
        rule.onNodeWithTag("car_last_tx_card").assertDoesNotExist()
        assertEquals(pad, rule.onNodeWithTag("car_ptt_pad").fetchSemanticsNode().boundsInRoot)
        assertEquals(channel, rule.onNodeWithTag("car_channel_switcher").fetchSemanticsNode().boundsInRoot)
        save("night-paused")
    }

    private fun hasRedPad(): Boolean {
        // Sample the pad away from the symbol, text, edges and ripple origin.
        val pixels = rule.onNodeWithTag("car_ptt_pad").captureToImage().toPixelMap()
        val color = pixels[pixels.width / 2, pixels.height / 10]
        return color.red - maxOf(color.green, color.blue) > 0.3f
    }

    private fun assertTouchTargets(widthDp: Int) {
        val pixelsPerDp = rule.onNodeWithTag("car_screen").fetchSemanticsNode().boundsInRoot.width / widthDp
        val tags = listOf("car_mode_back", "car_bluetooth_toggle", "car_trigger", "car_playback_mute")
        for (tag in if (wide) tags + "car_swap" else tags) {
            val bounds = rule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$tag has bounds $bounds at $pixelsPerDp px/dp", minOf(bounds.width, bounds.height) >= 48 * pixelsPerDp - 1)
        }
        val channel = rule.onNodeWithTag("car_channel_switcher").fetchSemanticsNode().boundsInRoot
        assertEquals(56 * pixelsPerDp, channel.height, 1f)
    }

    private fun fits(text: String) {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertFalse(text, layout.didOverflowHeight)
        assertTrue(text, (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
    }

    private fun assertLayout(onLeft: Boolean) {
        val pad = rule.onNodeWithTag("car_ptt_pad").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val channel = rule.onNodeWithTag("car_channel_switcher").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val card = rule.onNodeWithTag("car_current_tx_card").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(if (onLeft) pad.right <= channel.left else pad.left >= channel.right)
        assertEquals(channel.top, pad.top, 1f)
        assertEquals(card.bottom, pad.bottom, 1f)
        assertEquals(0.52f, pad.width / (pad.width + channel.width), 0.003f)
        assertTrue(pad.height > channel.height * 2)
    }

    private fun save(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureCarReview") != "true") return
        val target = File(rule.activity.filesDir, "car-review").apply { mkdirs() }
        File(target, "$name.png").outputStream().use {
            check(rule.onNodeWithTag("car_screen").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
