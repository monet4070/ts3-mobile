package io.github.ts3mobile.app.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.RecoveryStep
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.recoveryStep
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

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

@Composable
internal fun CarTelemetrySection(
    telemetry: SpeakerTelemetryState,
    state: TeamSpeakServiceState,
    onOpenOutput: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val offline = state.status.phase != ConnectionPhase.CONNECTED
    val recovery = state.recoveryStep
    val tx = !offline && telemetry.kind == CarVoiceActivityKind.LIVE_TX
    val safety = !offline && !tx && state.audioRouting.safetyMuted
    val rx = !offline && !safety && telemetry.kind == CarVoiceActivityKind.LIVE_RX
    val muted = state.playbackMuted && !tx
    val nowMs = rememberCarTelemetryClockMs(telemetry)
    val signal =
        when {
            tx -> colors.error
            safety || offline -> colors.onTertiaryContainer
            rx && !muted -> colors.carSpeaking
            else -> colors.onSurfaceVariant
        }
    val status =
        when {
            offline -> R.string.status_reconnecting
            tx -> R.string.car_mode_live_tx
            safety -> R.string.car_mode_safety
            muted -> R.string.car_mode_muted
            rx -> R.string.car_mode_talking
            recovery == RecoveryStep.CHECKING -> R.string.recovery_checking
            recovery == RecoveryStep.DIFFERENT -> R.string.recovery_review_channel
            else -> R.string.car_mode_standby
        }
    val name =
        when {
            recovery == RecoveryStep.WAITING_FOR_NETWORK -> stringResource(R.string.car_mode_waiting)
            offline -> stringResource(R.string.car_mode_safety)
            safety && state.audioRouting.error?.kind == AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST -> stringResource(R.string.car_mode_lost)
            safety -> stringResource(R.string.car_mode_check_output)
            else -> telemetry.currentSpeakerName ?: stringResource(R.string.car_mode_channel_clear)
        }
    val warning = safety || offline
    val description = stringResource(R.string.car_mode_voice_status_content_desc)
    Surface(
        modifier.testTag("car_current_tx_card").semantics { contentDescription = description },
        shape = if (warning) CarPanelShape else RectangleShape,
        color = if (warning) colors.tertiaryContainer else colors.surface,
        contentColor = colors.onSurface,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val fontScale = LocalDensity.current.fontScale
            val compact = maxHeight < 158.dp * fontScale.coerceAtLeast(1f) || maxWidth < 300.dp || fontScale > 1.25f
            val historyMinimum = if (fontScale > 1.3f) 175.dp else 116.dp
            val showHistory = !offline && telemetry.lastSpeakerName != null && maxHeight >= historyMinimum
            val gap = if (compact) 5.dp else 12.dp
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                if (!warning) HorizontalDivider(color = colors.outlineVariant)
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
                ) {
                    CarSpeakerDisplay(
                        name = name,
                        others = if (rx) telemetry.otherSpeakers else 0,
                        signal = signal,
                        compact = compact,
                        speaker = rx || tx,
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    )
                    val statusStyle =
                        if (!compact && (rx || tx) && !muted) {
                            Modifier.background(signal.copy(alpha = 0.08f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp)
                        } else {
                            Modifier
                        }
                    Row(
                        statusStyle,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                    ) {
                        when {
                            offline -> AppIcon(UiIcon.Refresh, null, tint = signal)
                            tx -> AppIcon(UiIcon.Mic, null, tint = signal)
                            safety || muted -> AppIcon(UiIcon.VolumeOff, null, tint = signal)
                            rx -> SpeakingWaveIcon(null, signal, Modifier.size(if (compact) 19.dp else 23.dp))
                            else -> AppIcon(UiIcon.Headphones, null, tint = signal)
                        }
                        Text(
                            stringResource(status),
                            Modifier.weight(1f, fill = false),
                            color = signal,
                            fontSize = if (compact) 14.sp else 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rx || tx) {
                            if (!compact) {
                                VerticalDivider(Modifier.padding(horizontal = 3.dp).height(15.dp), color = signal.copy(alpha = 0.32f))
                            }
                            Text(
                                formatCarTimer(telemetry.activeDurationSeconds(nowMs)),
                                Modifier.padding(start = if (compact) 3.dp else 0.dp),
                                color = signal,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (compact) 16.sp else 18.sp,
                                maxLines = 1,
                            )
                        }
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
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.65f))
    Row(
        Modifier.fillMaxWidth().testTag("car_last_tx_card").padding(vertical = if (compact) 7.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!compact) AppIcon(UiIcon.History, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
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
