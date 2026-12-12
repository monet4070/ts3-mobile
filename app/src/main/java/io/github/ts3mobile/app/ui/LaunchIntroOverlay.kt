package io.github.ts3mobile.app.ui

import android.animation.ValueAnimator
import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal object SplashExitTiming {
    const val TARGET_STROKE_MS = 480L
    const val SETTLE_HOLD_MS = 160L
    const val FALLBACK_HOLD_MS = 280L
    const val EXIT_FADE_MS = 240L
    const val MAX_WAIT_SAFETY_MS = 900L

    fun computeHoldDelayMs(
        elapsedSinceIconStartMs: Long?,
        animationDurationMs: Long?,
    ): Long {
        if (elapsedSinceIconStartMs == null || elapsedSinceIconStartMs < 0L) {
            return FALLBACK_HOLD_MS
        }
        val targetDuration =
            animationDurationMs?.takeIf { it > 0L }?.coerceAtMost(700L) ?: TARGET_STROKE_MS
        val maxWait = targetDuration + SETTLE_HOLD_MS
        return (maxWait - elapsedSinceIconStartMs).coerceIn(0L, maxWait)
    }
}

internal object ColdLaunchIntroGate {
    private val playedInProcess = AtomicBoolean(false)

    fun tryAcquire(
        isFreshCreation: Boolean,
        isLauncherIntent: Boolean,
        hasDirectEntryTarget: Boolean,
        reduceMotion: Boolean,
        animatorsEnabled: Boolean,
    ): Boolean {
        if (!shouldPlay(isFreshCreation, isLauncherIntent, hasDirectEntryTarget, reduceMotion, animatorsEnabled)) {
            return false
        }
        return playedInProcess.compareAndSet(false, true)
    }

    internal fun shouldPlay(
        isFreshCreation: Boolean,
        isLauncherIntent: Boolean,
        hasDirectEntryTarget: Boolean,
        reduceMotion: Boolean,
        animatorsEnabled: Boolean,
    ): Boolean = isFreshCreation && isLauncherIntent && !hasDirectEntryTarget && !reduceMotion && animatorsEnabled

