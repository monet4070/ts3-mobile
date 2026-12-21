package io.github.ts3mobile.app.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.protocol.ConnectionPhase
import java.util.Locale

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
    val otherSpeakers: Int = 0,
) {
    fun advance(
        nextKind: CarVoiceActivityKind,
        nextSpeakerName: String?,
        nowMs: Long,
        others: Int = 0,
    ): SpeakerTelemetryState {
        val normalizedSpeaker =
            nextSpeakerName?.takeIf { nextKind != CarVoiceActivityKind.STANDBY && it.isNotBlank() }
        val effectiveKind = if (normalizedSpeaker == null) CarVoiceActivityKind.STANDBY else nextKind
        val extra = if (effectiveKind == CarVoiceActivityKind.LIVE_RX) others else 0
        if (effectiveKind == kind && normalizedSpeaker == currentSpeakerName) {
            return if (extra == otherSpeakers) this else copy(otherSpeakers = extra)
        }
        return SpeakerTelemetryState(
            kind = effectiveKind,
            otherSpeakers = extra,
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
    val otherSpeakers: Int = 0,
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
            speakerName = remoteSpeaking.first().nickname,
            otherSpeakers = remoteSpeaking.size - 1,
        )
    } else {
        ResolvedVoiceActivity(CarVoiceActivityKind.STANDBY, null)
    }
}

/**
 * Tracks session speaker activity without starting a periodic timer.
 * Callers that display live elapsed times should drive their own clock via [rememberCarTelemetryClockMs].
 */
@Composable
internal fun rememberSpeakerTelemetryState(
    state: TeamSpeakServiceState,
    clockMs: () -> Long = SystemClock::elapsedRealtime,
): SpeakerTelemetryState {
    val ownParticipant = state.snapshot.participants.firstOrNull { it.id == state.snapshot.ownClientId }
    val ownDisplayLabel =
        ownParticipant?.nickname?.takeIf { it.isNotBlank() }?.let {
            stringResource(R.string.car_mode_self_label, it)
        } ?: stringResource(R.string.participant_self)
    val resolved = resolveVoiceActivity(state, ownDisplayLabel)
    val sessionKey = state.bookmarkConnection?.token
    val channel = state.snapshot.currentChannelId
    var telemetry by remember(sessionKey, channel, state.voiceChannelVisit) { mutableStateOf(SpeakerTelemetryState()) }

    LaunchedEffect(sessionKey, channel, state.voiceChannelVisit, resolved) {
        telemetry = telemetry.advance(resolved.kind, resolved.speakerName, clockMs(), resolved.otherSpeakers)
    }
    return telemetry
}
