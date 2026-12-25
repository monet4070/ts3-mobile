package io.github.ts3mobile.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.service.MicrophoneMode

@Composable
internal fun sendingColor() = if (MaterialTheme.colorScheme.background.luminance() < .5f) Color(0xFFFFBE9D) else Color(0xFF91361C)

@Composable
internal fun capsuleColor() = if (MaterialTheme.colorScheme.background.luminance() < .5f) Color(0xFF342E28) else Color(0xFFF6F1E6)

@Composable
internal fun MicrophoneControl(
    mode: MicrophoneMode,
    isTransmitting: Boolean,
    captureDeferred: Boolean,
    isCapturing: Boolean = false,
    talkPowerBlocked: Boolean = false,
    connected: Boolean = true,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    microphoneVolumeShortcut: @Composable () -> Unit,
    onOpenMicrophoneSettings: (() -> Unit)? = null,
) {
    val status =
        when {
            mode == MicrophoneMode.OFF -> R.string.microphone_state_off
            !connected -> R.string.microphone_state_reconnecting
            isTransmitting && talkPowerBlocked -> R.string.microphone_talk_power_required
            isTransmitting -> R.string.microphone_talking
            captureDeferred -> R.string.microphone_state_deferred
            mode == MicrophoneMode.VOLUME_GATE && isCapturing -> R.string.microphone_state_listening
            else -> R.string.microphone_state_starting
        }
    val talk: @Composable () -> Unit = {
        if (mode == MicrophoneMode.PUSH_TO_TALK) {
            PushToTalkButton(isTransmitting, onPushToTalkChanged, talkPowerBlocked, enabled = connected)
        } else {
            val canStop = mode.requiresContinuousCapture
            val stop = stringResource(R.string.chat_stop_microphone)
            val active = connected && canStop && isTransmitting && !talkPowerBlocked
            Surface(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                    .then(
                        if (canStop) {
                            Modifier.clickable(role = Role.Button, onClickLabel = stop) {
                                onMicrophoneModeChanged(MicrophoneMode.OFF)
                            }
                        } else {
                            Modifier
                        },
                    ),
                color = if (active) sendingColor() else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    if (active) {
                        SpeakingWaveIcon(null, MaterialTheme.colorScheme.onPrimary, Modifier.size(18.dp))
                    } else {
                        AppIcon(if (canStop) UiIcon.Mic else UiIcon.MicOff, null, Modifier.size(18.dp))
                    }
                    Text(
                        stringResource(status),
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (canStop) AppIcon(UiIcon.MicOff, stop, Modifier.size(18.dp))
                }
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(22.dp),
        color = capsuleColor(),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val type = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            val modeText = microphoneModeLabel(mode)
            val labels =
                if (mode == MicrophoneMode.PUSH_TO_TALK) {
                    listOf(
                        R.string.microphone_push_to_talk,
                        R.string.microphone_talking,
                        R.string.ptt_preparing,
                        R.string.microphone_talk_power_required,
                    )
                } else if (mode.requiresContinuousCapture) {
                    listOf(
                        R.string.microphone_talking,
                        R.string.microphone_talk_power_required,
                        R.string.microphone_state_starting,
                        R.string.microphone_state_deferred,
                    ) +
                        if (mode == MicrophoneMode.VOLUME_GATE) listOf(R.string.microphone_state_listening) else emptyList()
                } else {
                    listOf(status)
                }
            val candidateTexts = labels.map { stringResource(it) }
            val required =
                remember(mode, density, type, modeText, candidateTexts) {
                    val modeWidth = measurer.measure(modeText, type, softWrap = false).size.width
                    val talkWidth = candidateTexts.maxOf { measurer.measure(it, type, softWrap = false).size.width }
                    // Mode padding and chevron, two gaps, volume shortcut and the largest voice status.
                    with(density) {
                        (modeWidth + talkWidth).toDp()
                    } + 42.dp + 12.dp + 48.dp + if (mode.requiresContinuousCapture) 68.dp else 52.dp
                }
            if (required <= maxWidth) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MicrophoneModeSelector(mode, onMicrophoneModeChanged, onOpenMicrophoneSettings)
                    Box(Modifier.weight(1f)) { talk() }
                    microphoneVolumeShortcut()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MicrophoneModeSelector(mode, onMicrophoneModeChanged, onOpenMicrophoneSettings)
                        microphoneVolumeShortcut()
                    }
                    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), propagateMinConstraints = true) { talk() }
                }
            }
        }
    }
}

