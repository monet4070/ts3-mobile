package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.app.service.waitingForVoiceChannel
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
private fun Modifier.carHoldInput(
    onToggle: () -> Unit,
    onHold: (Boolean) -> Unit,
): Modifier {
    val change by rememberUpdatedState(onHold)
    return this
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick {
                onToggle()
                true
            }
        }
        .onFocusChanged { if (!it.hasFocus) change(false) }
        .onKeyEvent {
            if (it.key != Key.Spacebar && it.key != Key.Enter && it.key != Key.DirectionCenter) return@onKeyEvent false
            if (it.nativeKeyEvent.repeatCount == 0) change(it.type == KeyEventType.KeyDown)
            true
        }.focusable()
        .pointerInput(Unit) {
            awaitEachGesture {
                val owner = awaitFirstDown()
                owner.consume()
                change(true)
                try {
                    // A second finger must never take over the original press.
                    while (true) {
                        val finger = awaitPointerEvent().changes.firstOrNull { it.id == owner.id } ?: break
                        if (finger.isConsumed || finger.isOutOfBounds(size, extendedTouchPadding)) break
                        if (!finger.pressed) {
                            finger.consume()
                            break
                        }
                        awaitPointerEvent(PointerEventPass.Final)
                        if (finger.isConsumed) break
                    }
                } finally {
                    change(false)
                }
            }
        }
}

// Keep clickable for keyboard and accessibility. Reject ambiguous touches only when starting.
private fun Modifier.singleFingerStart(): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) event.changes.forEach { it.consume() }
            }
        }
    }

@Composable
internal fun CarPttPad(
    state: TeamSpeakServiceState,
    enabled: Boolean,
    hold: Boolean,
    held: Boolean,
    confirmed: Boolean,
    preparing: Boolean,
    onToggle: () -> Unit,
    onHold: (Boolean) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onOpenTalkPower: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val blocked = connected && !state.waitingForVoiceChannel && state.needsTalkPowerToSpeak
    val paused = connected && state.microphoneMode.requiresContinuousCapture && state.microphonePausedForChannel
    val title =
        when {
            !connected -> R.string.status_reconnecting
            state.waitingForVoiceChannel -> R.string.car_mode_channel_switching
            blocked -> R.string.microphone_talk_power_required
            !enabled -> R.string.voice_channel_paused
            confirmed -> if (hold) R.string.car_mode_ptt_hold_stop_subtitle else R.string.car_mode_ptt_tap_stop_subtitle
            preparing -> R.string.car_mode_ptt_preparing_subtitle
            hold -> R.string.car_mode_ptt_hold_title
            else -> R.string.car_mode_ptt_tap_title
        }
    val hint =
        when {
            !connected -> R.string.car_mode_ptt_reconnecting_subtitle
            state.waitingForVoiceChannel -> R.string.car_mode_ptt_waiting_channel_subtitle
            blocked && onOpenTalkPower == null -> R.string.car_mode_ptt_blocked_subtitle
            preparing -> if (hold) R.string.car_mode_release_cancel else R.string.car_mode_tap_cancel
            else -> null
        }
    val input =
        when {
            !enabled -> Modifier.semantics { disabled() }
            hold -> Modifier.carHoldInput(onToggle, onHold)
            else -> {
                val tap = if (confirmed || preparing) Modifier else Modifier.singleFingerStart()
                tap.clickable(role = Role.Button, onClick = onToggle)
            }
        }
    val background =
        when {
            confirmed -> carTxContainerColor()
            preparing -> colors.primaryContainer
            !enabled -> colors.surfaceContainerHigh
            else -> colors.surfaceContainerLowest
        }
    val ink =
        when {
            confirmed -> carTxContentColor()
            preparing -> colors.onPrimaryContainer
            !enabled -> colors.onSurfaceVariant
            else -> colors.onSurface
        }
    val border =
        when {
            confirmed -> background
            !enabled -> colors.outlineVariant
            else -> colors.primary
        }
    val shape = RoundedCornerShape(26.dp)
    Surface(
        modifier = modifier.fillMaxSize().testTag("car_ptt_pad").clip(shape).then(input),
        shape = shape,
        color = background,
        contentColor = ink,
        border = BorderStroke(2.dp, border),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
            if (paused && !blocked) {
                ChannelVoiceNotice(state, onMicrophoneModeChanged)
                return@BoxWithConstraints
            }
            val compact = maxHeight < 205.dp || maxWidth < 270.dp || LocalDensity.current.fontScale > 1.25f
            val size = minOf(maxWidth * 0.4f, maxHeight * (if (blocked || hint != null) 0.32f else 0.46f), 142.dp)
            val gap = if (compact) 6.dp else 14.dp
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
            ) {
                if (this@BoxWithConstraints.maxHeight >= (if (compact && blocked) 210.dp else 140.dp)) {
                    Surface(
                        modifier = Modifier.size(if (held) size * 0.96f else size),
                        shape = CircleShape,
                        color =
                            when {
                                confirmed -> ink.copy(alpha = 0.15f)
                                preparing -> colors.surface
                                enabled -> colors.primary
                                else -> colors.surfaceVariant
                            },
                        contentColor = if (enabled && !preparing && !confirmed) colors.onPrimary else ink,
                        border = if (confirmed) BorderStroke(2.dp, ink) else null,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            val glyph = Modifier.size(size * 0.46f)
                            when {
                                confirmed -> SpeakingWaveIcon(null, ink, glyph)
                                preparing -> AppIcon(UiIcon.Refresh, null, glyph)
                                else -> AppIcon(if (enabled) UiIcon.Mic else UiIcon.MicOff, null, glyph)
                            }
                        }
                    }
                }
                val font =
                    if (compact) {
                        20.sp
                    } else if (enabled) {
                        28.sp
                    } else {
                        23.sp
                    }
                Text(
                    stringResource(title),
                    fontSize = font,
                    lineHeight = font * 1.2f,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
                if (hint != null) {
                    Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 2)
                }
                if (blocked && onOpenTalkPower != null) {
                    val requested = state.snapshot.participants.firstOrNull { it.id == state.snapshot.ownClientId }?.talkRequest == true
                    Button(onOpenTalkPower, Modifier.heightIn(min = 48.dp).testTag("car_request_power")) {
                        Text(stringResource(if (requested) R.string.talk_power_action_manage else R.string.talk_power_action_request))
                    }
                }
            }
        }
    }
}
