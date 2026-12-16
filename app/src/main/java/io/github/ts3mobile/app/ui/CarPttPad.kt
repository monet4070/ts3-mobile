package io.github.ts3mobile.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage

@Composable
internal fun CarPttPad(
    modifier: Modifier,
    circleSize: Dp,
    triggerMode: CarPttTriggerMode,
    connected: Boolean,
    talkPowerBlocked: Boolean,
    pttEngaged: Boolean,
    holdPressed: Boolean,
    activeSeconds: Long,
    onlineCount: Int,
    onToggleTap: () -> Unit,
    onHoldChange: (Boolean) -> Unit,
) {
    val currentOnToggle by rememberUpdatedState(onToggleTap)
    val currentOnHold by rememberUpdatedState(onHoldChange)
    val motionReduced = LocalStage.current.reduceMotion || !ValueAnimator.areAnimatorsEnabled()
    val scale by animateFloatAsState(
        targetValue = if (holdPressed && !motionReduced) 0.985f else 1f,
        animationSpec = tween(if (motionReduced) 0 else 80),
        label = "carPttPress",
    )
    val title =
        stringResource(
            when {
                !connected -> R.string.microphone_state_reconnecting
                talkPowerBlocked -> R.string.microphone_talk_power_required
                pttEngaged -> R.string.car_mode_ptt_transmitting_title
                triggerMode == CarPttTriggerMode.TAP_TO_TOGGLE -> R.string.car_mode_ptt_tap_title
                else -> R.string.car_mode_ptt_hold_title
            },
        )
    val subtitle =
        stringResource(
            when {
                pttEngaged && triggerMode == CarPttTriggerMode.TAP_TO_TOGGLE -> R.string.car_mode_ptt_tap_stop_subtitle
                pttEngaged -> R.string.car_mode_ptt_hold_stop_subtitle
                triggerMode == CarPttTriggerMode.TAP_TO_TOGGLE -> R.string.car_mode_ptt_tap_subtitle
                else -> R.string.car_mode_ptt_hold_subtitle
            },
        )
    val statusText =
        if (pttEngaged) {
            stringResource(R.string.car_mode_live_tx_timer, formatCarTimer(activeSeconds))
        } else {
            stringResource(R.string.car_mode_online_standby, onlineCount)
        }
    val interactionModifier =
        if (triggerMode == CarPttTriggerMode.TAP_TO_TOGGLE) {
            Modifier.clickable(enabled = connected && !talkPowerBlocked, role = Role.Button) { currentOnToggle() }
        } else {
            Modifier
                .semantics {
                    role = Role.Button
                    contentDescription = title
                    onClick {
                        currentOnToggle()
                        true
                    }
                }
                .onFocusChanged { if (!it.hasFocus && holdPressed) currentOnHold(false) }
                .onKeyEvent {
                    if (it.key != Key.Spacebar && it.key != Key.Enter && it.key != Key.DirectionCenter) return@onKeyEvent false
                    currentOnHold(it.type == KeyEventType.KeyDown)
                    true
                }
                .focusable()
                .pointerInput(connected, talkPowerBlocked) {
                    if (!connected || talkPowerBlocked) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        currentOnHold(true)
                        try {
                            waitForUpOrCancellation()?.consume()
                        } finally {
                            currentOnHold(false)
                        }
                    }
                }
        }

    Surface(
        modifier =
            modifier
                .testTag("car_ptt_pad")
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(24.dp))
                .then(interactionModifier),
        shape = RoundedCornerShape(24.dp),
        color = if (pttEngaged) CarTxLiveRed else MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(2.dp, if (pttEngaged) CarTxLiveRed else CarRxActiveTerracotta),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Surface(
                modifier = Modifier.size(circleSize),
                shape = CircleShape,
                color = if (pttEngaged) CarOnLiveInk.copy(alpha = 0.2f) else CarRxActiveTerracotta,
                border = if (pttEngaged) BorderStroke(2.dp, CarOnLiveInk) else null,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val emblemModifier = Modifier.size(circleSize * 0.42f)
                    if (pttEngaged) {
                        SpeakingWaveIcon(null, CarOnLiveInk, emblemModifier)
                    } else {
                        val icon = if (connected && !talkPowerBlocked) UiIcon.Mic else UiIcon.MicOff
                        AppIcon(icon, null, emblemModifier, tint = CarOnLiveInk)
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    color = if (pttEngaged) CarOnLiveInk else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    subtitle,
                    color = if (pttEngaged) CarOnLiveInk.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            Surface(
                shape = CircleShape,
                color = if (pttEngaged) CarOnLiveInk.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, if (pttEngaged) CarOnLiveInk.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier =
                            Modifier.size(
                                9.dp,
                            ).clip(CircleShape).background(if (pttEngaged) CarOnLiveInk else CarRxActiveTerracotta),
                    )
                    Text(
                        statusText,
                        color = if (pttEngaged) CarOnLiveInk else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}