@Composable
internal fun PushToTalkButton(
    isTransmitting: Boolean,
    onPushToTalkChanged: (Boolean) -> Unit,
    talkPowerBlocked: Boolean = false,
    enabled: Boolean = true,
) {
    var pressed by remember { mutableStateOf(false) }
    var wasTransmitting by remember { mutableStateOf(false) }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentChange by rememberUpdatedState(onPushToTalkChanged)
    val dispatch = rememberPushToTalkDispatcher { currentChange(it) }
    val audibleTransmitting = enabled && isTransmitting && !talkPowerBlocked
    val label =
        stringResource(
            when {
                !enabled -> R.string.microphone_state_reconnecting
                isTransmitting && talkPowerBlocked -> R.string.microphone_talk_power_required
                isTransmitting -> R.string.microphone_talking
                pressed && talkPowerBlocked -> R.string.microphone_talk_power_required
                pressed -> R.string.ptt_preparing
                else -> R.string.microphone_push_to_talk
            },
        )

    fun press() {
        if (pressed || !currentEnabled) return
        pressed = true
        dispatch(true)
    }

    // The lift always reaches the idempotent dispatcher, even after a service-side
    // revocation cleared [pressed], so the microphone can never stay latched open.
    fun release() {
        if (pressed) pressed = false
        dispatch(false)
    }

    fun change(down: Boolean) {
        if (down) press() else release()
    }
    LaunchedEffect(enabled) {
        if (!enabled && pressed) release()
    }
    LaunchedEffect(isTransmitting) {
        if (wasTransmitting && !isTransmitting && pressed) release()
        wasTransmitting = isTransmitting
    }
    if (pressed) ReleasePushToTalkEffect { release() }
    val motionReduced = LocalStage.current.reduceMotion || !ValueAnimator.areAnimatorsEnabled()
    val durationMs =
        when {
            motionReduced -> 0
            pressed -> 75
            else -> 120
        }
    val scale by animateFloatAsState(
        if (pressed && !motionReduced) .986f else 1f,
        tween(durationMs),
        label = "press",
    )
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics {
                role = Role.Button
                contentDescription = label
                onClick {
                    if (isTransmitting && !pressed) release() else change(!pressed)
                    true
                }
            }
            .onFocusChanged { if (!it.hasFocus && pressed) release() }
            .onKeyEvent {
                if (it.key != Key.Spacebar && it.key != Key.Enter && it.key != Key.DirectionCenter) return@onKeyEvent false
                change(it.type == KeyEventType.KeyDown)
                true
            }.focusable()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    change(true)
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        change(false)
                    }
                }
            },
        propagateMinConstraints = true,
    ) {
        Surface(
            Modifier.fillMaxWidth().graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
            shape = RoundedCornerShape(16.dp),
            color =
                when {
                    !enabled -> MaterialTheme.colorScheme.surfaceVariant
                    audibleTransmitting -> sendingColor()
                    talkPowerBlocked && (pressed || isTransmitting) -> MaterialTheme.colorScheme.surfaceVariant
                    else -> MaterialTheme.colorScheme.primary
                },
            contentColor =
                if (!enabled || (talkPowerBlocked && (pressed || isTransmitting))) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onPrimary
                },
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (audibleTransmitting) {
                    SpeakingWaveIcon(null, MaterialTheme.colorScheme.onPrimary, Modifier.size(20.dp))
                } else {
                    val mutedIcon = !enabled || (talkPowerBlocked && (pressed || isTransmitting))
                    AppIcon(if (mutedIcon) UiIcon.MicOff else UiIcon.Mic, null, Modifier.size(20.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }
    }
}
