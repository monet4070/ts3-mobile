package io.github.ts3mobile.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.MicrophoneTrialAccess
import io.github.ts3mobile.app.service.MicrophoneTrialPhase
import io.github.ts3mobile.app.service.MicrophoneTrialState
import io.github.ts3mobile.app.service.TeamSpeakService
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.microphoneTrialAccess
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

class MicrophoneTrialController internal constructor(
    internal val state: StateFlow<MicrophoneTrialState>,
    internal val start: () -> Unit,
    internal val stop: () -> Unit,
    internal val turnOffVoice: () -> Unit,
)

internal fun TeamSpeakService.SessionBinder.asMicrophoneTrialController(): MicrophoneTrialController =
    MicrophoneTrialController(
        state = microphoneTrialState,
        start = ::startMicrophoneTrial,
        stop = ::stopMicrophoneTrial,
        turnOffVoice = { setMicrophoneMode(MicrophoneMode.OFF) },
    )

@Composable
internal fun InlineMicrophoneTrialSection(
    state: TeamSpeakServiceState,
    preferenceStatus: MicrophonePreferenceStatus,
    trialController: MicrophoneTrialController?,
    levels: Flow<MicrophoneLevel?>,
    onPushToTalkChanged: (Boolean) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onThresholdChange: (Int) -> Unit,
    onThresholdCommit: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycle by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val emptyTrialState = remember { MutableStateFlow(MicrophoneTrialState()) }
    val trialState by (trialController?.state ?: emptyTrialState).collectAsStateWithLifecycle()
    val permission = Manifest.permission.RECORD_AUDIO
    var startWhenResumed by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionRequest =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionDenied = !granted
            startWhenResumed = granted
        }

    val waitingForTuning = preferenceStatus == MicrophonePreferenceStatus.LOADING
    val access = state.microphoneTrialAccess
    val mustTurnOffVoice = access == MicrophoneTrialAccess.TURN_OFF_VOICE
    val running = trialState.phase == MicrophoneTrialPhase.RUNNING
    val canInteract = running || (trialController != null && !waitingForTuning && access != MicrophoneTrialAccess.UNAVAILABLE)

    LaunchedEffect(lifecycle, startWhenResumed, trialController) {
        if (lifecycle == Lifecycle.State.RESUMED && startWhenResumed && trialController != null) {
            startWhenResumed = false
            trialController.start()
        }
    }
    DisposableEffect(lifecycleOwner, trialController) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) {
                    startWhenResumed = false
                    trialController?.stop()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            trialController?.stop()
        }
    }

    val trialLevels = remember(trialController) { trialController?.state?.map { it.level } }
    val activeLevels = if (running && trialLevels != null) trialLevels else levels

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FeatureAction(
            icon = if (running || mustTurnOffVoice) UiIcon.MicOff else UiIcon.Mic,
            label =
                stringResource(
                    when {
                        running -> R.string.microphone_trial_stop
                        mustTurnOffVoice -> R.string.microphone_trial_turn_off_voice
                        else -> R.string.microphone_trial_start
                    },
                ),
            onClick = {
                if (running) {
                    trialController?.stop()
                } else if (mustTurnOffVoice) {
                    trialController?.turnOffVoice?.invoke() ?: onMicrophoneModeChanged(MicrophoneMode.OFF)
                } else {
                    permissionDenied = false
                    if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                        startWhenResumed = true
                    } else {
                        permissionRequest.launch(permission)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().guideAnchor(GuideAnchor.TEST_MIC),
            enabled = canInteract,
            style = if (running) FeatureActionStyle.DESTRUCTIVE else FeatureActionStyle.PRIMARY,
        )

        when {
            running -> {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AppIcon(UiIcon.Lock, null, Modifier.size(16.dp))
                            Text(
                                stringResource(R.string.microphone_trial_live_banner),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Text(
                            stringResource(R.string.microphone_trial_input, stringResource(inputDeviceLabel(trialState.deviceType))),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            trialController == null || access == MicrophoneTrialAccess.UNAVAILABLE ->
                FeatureNotice(UiIcon.Info, stringResource(R.string.settings_trial_wait))
            waitingForTuning -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.microphone_preferences_loading))
            mustTurnOffVoice -> FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_trial_turn_off_hint))
            permissionDenied -> FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_trial_permission), error = true)
            trialState.phase == MicrophoneTrialPhase.TIMED_OUT ->
                FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_trial_timeout))
            trialState.phase == MicrophoneTrialPhase.UNAVAILABLE ->
                FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_trial_unavailable), error = true)
            trialState.phase == MicrophoneTrialPhase.FAILED ->
                FeatureNotice(UiIcon.Info, stringResource(R.string.microphone_trial_failed), error = true)
            else ->
                Text(
                    stringResource(R.string.microphone_trial_inline_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }

        if (running) {
            MicrophoneLevelIndicator(
                levels = activeLevels,
                isCapturing = true,
                isTransmitting = false,
                gateThresholdDb = state.microphoneSettings.gateThresholdDb,
                onThresholdChange = onThresholdChange,
                onThresholdCommit = onThresholdCommit,
            )
        } else {
            MicrophoneTuningCapture(
                state = state,
                levels = levels,
                onPushToTalkChanged = onPushToTalkChanged,
                onMicrophoneModeChanged = onMicrophoneModeChanged,
                onThresholdChange = onThresholdChange,
                onThresholdCommit = onThresholdCommit,
            )
        }
    }
}

private fun inputDeviceLabel(type: Int?): Int =
    when (type) {
        null, AudioDeviceInfo.TYPE_UNKNOWN -> R.string.microphone_trial_input_unknown
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> R.string.microphone_trial_input_builtin
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> R.string.microphone_trial_input_bluetooth
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> R.string.microphone_trial_input_headset
        else -> R.string.microphone_trial_input_other
    }
