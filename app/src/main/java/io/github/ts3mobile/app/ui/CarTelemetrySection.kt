package io.github.ts3mobile.app.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun carTxContainerColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFF9E2528)
    } else {
        Color(0xFFB2292D)
    }

@Composable
internal fun carTxContentColor(): Color = Color(0xFFFFFDF7)

@Composable
internal fun rememberCarTelemetryClockMs(
    telemetry: SpeakerTelemetryState,
    clockMs: () -> Long = SystemClock::elapsedRealtime,
): Long {
    var nowMs by remember { mutableLongStateOf(clockMs()) }
    LaunchedEffect(telemetry) {
        nowMs = clockMs()
    }
    val needsTicker = telemetry.kind != CarVoiceActivityKind.STANDBY || telemetry.lastEndedAtMs != null
    LaunchedEffect(telemetry.kind, telemetry.lastEndedAtMs, needsTicker) {
        if (!needsTicker) return@LaunchedEffect
        while (true) {
            val current = clockMs()
            nowMs = current
            val standbyMinutes =
                telemetry.kind == CarVoiceActivityKind.STANDBY &&
                    (telemetry.lastElapsedSeconds(current) ?: 0L) >= 60L
            delay(if (standbyMinutes) 15.seconds else 1.seconds)
        }
    }
    return nowMs
}

internal val AudioRoutingState.showsCarSafetyNotice: Boolean
    get() =
        safetyMuted &&
            when (error?.kind) {
                AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST, AudioRoutingErrorKind.DEVICE_DISCONNECTED -> true
                else -> false
            }

@Composable
internal fun CarTelemetrySection(
    telemetry: SpeakerTelemetryState,
    state: TeamSpeakServiceState,
    onOpenOutput: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val offline = state.status.phase != ConnectionPhase.CONNECTED
    val tx = !offline && telemetry.kind == CarVoiceActivityKind.LIVE_TX
    val safety = !offline && !tx && state.audioRouting.safetyMuted
    val rx = !offline && !safety && telemetry.kind == CarVoiceActivityKind.LIVE_RX
    val muted = state.playbackMuted && !tx
    val nowMs = rememberCarTelemetryClockMs(telemetry)
    val background =
        when {
            tx -> colors.errorContainer
            safety -> colors.tertiaryContainer
            rx -> colors.primaryContainer
            else -> colors.surfaceContainerHigh
        }
    val signal =
        when {
            tx -> colors.onErrorContainer
            safety -> colors.onTertiaryContainer
            rx -> colors.onPrimaryContainer
            else -> colors.onSurfaceVariant
        }
    val edge =
        when {
            tx -> colors.error
            safety -> colors.tertiary
            rx -> colors.primary
            else -> colors.outlineVariant
        }
    val status =
        when {
            offline -> R.string.status_reconnecting
            tx -> R.string.car_mode_live_tx
            safety -> R.string.car_mode_safety
            muted -> R.string.car_mode_muted
            rx -> R.string.car_mode_talking
            else -> R.string.car_mode_standby
        }
    val name =
        when {
            offline -> stringResource(R.string.car_mode_waiting)
            safety && state.audioRouting.error?.kind == AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST -> stringResource(R.string.car_mode_lost)
            safety -> stringResource(R.string.car_mode_check_output)
            else -> telemetry.currentSpeakerName ?: stringResource(R.string.car_mode_channel_clear)
        }
    val description = stringResource(R.string.car_mode_voice_status_content_desc)
    Surface(
        modifier.testTag("car_current_tx_card").semantics { contentDescription = description },
        shape = RoundedCornerShape(18.dp),
        color = background,
        contentColor = colors.onSurface,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 158.dp || maxWidth < 300.dp || LocalDensity.current.fontScale > 1.3f
            val historyMinimum = if (LocalDensity.current.fontScale > 1.3f) 175.dp else 116.dp
            val showHistory = !offline && telemetry.lastSpeakerName != null && maxHeight >= historyMinimum
            Box(Modifier.width(6.dp).fillMaxHeight().background(edge))
            Column(
                Modifier.fillMaxSize().padding(
                    start = if (compact) 16.dp else 23.dp,
                    end = if (compact) 10.dp else 18.dp,
                    top = if (compact) 8.dp else 15.dp,
                ),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    when {
                        offline -> AppIcon(UiIcon.Refresh, null, tint = signal)
                        tx -> AppIcon(UiIcon.Mic, null, tint = signal)
                        safety || muted -> AppIcon(UiIcon.VolumeOff, null, tint = signal)
                        rx -> SpeakingWaveIcon(null, signal, Modifier.size(20.dp))
                        else -> AppIcon(UiIcon.Headphones, null, tint = signal)
                    }
                    Text(
                        stringResource(status),
                        Modifier.weight(1f),
                        color = signal,
                        fontSize = if (compact) 13.sp else 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (tx || rx) {
                        Text(
                            formatCarTimer(telemetry.activeDurationSeconds(nowMs)),
                            color = signal,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = if (compact) 16.sp else 19.sp,
                            maxLines = 1,
                        )
                    }
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val large = if (compact) 28.sp else 36.sp
                    val font = if (name.length > 16) 23.sp else large
                    Text(
                        name,
                        Modifier.weight(1f, fill = false).testTag("car_speaker"),
                        fontSize = font,
                        lineHeight = font * 1.12f,
                        color = if (tx || rx || safety) colors.onSurface else colors.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rx && telemetry.otherSpeakers > 0) {
                        val others =
                            pluralStringResource(R.plurals.car_mode_more_speakers, telemetry.otherSpeakers, telemetry.otherSpeakers)
                        Text(
                            "+${telemetry.otherSpeakers}",
                            Modifier.semantics { contentDescription = others },
                            color = signal,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (safety && this@BoxWithConstraints.maxHeight >= 116.dp) {
                    HorizontalDivider(color = signal.copy(alpha = 0.2f))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("car_restore").clickable(onClick = onOpenOutput),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.car_mode_choose_output),
                            Modifier.weight(1f),
                            color = signal,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        AppIcon(UiIcon.ChevronRight, null, tint = signal)
                    }
                } else if (showHistory && !safety) {
                    LastSpeaker(telemetry, nowMs, compact)
                }
            }
        }
    }
}

@Composable
private fun LastSpeaker(
    telemetry: SpeakerTelemetryState,
    nowMs: Long,
    compact: Boolean,
) {
    val elapsed = telemetry.lastElapsedSeconds(nowMs) ?: return
    val ago =
        when {
            elapsed < 5 -> stringResource(R.string.car_mode_just_now)
            elapsed < 60 -> stringResource(R.string.car_mode_seconds_ago, elapsed.toInt())
            else -> stringResource(R.string.car_mode_minutes_ago, (elapsed / 60).toInt())
        }
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.onSurface.copy(alpha = 0.14f))
    Row(
        Modifier.fillMaxWidth().testTag("car_last_tx_card").padding(vertical = if (compact) 7.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.car_mode_last_tx), color = colors.onSurfaceVariant, fontSize = 14.sp, maxLines = 1)
        Text(
            telemetry.lastSpeakerName.orEmpty(),
            Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(ago, color = colors.onSurfaceVariant, fontSize = 14.sp, maxLines = 1)
    }
}
