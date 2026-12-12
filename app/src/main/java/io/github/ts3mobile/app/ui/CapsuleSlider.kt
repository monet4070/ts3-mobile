package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Refined capsule-track slider with a circular ringed knob that matches the app's
 * warm pill-card visual language instead of the stock Material 3 vertical-bar thumb.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CapsuleSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    trackHeight: Dp = 8.dp,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.outlineVariant,
    customTrack: (@Composable () -> Unit)? = null,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = {
            CapsuleSliderThumb(
                enabled = enabled,
                accentColor = activeColor,
            )
        },
        track = { sliderState ->
            if (customTrack != null) {
                customTrack()
            } else {
                CapsuleSliderTrack(
                    sliderState = sliderState,
                    enabled = enabled,
                    trackHeight = trackHeight,
                    activeColor = activeColor,
                    inactiveColor = inactiveColor,
                )
            }
        },
    )
}

@Composable
internal fun CapsuleSliderThumb(
    enabled: Boolean = true,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val alpha = if (enabled) 1f else 0.45f
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.size(22.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(2.5.dp, accentColor.copy(alpha = alpha)),
            shadowElevation = if (enabled) 2.dp else 0.dp,
        ) {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CapsuleSliderTrack(
    sliderState: SliderState,
    enabled: Boolean,
    trackHeight: Dp,
    activeColor: Color,
    inactiveColor: Color,
) {
    val span = (sliderState.valueRange.endInclusive - sliderState.valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((sliderState.value - sliderState.valueRange.start) / span).coerceIn(0f, 1f)
    val fillAlpha = if (enabled) 1f else 0.4f
    Canvas(Modifier.fillMaxWidth().height(trackHeight)) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(
            color = inactiveColor.copy(alpha = if (enabled) 0.9f else 0.45f),
            cornerRadius = radius,
        )
        if (fraction > 0f) {
            val width = size.width * fraction
            val startX = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            drawRoundRect(
                color = activeColor.copy(alpha = fillAlpha),
                topLeft = Offset(startX, 0f),
                size = Size(width, size.height),
                cornerRadius = radius,
            )
        }
    }
}
