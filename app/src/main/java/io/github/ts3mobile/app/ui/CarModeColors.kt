package io.github.ts3mobile.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

// Reuse the session theme. Only speaking and confirmed transmission need distinct status colors.
internal val ColorScheme.carSpeaking: Color
    get() = if (surface.luminance() < 0.5f) Color(0xFF86D6B3) else Color(0xFF12684F)

internal data class CarPadColors(val edge: Color, val highlight: Color, val ink: Color)

internal fun ColorScheme.carPadColors(
    enabled: Boolean,
    confirmed: Boolean,
    preparing: Boolean,
): CarPadColors =
    when {
        !enabled -> CarPadColors(surfaceContainerHigh, surfaceContainerHigh, onSurfaceVariant)
        confirmed -> {
            val red = if (surface.luminance() < 0.5f) Color(0xFF9E2528) else error
            CarPadColors(red, lerp(red, Color.White, 0.08f), StageInk)
        }
        preparing -> CarPadColors(primaryContainer, primaryContainer, onPrimaryContainer)
        else -> CarPadColors(primaryContainer, lerp(primaryContainer, surface, 0.55f), onSurface)
    }
