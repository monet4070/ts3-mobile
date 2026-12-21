package io.github.ts3mobile.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.canUseChannelMicrophone
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak

internal enum class CarPttTriggerMode { TAP_TO_TOGGLE, HOLD_TO_TALK }

/** A press is scoped to one channel visit. Only the trigger preference survives recreation. */
internal class CarPress(
    val enabled: Boolean,
    private val send: (Boolean) -> Unit,
    private val setMode: (MicrophoneMode) -> Unit,
) {
    var active by mutableStateOf(false)
        private set
    var held by mutableStateOf(false)
        private set
    private var waitingForMode = false
    private var confirmed = false

    fun begin(
        mode: MicrophoneMode,
        hold: Boolean,
    ) {
        if (!enabled || active) return
        active = true
        held = hold
        waitingForMode = mode != MicrophoneMode.PUSH_TO_TALK
        if (waitingForMode) setMode(MicrophoneMode.PUSH_TO_TALK) else send(true)
    }

    fun observe(
        mode: MicrophoneMode,
        transmitting: Boolean,
        failed: Boolean,
    ) {
        if (!active) return
        when {
            failed || (confirmed && !transmitting) -> release()
            waitingForMode && mode == MicrophoneMode.PUSH_TO_TALK -> {
                waitingForMode = false
                send(true)
            }
            !waitingForMode && mode != MicrophoneMode.PUSH_TO_TALK -> release()
            transmitting && !waitingForMode -> confirmed = true
        }
    }

    fun release() {
        if (!active) return
        active = false
        held = false
        waitingForMode = false
        confirmed = false
        send(false)
    }

    fun stop(mode: MicrophoneMode) {
        if (mode.requiresContinuousCapture) setMode(MicrophoneMode.PUSH_TO_TALK)
        if (active) release() else send(false)
    }
}

@Composable
internal fun rememberCarPress(
    state: TeamSpeakServiceState,
    landscape: Boolean,
    dispatch: (Boolean) -> Unit,
    setMode: (MicrophoneMode) -> Unit,
): CarPress {
    val currentMode by rememberUpdatedState(setMode)
    val enabled = state.canUseChannelMicrophone && !state.needsTalkPowerToSpeak
    val press =
        remember(state.bookmarkConnection?.token, state.snapshot.currentChannelId, state.voiceChannelVisit, landscape, enabled) {
            CarPress(enabled, dispatch) { currentMode(it) }
        }
    DisposableEffect(press) { onDispose { press.release() } }
    LaunchedEffect(press, state.microphoneMode, state.microphoneError, state.isTransmitting) {
        press.observe(state.microphoneMode, state.isTransmitting, state.microphoneError != null)
    }
    return press
}

@Composable
internal fun CarPttSection(
    state: TeamSpeakServiceState,
    trigger: CarPttTriggerMode,
    press: CarPress,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onOpenTalkPower: (() -> Unit)?,
) {
    val confirmed = press.enabled && state.isTransmitting
    // A continuous mic or a TalkBack click has no matching physical "up" event.
    val hold = trigger == CarPttTriggerMode.HOLD_TO_TALK && (press.held || (!press.active && !confirmed))
    val stopping = confirmed || press.active
    val focus = remember(press, hold) { FocusRequester() }
    var focused by remember(press, hold) { mutableStateOf(false) }
    // Cancel a pending tap if its channel visit or action changes. A hold must survive confirmation.
    key(press, hold, !hold && stopping) {
        // Keep keyboard users on the stop button when the action changes within this visit.
        if (remember { focused }) LaunchedEffect(Unit) { focus.requestFocus() }
        CarPttPad(
            modifier = Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused },
            state = state,
            enabled = press.enabled,
            hold = hold,
            held = press.held,
            confirmed = confirmed,
            preparing = press.active && !confirmed,
            onToggle = {
                if (stopping) press.stop(state.microphoneMode) else press.begin(state.microphoneMode, hold = false)
            },
            onHold = { down ->
                if (down) {
                    press.begin(state.microphoneMode, hold = true)
                } else if (press.held) {
                    press.release()
                }
            },
            onMicrophoneModeChanged = onMicrophoneModeChanged,
            onOpenTalkPower = onOpenTalkPower,
        )
    }
}
