package io.github.ts3mobile.app.ui

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.sin

private val WAVE_PHASES = doubleArrayOf(0.0, 1.65, 3.25, 4.7)
private val WAVE_SPEEDS = doubleArrayOf(6.8, 9.2, 5.9, 8.1)
private val STATIC_WAVE_HEIGHTS = floatArrayOf(0.42f, 0.90f, 0.64f, 0.46f)
private const val WAVE_FRAME_INTERVAL_MS = 24L

internal fun speakingWaveBarHeights(
    elapsedMs: Long,
    animated: Boolean,
): FloatArray {
    if (!animated) return STATIC_WAVE_HEIGHTS.copyOf()
    val t = (elapsedMs.coerceAtLeast(0L) % 60_000L) / 1000.0
    return FloatArray(WAVE_PHASES.size) { index ->
        val phase = WAVE_PHASES[index]
        val speed = WAVE_SPEEDS[index]
        val primary = sin(t * speed + phase)
        val harmonic = sin(t * speed * 1.7 + phase * 0.6)
        val normalized = ((primary * 0.72 + harmonic * 0.28) * 0.5 + 0.5).toFloat()
        (0.14f + normalized * 0.84f).coerceIn(0.14f, 0.98f)
    }
}

/**
 * Shared animated equalizer-bar drawable for live speaking indicators across
 * Compose lists and View-based floating PTT overlays.
 */
internal class SpeakingWaveDrawable(
    initialColor: Int = android.graphics.Color.WHITE,
) : Drawable(), Animatable {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
    private var running = false
    private var frameScheduled = false
    private var startUptimeMs = 0L

    private val frameTick =
        object : Runnable {
            override fun run() {
                frameScheduled = false
                if (!running || !isVisible || !ValueAnimator.areAnimatorsEnabled()) return
                invalidateSelf()
                scheduleNextFrame()
            }
        }

    private fun scheduleNextFrame() {
        if (frameScheduled || !running || !isVisible || !ValueAnimator.areAnimatorsEnabled()) return
        frameScheduled = true
        scheduleSelf(frameTick, SystemClock.uptimeMillis() + WAVE_FRAME_INTERVAL_MS)
    }

    private fun cancelScheduledFrame() {
        frameScheduled = false
        unscheduleSelf(frameTick)
    }

    fun setTintColor(color: Int) {
        if (paint.color == color) return
        paint.color = color
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val width = b.width().toFloat()
        val height = b.height().toFloat()
        val stroke = (width * 0.15f).coerceAtLeast(1.8f)
        paint.strokeWidth = stroke
        val padX = stroke * 0.9f
        val usableWidth = (width - padX * 2f).coerceAtLeast(stroke)
        val usableHeight = (height - stroke * 1.15f).coerceAtLeast(stroke)
        val centerY = b.exactCenterY()
        val animated = running && ValueAnimator.areAnimatorsEnabled()
        val elapsedMs = if (animated) SystemClock.uptimeMillis() - startUptimeMs else 0L
        val heights = speakingWaveBarHeights(elapsedMs, animated)
        val step = usableWidth / (heights.size - 1)
        for (index in heights.indices) {
            val x = b.left + padX + step * index
            val halfBar = (usableHeight * heights[index]) / 2f
            canvas.drawLine(x, centerY - halfBar, x, centerY + halfBar, paint)
        }
        if (animated && isVisible) {
            scheduleNextFrame()
        }
    }

    override fun start() {
        if (running) {
            scheduleNextFrame()
            return
        }
        running = true
        startUptimeMs = SystemClock.uptimeMillis()
        cancelScheduledFrame()
        scheduleNextFrame()
        invalidateSelf()
    }

    override fun stop() {
        if (!running) return
        running = false
        cancelScheduledFrame()
        invalidateSelf()
    }

    override fun isRunning(): Boolean = running

    override fun setVisible(
        visible: Boolean,
        restart: Boolean,
    ): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) {
            cancelScheduledFrame()
        } else if (running && ValueAnimator.areAnimatorsEnabled()) {
            if (restart) startUptimeMs = SystemClock.uptimeMillis()
            cancelScheduledFrame()
            scheduleNextFrame()
        }
        return changed
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

@Composable
internal fun SpeakingWaveIcon(
    contentDescription: String?,
    tint: Color,
    modifier: Modifier = Modifier,
    animated: Boolean = true,
) {
    val runAnimation = animated && !io.github.ts3mobile.app.appearance.LocalStage.current.reduceMotion
    val tintArgb = tint.toArgb()
    Box(
        modifier =
            modifier.semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { context ->
                ImageView(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(SpeakingWaveDrawable(tintArgb))
                }
            },
            update = { imageView ->
                val drawable =
                    (imageView.drawable as? SpeakingWaveDrawable)
                        ?: SpeakingWaveDrawable(tintArgb).also { imageView.setImageDrawable(it) }
                drawable.setTintColor(tintArgb)
                if (runAnimation) {
                    if (!drawable.isRunning) drawable.start()
                } else {
                    if (drawable.isRunning) drawable.stop()
                }
            },
            onRelease = { imageView ->
                (imageView.drawable as? Animatable)?.stop()
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
