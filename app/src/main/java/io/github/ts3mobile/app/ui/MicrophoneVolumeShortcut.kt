package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import kotlin.math.roundToInt

@Composable
internal fun MicrophoneInputVolumeSlider(
    volumePercent: Int,
    onVolumeChanged: (Int) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.microphone_input_volume)
    var dragValue by remember { mutableStateOf<Float?>(null) }
    val activeValue = dragValue ?: volumePercent.toFloat()
    CapsuleSlider(
        value = activeValue,
        onValueChange = { raw ->
            dragValue = raw
            val target = raw.roundToInt().coerceIn(0, 200)
            if (target != volumePercent) onVolumeChanged(target)
        },
        onValueChangeFinished = {
            dragValue = null
            onCommit()
        },
        valueRange = 0f..200f,
        modifier = modifier.semantics { contentDescription = label },
    )
}

@Composable
internal fun MicrophoneVolumeShortcut(
    volumePercent: Int,
    preferenceStatus: MicrophonePreferenceStatus,
    onVolumeChanged: (Int) -> Unit,
    onCommit: () -> Unit,
    onRetry: () -> Unit,
    onOpen: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val openPopup = rememberImeSafePopupOpener { expanded = true }
    val currentCommit by rememberUpdatedState(onCommit)
    val readFailed = preferenceStatus == MicrophonePreferenceStatus.READ_FAILED
    val failureLabel =
        when (preferenceStatus) {
            MicrophonePreferenceStatus.READ_FAILED -> R.string.microphone_quick_volume_read_failed
            MicrophonePreferenceStatus.WRITE_FAILED -> R.string.microphone_quick_volume_unsaved
            else -> null
        }
    Box {
        Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            color =
                when {
                    failureLabel != null -> MaterialTheme.colorScheme.errorContainer
                    expanded || volumePercent != 100 -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
        ) {
            IconButton(
                onClick = {
                    onOpen()
                    openPopup()
                },
                enabled = preferenceStatus != MicrophonePreferenceStatus.LOADING,
            ) {
                AppIcon(
                    UiIcon.Sliders,
                    stringResource(R.string.microphone_quick_volume),
                    tint =
                        when {
                            failureLabel != null -> MaterialTheme.colorScheme.error
                            expanded || volumePercent != 100 -> MaterialTheme.colorScheme.primary
                            preferenceStatus == MicrophonePreferenceStatus.LOADING ->
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        }
        if (expanded) {
            SessionSheet(stringResource(R.string.microphone_quick_volume), { expanded = false }) {
                DisposableEffect(Unit) { onDispose { currentCommit() } }
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (preferenceStatus == MicrophonePreferenceStatus.LOADING) {
                        Text(stringResource(R.string.microphone_preferences_loading))
                    } else if (!readFailed) {
                        Text(
                            stringResource(R.string.microphone_quick_volume_percent, volumePercent),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            MicrophoneInputVolumeSlider(volumePercent, onVolumeChanged, onCommit, Modifier.fillMaxWidth())
                        }
                        OutlinedButton(onClick = {
                            onVolumeChanged(100)
                            onCommit()
                        }, enabled = volumePercent != 100) {
                            Text(stringResource(R.string.stage_reset_gain))
                        }
                    }
                    if (failureLabel != null) {
                        Text(stringResource(failureLabel), color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry_control)) }
                    }
                }
            }
        }
    }
}
