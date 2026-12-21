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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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
                    Ts3MobileTheme(darkTheme = tx) {
                        Box(Modifier.size(w.dp, h.dp).consumeWindowInsets(WindowInsets.navigationBars)) {
                            CarModeScreen(
                                state.copy(isTransmitting = tx),
                                SpeakerTelemetryState(
                                    if (tx) CarVoiceActivityKind.LIVE_TX else CarVoiceActivityKind.LIVE_RX,
                                    if (tx) "Monet（我）" else "Kadon · Car 2",
                                    now - 4000,
                                    "Alex · Lead",
                                    now - 28000,
                                ),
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
        rule.runOnIdle { tx = true }
        fits("点按结束")
        save("night")
        rule.runOnIdle { wide = false }
        rule.onNodeWithTag("car_swap").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(listOf(true, false, true, false), events)
            tx = false
        }
        fits("点按说话")
        save("portrait")
        rule.runOnIdle { wide = true }
        assertLayout(onLeft = true)
        rule.runOnIdle { assertEquals(4, events.size) }
    }

    @Test fun narrowLandscapeKeepsLargeEnglishTalkControlsVisible() {
        render("en", 568, 320, 1.8f)
        assertLayout(onLeft = false)
        save("large-en")
        fits("Tap to talk")
        rule.onNodeWithTag("car_swap").performClick()
        assertLayout(onLeft = true)
        rule.runOnIdle { tx = true }
        fits("Tap to stop")
    }

    @Test fun narrowPortraitRetainsTheChannelNumberAndWholeTalkAction() {
        wide = false
        render("zh-CN", 568, 320, 1.3f)
        save("narrow-zh")
        fits("点按说话")
        fits(" · 1")
        rule.onNode(hasScrollAction()).assertDoesNotExist()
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
