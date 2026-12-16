package io.github.ts3mobile.app.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

internal val CarTxLiveRed = Color(0xFFB2292D)
internal val CarRxActiveTerracotta = Color(0xFFC04B28)
internal val CarOnLiveInk = Color(0xFFFFFFFF)

internal enum class CarVoiceActivityKind {
    STANDBY,
    LIVE_RX,
    LIVE_TX,
}

internal data class SpeakerTelemetryState(
    val kind: CarVoiceActivityKind = CarVoiceActivityKind.STANDBY,
    val currentSpeakerName: String? = null,
    val activeStartedAtMs: Long? = null,
    val lastSpeakerName: String? = null,
    val lastEndedAtMs: Long? = null,
) {
    fun advance(
        nextKind: CarVoiceActivityKind,
        nextSpeakerName: String?,
        nowMs: Long,
    ): SpeakerTelemetryState {
        val normalizedSpeaker =
            nextSpeakerName?.takeIf { nextKind != CarVoiceActivityKind.STANDBY && it.isNotBlank() }
        val effectiveKind = if (normalizedSpeaker == null) CarVoiceActivityKind.STANDBY else nextKind
        if (effectiveKind == kind && normalizedSpeaker == currentSpeakerName) return this
        return SpeakerTelemetryState(
            kind = effectiveKind,
            currentSpeakerName = normalizedSpeaker,
            activeStartedAtMs = if (effectiveKind != CarVoiceActivityKind.STANDBY) nowMs else null,
            lastSpeakerName = currentSpeakerName ?: lastSpeakerName,
            lastEndedAtMs = if (currentSpeakerName != null) nowMs else lastEndedAtMs,
        )
    }

    fun activeDurationSeconds(nowMs: Long): Long = activeStartedAtMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 1_000L } ?: 0L

    fun lastElapsedSeconds(nowMs: Long): Long? = lastEndedAtMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 1_000L }
}

internal fun formatCarTimer(seconds: Long): String {
    val clamped = seconds.coerceAtLeast(0L)
    return "%02d:%02d".format(Locale.ROOT, clamped / 60L, clamped % 60L)
}

internal data class ResolvedVoiceActivity(
    val kind: CarVoiceActivityKind,
    val speakerName: String?,
)

internal fun resolveVoiceActivity(
    state: TeamSpeakServiceState,
    ownDisplayLabel: String,
): ResolvedVoiceActivity {
    if (state.status.phase != ConnectionPhase.CONNECTED) {
        return ResolvedVoiceActivity(CarVoiceActivityKind.STANDBY, null)
    }
    if (state.isTransmitting && !state.needsTalkPowerToSpeak) {
        return ResolvedVoiceActivity(CarVoiceActivityKind.LIVE_TX, ownDisplayLabel)
    }
    val currentChannelId = state.snapshot.currentChannelId
    val remoteSpeaking =
        if (currentChannelId == null) {
            emptyList()
        } else {
            state.snapshot.participants.filter { participant ->
                participant.channelId == currentChannelId &&
                    participant.id != state.snapshot.ownClientId &&
                    state.isParticipantSpeaking(participant)
            }
        }
    return if (remoteSpeaking.isNotEmpty()) {
        ResolvedVoiceActivity(
            kind = CarVoiceActivityKind.LIVE_RX,
            speakerName = remoteSpeaking.joinToString(", ") { it.nickname },
        )
    } else {
        ResolvedVoiceActivity(CarVoiceActivityKind.STANDBY, null)
    }
}

@Composable
internal fun rememberSpeakerTelemetry(
    state: TeamSpeakServiceState,
    clockMs: () -> Long = SystemClock::elapsedRealtime,
): Pair<SpeakerTelemetryState, Long> {
    val ownParticipant = state.snapshot.participants.firstOrNull { it.id == state.snapshot.ownClientId }
    val ownDisplayLabel =
        ownParticipant?.nickname?.takeIf { it.isNotBlank() }?.let {
            stringResource(R.string.car_mode_self_label, it)
        } ?: stringResource(R.string.participant_self)
    val resolved = resolveVoiceActivity(state, ownDisplayLabel)
    val sessionKey = state.bookmarkConnection?.token
    var telemetry by remember(sessionKey) { mutableStateOf(SpeakerTelemetryState()) }
    var nowMs by remember(sessionKey) { mutableLongStateOf(clockMs()) }

    LaunchedEffect(sessionKey, resolved.kind, resolved.speakerName) {
        val currentTime = clockMs()
        nowMs = currentTime
        telemetry = telemetry.advance(resolved.kind, resolved.speakerName, currentTime)
    }

    val needsTicker = telemetry.kind != CarVoiceActivityKind.STANDBY || telemetry.lastEndedAtMs != null
    LaunchedEffect(sessionKey, needsTicker) {
        if (!needsTicker) return@LaunchedEffect
        while (true) {
            delay(1.seconds)
            nowMs = clockMs()
        }
    }
    return telemetry to nowMs
}

