package io.github.ts3mobile.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import io.github.ts3mobile.app.appearance.LocalStage

private const val RevealDurationMs = 320
private val Settle = CubicBezierEasing(.22f, 1f, .36f, 1f)

@Composable
internal fun connectionMotionEnabled(): Boolean = !LocalStage.current.reduceMotion && ValueAnimator.areAnimatorsEnabled()

/** The launch overlay owns the start signal. Changing connection phase never restarts this timeline. */
@Composable
internal fun rememberConnectionReveal(ready: Boolean): ConnectionReveal {
    val enabled = connectionMotionEnabled()
    val progress = remember { Animatable(if (enabled && !ready) 0f else 1f) }
    LaunchedEffect(ready, enabled) {
        if (!enabled) {
            progress.snapTo(1f)
        } else if (ready && progress.value < 1f) {
            progress.animateTo(1f, tween(RevealDurationMs, easing = LinearEasing))
        }
    }
    return remember(progress) { ConnectionReveal { progress.value } }
}

internal class ConnectionReveal(private val progress: () -> Float) {
    private fun fraction(
        delay: Int,
        duration: Int,
    ) = Settle.transform(((progress() * RevealDurationMs - delay) / duration).coerceIn(0f, 1f))

    val artwork =
        Modifier.graphicsLayer {
            val amount = fraction(0, 280)
            scaleX = 1f + .06f * (1f - amount)
            scaleY = scaleX
            alpha = .55f + .45f * amount
        }
    val heading = Modifier.section(30, 220, 6f)
    val fields = Modifier.section(35, 220)
    val action = Modifier.section(80, 210)
    val servers = Modifier.section(120, 200)

    private fun Modifier.section(
        delay: Int,
        duration: Int,
        offset: Float = 8f,
    ) = graphicsLayer {
        val amount = fraction(delay, duration)
        alpha = amount
        translationY = (1f - amount) * offset * density
    }
}

/** Animate only the incoming sheet. Never retain a second clickable form or a previous voice session. */
@Composable
internal fun Modifier.sessionArrival(inSession: Boolean): Modifier {
    val enabled = connectionMotionEnabled()
    val progress = remember { Animatable(if (inSession) 1f else 0f) }
    LaunchedEffect(inSession, enabled) {
        when {
            !inSession -> progress.snapTo(0f)
            !enabled -> progress.snapTo(1f)
            progress.value < 1f -> progress.animateTo(1f, tween(155, easing = Settle))
        }
    }
    val arriving = remember { derivedStateOf { progress.value < 1f } }
    if (!enabled || !inSession || !arriving.value) return this
    return graphicsLayer {
        alpha = .65f + .35f * progress.value
        translationY = 6f * density * (1f - progress.value)
    }
}
