package io.github.ts3mobile.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.RecoveryStep
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.recoveryStep
import io.github.ts3mobile.protocol.ConnectionPhase

private enum class CarSheet { CHANNELS, MODE, OUTPUT }

@Composable
internal fun CarModeScreen(
    state: TeamSpeakServiceState,
    telemetry: SpeakerTelemetryState,
    onBack: () -> Unit,
    onPlaybackMutedChange: (Boolean) -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    onJoinChannel: (Int, String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenTalkPower: (() -> Unit)? = null,
) {
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    var sheet by remember(connected, state.bookmarkConnection?.token) { mutableStateOf<CarSheet?>(null) }
    var onLeft by rememberSaveable { mutableStateOf(false) }
    var trigger by rememberSaveable { mutableStateOf(CarPttTriggerMode.TAP_TO_TOGGLE) }
    val dispatch = rememberPushToTalkDispatcher(onPushToTalkChanged)
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(sessionStageBackground()).then(modifier).testTag("car_screen"),
    ) {
        val landscape = maxWidth > maxHeight && maxWidth >= 480.dp
        val press = rememberCarPress(state, landscape, dispatch, onMicrophoneModeChanged)
        var inputGeneration by remember { mutableIntStateOf(0) }

        fun cancelInput() {
            press.release()
            // A tap has no active press to release until the finger lifts.
            inputGeneration++
        }

        CarScreenEffects(::cancelInput)

        fun open(next: CarSheet) {
            cancelInput()
            sheet = next
        }

        fun exit() {
            cancelInput()
            dispatch(false)
            onBack()
        }

        BackHandler(onBack = ::exit)
        Column(Modifier.fillMaxSize()) {
            CarModeHeader(
                state = state,
                landscape = landscape,
                onLeft = onLeft,
                trigger = trigger,
                onBack = ::exit,
                onSwap = {
                    cancelInput()
                    onLeft = !onLeft
                },
                onMode = { open(CarSheet.MODE) },
                onOutput = { open(CarSheet.OUTPUT) },
                onMute = {
                    if (state.audioRouting.safetyMuted) open(CarSheet.OUTPUT) else onPlaybackMutedChange(!state.playbackMuted)
                },
            )
            CarRecoveryWarning(state)
            Surface(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                CarModePanel(
                    state = state,
                    telemetry = telemetry,
                    landscape = landscape,
                    onLeft = onLeft,
                    onOpenChannelPicker = { open(CarSheet.CHANNELS) },
                    onOpenOutput = { open(CarSheet.OUTPUT) },
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars),
                ) {
                    key(inputGeneration) {
                        CarPttSection(state, trigger, press, onMicrophoneModeChanged, onOpenTalkPower)
                    }
                }
            }
        }
    }
    val dismiss = { sheet = null }
    when (sheet) {
        CarSheet.CHANNELS -> CarChannels(state, onJoinChannel, dismiss)
        CarSheet.MODE ->
            CarModePicker(trigger, dismiss) {
                trigger = it
                dismiss()
            }
        CarSheet.OUTPUT ->
            PlaybackOutputPicker(state.audioRouting, onAudioRouteSelected, { onPlaybackMutedChange(false) }, dismiss, carMode = true)
        null -> Unit
    }
}

@Composable
private fun CarScreenEffects(release: () -> Unit) {
    val view = LocalView.current
    val currentRelease by rememberUpdatedState(release)
    LifecycleResumeEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onPauseOrDispose {
            view.keepScreenOn = previous
            currentRelease()
        }
    }
    ReleasePushToTalkEffect { currentRelease() }
}

@Composable
private fun CarRecoveryWarning(state: TeamSpeakServiceState) {
    val step = state.recoveryStep
    if (step != RecoveryStep.DIFFERENT && step != RecoveryStep.UNVERIFIED) return
    val id = state.snapshot.currentChannelId
    val channel =
        state.snapshot.channels.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
            ?: id?.let { "#$it" } ?: stringResource(R.string.recovery_channel_unknown)
    val message = if (step == RecoveryStep.DIFFERENT) R.string.recovery_different else R.string.car_recovery_unverified
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("car_recovery").semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Text(
            stringResource(message, channel),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