    internal fun isLauncherEntry(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
}

internal const val LAUNCH_INTRO_OVERLAY_TAG = "launch_intro_overlay"

private val SplashCanvasTop = Color(0xFF1B212A)
private val SplashCanvasMid = Color(0xFF19191E)
private val SplashCanvasBottom = Color(0xFF161514)
private val SplashStrokeColor = Color(0xFFD8653D)
private val SplashGlowColor = Color(0xFFDF7048)

@Composable
internal fun LaunchIntroOverlay(
    visible: Boolean,
    onRevealStart: () -> Unit = {},
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    val reduceMotion = LocalStage.current.reduceMotion
    val animatorsEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val strokeProgress = remember { Animatable(0f) }
    val glowAlpha = remember { Animatable(0f) }
    val glowScale = remember { Animatable(0.6f) }
    val brandAlpha = remember { Animatable(0f) }
    val brandOffsetY = remember { Animatable(8f) }
    val contentExitAlpha = remember { Animatable(1f) }
    val contentExitOffsetY = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(visible, reduceMotion, animatorsEnabled) {
        if (reduceMotion || !animatorsEnabled) {
            onRevealStart()
            onFinished()
            return@LaunchedEffect
        }
        val strokeEasing = CubicBezierEasing(0.35f, 0f, 0.2f, 1f)
        val settleEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

        launch {
            strokeProgress.animateTo(1f, animationSpec = tween(durationMillis = 460, easing = strokeEasing))
        }
        launch {
            delay(180)
            launch {
                glowAlpha.animateTo(0.85f, animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing))
                glowAlpha.animateTo(0.42f, animationSpec = tween(durationMillis = 130))
            }
            glowScale.animateTo(1.06f, animationSpec = tween(durationMillis = 280, easing = settleEasing))
        }
        launch {
            delay(200)
            launch {
                brandAlpha.animateTo(1f, animationSpec = tween(durationMillis = 220, easing = settleEasing))
            }
            brandOffsetY.animateTo(0f, animationSpec = tween(durationMillis = 220, easing = settleEasing))
        }

        delay(600)
        onRevealStart()
        launch {
            contentExitAlpha.animateTo(0f, animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
        }
        launch {
            contentExitOffsetY.animateTo(-22f, animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
        }
        overlayAlpha.animateTo(0f, animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing))
        onFinished()
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(LAUNCH_INTRO_OVERLAY_TAG)
                // The form is already mounted underneath the legacy splash during its fade.
                .pointerInput(Unit) { detectTapGestures {} }
                .graphicsLayer { alpha = overlayAlpha.value }
                .background(
                    Brush.verticalGradient(
                        0f to SplashCanvasTop,
                        0.55f to SplashCanvasMid,
                        1f to SplashCanvasBottom,
                    ),
                ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier =
                Modifier.graphicsLayer {
                    alpha = contentExitAlpha.value
                    translationY = contentExitOffsetY.value * density
                },
        ) {
            Box(
                modifier = Modifier.size(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (glowAlpha.value > 0.005f) {
                        val radius = size.minDimension * 0.52f * glowScale.value
                        drawCircle(
                            brush =
                                Brush.radialGradient(
                                    0f to SplashGlowColor.copy(alpha = 0.34f * glowAlpha.value),
                                    0.65f to SplashGlowColor.copy(alpha = 0.08f * glowAlpha.value),
                                    1f to Color.Transparent,
                                    center = center,
                                    radius = radius,
                                ),
                            radius = radius,
                            center = center,
                        )
                    }
                }
                HeadphonesStrokeMark(
                    progress = strokeProgress.value,
                    color = SplashStrokeColor,
                    modifier = Modifier.size(64.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = StageInk,
                modifier =
                    Modifier.graphicsLayer {
                        alpha = brandAlpha.value
                        translationY = brandOffsetY.value * density
                    },
            )
        }
    }
}

@Composable
private fun HeadphonesStrokeMark(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val fullPath = remember { Path() }
    val segmentPath = remember { Path() }
    val measure = remember { PathMeasure() }

    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f

        fullPath.reset()
        // Lucide 0.468.0 headphones geometry (matching drawable/ic_app.xml)
        // Left ear cup -> headband arch -> right ear cup drawn continuously.
        fullPath.moveTo(3f * sx, 14f * sy)
        fullPath.lineTo(6f * sx, 14f * sy)
        fullPath.cubicTo(7.1f * sx, 14f * sy, 8f * sx, 14.9f * sy, 8f * sx, 16f * sy)
        fullPath.lineTo(8f * sx, 19f * sy)
        fullPath.cubicTo(8f * sx, 20.1f * sy, 7.1f * sx, 21f * sy, 6f * sx, 21f * sy)
        fullPath.lineTo(5f * sx, 21f * sy)
        fullPath.cubicTo(3.9f * sx, 21f * sy, 3f * sx, 20.1f * sy, 3f * sx, 19f * sy)
        fullPath.lineTo(3f * sx, 12f * sy)
        fullPath.cubicTo(3f * sx, 7.03f * sy, 7.03f * sx, 3f * sy, 12f * sx, 3f * sy)
        fullPath.cubicTo(16.97f * sx, 3f * sy, 21f * sx, 7.03f * sy, 21f * sx, 12f * sy)
        fullPath.lineTo(21f * sx, 19f * sy)
        fullPath.cubicTo(21f * sx, 20.1f * sy, 20.1f * sx, 21f * sy, 19f * sx, 21f * sy)
        fullPath.lineTo(18f * sx, 21f * sy)
        fullPath.cubicTo(16.9f * sx, 21f * sy, 16f * sx, 20.1f * sy, 16f * sx, 19f * sy)
        fullPath.lineTo(16f * sx, 16f * sy)
        fullPath.cubicTo(16f * sx, 14.9f * sy, 16.9f * sx, 14f * sy, 18f * sx, 14f * sy)
        fullPath.lineTo(21f * sx, 14f * sy)

        measure.setPath(fullPath, forceClosed = false)
        segmentPath.reset()
        val clamped = progress.coerceIn(0f, 1f)
        if (clamped > 0f) {
            measure.getSegment(0f, measure.length * clamped, segmentPath, startWithMoveTo = true)
            drawPath(
                path = segmentPath,
                color = color,
                style =
                    Stroke(
                        width = 1.75f * sx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
            )
            // Subtle warm halo at the moving drawing tip while sketching
            if (clamped < 0.98f) {
                val tip = measure.getPosition(measure.length * clamped)
                if (tip != Offset.Unspecified) {
                    drawCircle(
                        color = SplashGlowColor.copy(alpha = 0.55f),
                        radius = 2.6f * sx,
                        center = tip,
                    )
                }
            }
        }
    }
}
