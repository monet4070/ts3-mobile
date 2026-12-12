package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun StagePillVolumeBar(
    peerKey: String,
    nickname: String,
    muted: Boolean,
    volumePercent: Int,
    onMutedToggle: () -> Unit,
    onVolumeChanged: (Int) -> Unit,
) {
    val currentOnVolumeChanged by rememberUpdatedState(onVolumeChanged)
    var dragFraction by remember(peerKey) { mutableStateOf<Float?>(null) }
    val activeFraction = dragFraction ?: (volumePercent / 200f).coerceIn(0f, 1f)
    val displayPercent = dragFraction?.let { (it * 200f).roundToInt().coerceIn(0, 200) } ?: volumePercent
    val muteDescription =
        stringResource(
            if (muted) R.string.action_unmute_participant else R.string.action_mute_participant,
            nickname,
        )
    val volumeDescription = stringResource(R.string.action_adjust_volume, nickname)
    val fillBrush = remember { Brush.horizontalGradient(listOf(Color(0xFFD96B43), StageAccent)) }
    val mutedFillColor = remember { Color.White.copy(alpha = 0.22f) }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = StageMenuBackground,
        contentColor = StageInk,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onMutedToggle),
                shape = RoundedCornerShape(10.dp),
                color = if (muted) StageMutedRed.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.11f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AppIcon(
                        icon = if (muted) UiIcon.VolumeOff else UiIcon.Volume,
                        contentDescription = muteDescription,
                        modifier = Modifier.size(18.dp),
                        tint = if (muted) StageMutedRed else StageInk,
                    )
                }
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .drawBehind {
                            if (activeFraction > 0f) {
                                val width = size.width * activeFraction
                                val radius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                                if (muted) {
                                    drawRoundRect(
                                        color = mutedFillColor,
                                        size = Size(width, size.height),
                                        cornerRadius = radius,
                                    )
                                } else {
                                    drawRoundRect(
                                        brush = fillBrush,
                                        size = Size(width, size.height),
                                        cornerRadius = radius,
                                    )
                                }
                            }
                        }
                        .semantics {
                            contentDescription = volumeDescription
                            setProgress { target ->
                                currentOnVolumeChanged(target.roundToInt().coerceIn(0, 200))
                                true
                            }
                        }
                        .pointerInput(peerKey) {
                            var lastTapTime = 0L
                            var lastTapX = 0f
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val width = size.width.toFloat()
                                if (width <= 0f) return@awaitEachGesture
                                val pointerId = down.id
                                val startX = down.position.x
                                val doubleTapWindow = viewConfiguration.doubleTapTimeoutMillis
                                val tapSlop = viewConfiguration.touchSlop
                                val doubleTapCandidate =
                                    down.uptimeMillis - lastTapTime <= doubleTapWindow &&
                                        abs(startX - lastTapX) <= tapSlop * 2f
                                var moved = false
                                var lastEmitted = -1

                                fun emitAt(x: Float) {
                                    val fraction = (x / width).coerceIn(0f, 1f)
                                    dragFraction = fraction
                                    val percent = (fraction * 200f).roundToInt().coerceIn(0, 200)
                                    if (percent != lastEmitted) {
                                        lastEmitted = percent
                                        currentOnVolumeChanged(percent)
                                    }
                                }

                                if (!doubleTapCandidate) {
                                    emitAt(startX)
                                }
                                down.consume()
                                var upTime = down.uptimeMillis
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) {
                                        upTime = change.uptimeMillis
                                        change.consume()
                                        break
                                    }
                                    if (!moved && abs(change.position.x - startX) > tapSlop * 0.5f) {
                                        moved = true
                                    }
                                    if (moved || !doubleTapCandidate) {
                                        emitAt(change.position.x)
                                    }
                                    change.consume()
                                }
                                dragFraction = null
                                if (!moved && doubleTapCandidate) {
                                    lastTapTime = 0L
                                    currentOnVolumeChanged(100)
                                } else if (!moved) {
                                    lastTapTime = upTime
                                    lastTapX = startX
                                } else {
                                    lastTapTime = 0L
                                }
                            }
                        },
            ) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .width(1.5.dp)
                            .height(16.dp)
                            .background(Color.White.copy(alpha = 0.32f), RoundedCornerShape(1.dp)),
                )
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = nickname,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "$displayPercent%",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