@Composable
internal fun CarTelemetrySection(
    telemetry: SpeakerTelemetryState,
    nowMs: Long,
) {
    val activeBorder =
        when (telemetry.kind) {
            CarVoiceActivityKind.LIVE_TX -> CarTxLiveRed
            CarVoiceActivityKind.LIVE_RX -> CarRxActiveTerracotta
            CarVoiceActivityKind.STANDBY -> MaterialTheme.colorScheme.outlineVariant
        }
    val badgeColor =
        when (telemetry.kind) {
            CarVoiceActivityKind.LIVE_TX -> CarTxLiveRed
            CarVoiceActivityKind.LIVE_RX -> CarRxActiveTerracotta
            CarVoiceActivityKind.STANDBY -> MaterialTheme.colorScheme.surfaceContainerHighest
        }
    val badgeInk = if (telemetry.kind == CarVoiceActivityKind.STANDBY) MaterialTheme.colorScheme.onSurfaceVariant else CarOnLiveInk
    val badgeText =
        stringResource(
            when (telemetry.kind) {
                CarVoiceActivityKind.LIVE_TX -> R.string.car_mode_live_tx
                CarVoiceActivityKind.LIVE_RX -> R.string.car_mode_talking
                CarVoiceActivityKind.STANDBY -> R.string.car_mode_standby
            },
        )
    val timerText = if (telemetry.kind == CarVoiceActivityKind.STANDBY) "--:--" else formatCarTimer(telemetry.activeDurationSeconds(nowMs))
    val lastElapsed = telemetry.lastElapsedSeconds(nowMs)
    val lastTimeText =
        when {
            lastElapsed == null -> "--"
            lastElapsed < 5L -> stringResource(R.string.car_mode_just_now)
            lastElapsed < 60L -> stringResource(R.string.car_mode_seconds_ago, lastElapsed.toInt())
            else -> stringResource(R.string.car_mode_minutes_ago, (lastElapsed / 60L).toInt())
        }
    val sectionDesc = stringResource(R.string.car_mode_voice_status_content_desc)

    Column(
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = sectionDesc },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("car_current_tx_card"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(if (telemetry.kind == CarVoiceActivityKind.STANDBY) 1.dp else 2.dp, activeBorder),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(badgeColor),
                    contentAlignment = Alignment.Center,
                ) {
                    when (telemetry.kind) {
                        CarVoiceActivityKind.LIVE_TX -> AppIcon(UiIcon.Mic, null, Modifier.size(22.dp), tint = badgeInk)
                        CarVoiceActivityKind.LIVE_RX -> SpeakingWaveIcon(null, badgeInk, Modifier.size(22.dp))
                        CarVoiceActivityKind.STANDBY -> AppIcon(UiIcon.Headphones, null, Modifier.size(22.dp), tint = badgeInk)
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(shape = CircleShape, color = badgeColor) {
                            Text(
                                badgeText,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                color = badgeInk,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            stringResource(R.string.car_mode_codec_label),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        telemetry.currentSpeakerName ?: stringResource(R.string.car_mode_channel_clear),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        timerText,
                        color =
                            if (telemetry.kind == CarVoiceActivityKind.LIVE_TX) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(
                            if (telemetry.kind == CarVoiceActivityKind.LIVE_TX) R.string.car_mode_live_tx else R.string.car_mode_live_rx,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().testTag("car_last_tx_card"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppIcon(UiIcon.History, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.car_mode_last_tx),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    telemetry.lastSpeakerName ?: stringResource(R.string.car_mode_no_speaker),
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    lastTimeText,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}
