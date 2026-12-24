package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

@Composable
internal fun CarPttSymbol(
    modifier: Modifier,
    enabled: Boolean,
    confirmed: Boolean,
    preparing: Boolean,
    compact: Boolean,
    ink: Color,
) {
    if (!enabled) {
        AppIcon(UiIcon.MicOff, null, modifier, ink)
        return
    }
    val colors = MaterialTheme.colorScheme
    val accent = if (confirmed) ink else colors.primary
    val face = if (confirmed) ink.copy(alpha = 0.14f) else colors.primary
    val symbol = if (confirmed) ink else colors.onPrimary
    Box(
        modifier.drawWithCache {
            val radius = size.minDimension * if (compact) 0.44f else 0.39f
            val fill = Brush.verticalGradient(listOf(lerp(face, Color.White, 0.1f), face))
            onDrawBehind {
                drawCircle(accent.copy(alpha = 0.09f), radius * 1.15f)
                if (!compact && !confirmed && !preparing) {
                    // A quiet echo of the orbit on the session page. The entire pad is one button.
                    rotate(-16f) {
                        val axis = Offset(radius * 1.95f, radius * 0.5f)
                        drawOval(
                            accent.copy(alpha = 0.3f),
                            topLeft = center - axis,
                            size = Size(axis.x * 2, axis.y * 2),
                            style = Stroke(1.2.dp.toPx()),
                        )
                        drawCircle(accent.copy(alpha = 0.78f), radius * 0.052f, center + Offset(axis.x, 0f))
                    }
                }
                drawCircle(fill, radius)
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (confirmed) {
            Box(Modifier.fillMaxSize(0.28f).background(symbol, RoundedCornerShape(22)))
        } else {
            AppIcon(if (preparing) UiIcon.Refresh else UiIcon.Mic, null, Modifier.fillMaxSize(0.4f), symbol)
        }
    }
}
