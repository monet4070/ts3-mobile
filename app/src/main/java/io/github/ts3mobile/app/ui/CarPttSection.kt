package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.protocol.ConnectionPhase

internal enum class CarPttTriggerMode { TAP_TO_TOGGLE, HOLD_TO_TALK }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CarPttSection(
    state: TeamSpeakServiceState,
    telemetry: SpeakerTelemetryState,
    nowMs: Long,
    onlineCount: Int,
    circleSize: Dp,
    modifier: Modifier,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
) {
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val talkPowerBlocked = state.needsTalkPowerToSpeak
    var triggerMode by rememberSaveable { mutableStateOf(CarPttTriggerMode.TAP_TO_TOGGLE) }
    var tapLatched by remember { mutableStateOf(false) }
    var holdPressed by remember { mutableStateOf(false) }
    var wasTransmitting by remember { mutableStateOf(false) }
    var previousChannelId by remember { mutableStateOf(state.snapshot.currentChannelId) }
    val currentOnMode by rememberUpdatedState(onMicrophoneModeChanged)
    val currentOnPtt by rememberUpdatedState(onPushToTalkChanged)
    val pttEngaged = connected && !talkPowerBlocked && (state.isTransmitting || tapLatched || holdPressed)

    fun beginTransmit() {
        if (!connected || talkPowerBlocked) return
        if (state.microphoneMode != MicrophoneMode.PUSH_TO_TALK) currentOnMode(MicrophoneMode.PUSH_TO_TALK)
        currentOnPtt(true)
    }

    fun endTransmit() {
        tapLatched = false
        holdPressed = false
        currentOnPtt(false)
    }

    LaunchedEffect(connected, talkPowerBlocked) {
        if ((!connected || talkPowerBlocked) && (tapLatched || holdPressed || state.isTransmitting)) endTransmit()
    }
    LaunchedEffect(state.snapshot.currentChannelId) {
        if (previousChannelId != state.snapshot.currentChannelId) {
            previousChannelId = state.snapshot.currentChannelId
            if (tapLatched || holdPressed || state.isTransmitting) endTransmit()
        }
    }
    LaunchedEffect(state.isTransmitting) {
        if (wasTransmitting && !state.isTransmitting) {
            tapLatched = false
            holdPressed = false
        }
        wasTransmitting = state.isTransmitting
    }
    if (tapLatched || holdPressed || state.isTransmitting) ReleasePushToTalkEffect { endTransmit() }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.car_mode_ptt_mode),
                modifier = Modifier.align(Alignment.CenterVertically),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(Modifier.selectableGroup().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    CarPttTriggerMode.entries.forEach { mode ->
                        val selected = triggerMode == mode
                        val label =
                            stringResource(
                                if (mode == CarPttTriggerMode.TAP_TO_TOGGLE) {
                                    R.string.car_mode_tap_to_toggle
                                } else {
                                    R.string.car_mode_hold_to_talk
                                },
                            )
                        val tag = if (mode == CarPttTriggerMode.TAP_TO_TOGGLE) "car_mode_tap" else "car_mode_hold"
                        Surface(
                            modifier =
                                Modifier.clip(CircleShape).testTag(tag).selectable(selected, role = Role.Tab) {
                                    if (triggerMode != mode) {
                                        if (pttEngaged) endTransmit()
                                        triggerMode = mode
                                    }
                                },
                            shape = CircleShape,
                            color = if (selected) CarRxActiveTerracotta else Color.Transparent,
                        ) {
                            Text(
                                label,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                color = if (selected) CarOnLiveInk else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        CarPttPad(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = true).heightIn(min = 160.dp),
            circleSize = circleSize,
            triggerMode = triggerMode,
            connected = connected,
            talkPowerBlocked = talkPowerBlocked,
            pttEngaged = pttEngaged,
            holdPressed = holdPressed,
            activeSeconds = telemetry.activeDurationSeconds(nowMs),
            onlineCount = onlineCount,
            onToggleTap = {
                if (pttEngaged) {
                    if (state.microphoneMode != MicrophoneMode.PUSH_TO_TALK) currentOnMode(MicrophoneMode.PUSH_TO_TALK)
                    endTransmit()
                } else {
                    tapLatched = true
                    beginTransmit()
                }
            },
            onHoldChange = { down ->
                if (down == holdPressed) return@CarPttPad
                if (down) {
                    holdPressed = true
                    beginTransmit()
                } else {
                    endTransmit()
                }
            },
        )
    }
}
