package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import io.github.ts3mobile.app.ui.theme.tailSyncColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CarModeThemeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun carModeFollowsTheSessionPaletteAndKeepsSpeechStatusBelowTheId() {
        val state = UiFixture(connected = true).state.value
        var night by mutableStateOf(false)
        rule.setContent {
            Ts3MobileTheme(darkTheme = night) {
                CarModeScreen(
                    state = state,
                    telemetry = SpeakerTelemetryState(CarVoiceActivityKind.LIVE_RX, "K7"),
                    onBack = {},
                    onPlaybackMutedChange = {},
                    onAudioRouteSelected = {},
                    onMicrophoneModeChanged = {},
                    onPushToTalkChanged = {},
                    onJoinChannel = { _, _ -> },
                )
            }
        }
        for (dark in listOf(false, true)) {
            rule.runOnIdle { night = dark }
            val surface = tailSyncColors(dark).surface.toArgb()
            for (tag in listOf("car_channel_switcher", "car_current_tx_card")) {
                // The side inset is clear of text, icons and horizontal rules.
                val pixels = rule.onNodeWithTag(tag).captureToImage().toPixelMap()
                assertEquals(tag, surface, pixels[2, pixels.height / 2].toArgb())
            }
            val id = rule.onNodeWithTag("car_speaker").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val status = rule.onNodeWithText(rule.activity.getString(R.string.car_mode_talking)).assertIsDisplayed()
            assertTrue(status.fetchSemanticsNode().boundsInRoot.top >= id.bottom)
        }
    }
}
