package io.github.ts3mobile.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.github.ts3mobile.app.ui.theme.tailSyncColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarModeColorsTest {
    @Test fun talkAndStatusColorsFollowTheWarmSessionTheme() {
        for (dark in listOf(false, true)) {
            val scheme = tailSyncColors(dark)
            val idle = scheme.carPadColors(enabled = true, confirmed = false, preparing = false)
            assertEquals(scheme.primaryContainer, idle.edge)
            assertEquals(scheme.onSurface, idle.ink)
            readable(scheme.onTertiaryContainer, scheme.tertiaryContainer)
            readable(scheme.onSurface, scheme.tertiaryContainer)
            readable(scheme.onSurfaceVariant, scheme.surface)
            for (signal in listOf(scheme.carSpeaking, scheme.error)) {
                readable(signal, signal.copy(alpha = 0.1f).compositeOver(scheme.surface))
            }
        }
    }

    @Test fun padLabelContrastsAtBothEndsOfEachGradientAndOnlyLiveTransmissionIsRed() {
        for (dark in listOf(false, true)) {
            val scheme = tailSyncColors(dark)
            val idle = scheme.carPadColors(enabled = true, confirmed = false, preparing = false)
            val opening = scheme.carPadColors(enabled = true, confirmed = false, preparing = true)
            val blocked = scheme.carPadColors(enabled = false, confirmed = false, preparing = false)
            val live = scheme.carPadColors(enabled = true, confirmed = true, preparing = false)
            for (pad in listOf(idle, opening, blocked, live)) {
                for (background in listOf(pad.edge, pad.highlight)) {
                    readable(pad.ink, background)
                    val red = background.red > maxOf(background.green, background.blue) + 0.3f
                    assertTrue("Unexpected transmission color $background", red == (pad === live))
                }
            }
        }
    }

    private fun readable(
        text: Color,
        surface: Color,
    ) {
        val a = text.luminance()
        val b = surface.luminance()
        val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("Contrast $contrast for $text on $surface", contrast >= 4.5f)
    }
}
