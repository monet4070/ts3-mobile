package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode

@Composable
internal fun MicrophoneControl(
    mode: MicrophoneMode,
    isTransmitting: Boolean,
    captureDeferred: Boolean,
    isCapturing: Boolean = false,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    microphoneVolumeShortcut: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MicrophoneModeSelector(mode, onMicrophoneModeChanged)

            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when (mode) {
                    MicrophoneMode.PUSH_TO_TALK ->
                        PushToTalkButton(
                            isTransmitting = isTransmitting,
                            onPushToTalkChanged = onPushToTalkChanged,
                        )

                    MicrophoneMode.OFF,
                    MicrophoneMode.CONTINUOUS,
                    MicrophoneMode.VOLUME_GATE,
                    ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(16.dp),
                            color =
                                if (isTransmitting) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                            contentColor =
                                if (isTransmitting) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            ) {
                                AppIcon(
                                    icon = if (mode == MicrophoneMode.OFF) UiIcon.MicOff else UiIcon.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint =
                                        if (isTransmitting) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                )
                                Text(
                                    text =
                                        stringResource(
                                            if (mode == MicrophoneMode.OFF) {
                                                R.string.microphone_state_off
                                            } else if (isTransmitting && mode == MicrophoneMode.VOLUME_GATE) {
                                                R.string.microphone_talking
                                            } else if (isTransmitting) {
                                                R.string.microphone_state_continuous
                                            } else if (mode == MicrophoneMode.VOLUME_GATE && isCapturing) {
                                                R.string.microphone_state_listening
                                            } else if (captureDeferred) {
                                                R.string.microphone_state_deferred
                                            } else {
                                                R.string.microphone_state_starting
                                            },
                                        ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                }
            }

            microphoneVolumeShortcut()
        }
    }
}

@Composable
internal fun PushToTalkButton(
    isTransmitting: Boolean,
    onPushToTalkChanged: (Boolean) -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val currentPushToTalkChanged by rememberUpdatedState(onPushToTalkChanged)
    val active = pressed || isTransmitting
    val talkDescription =
        stringResource(if (active) R.string.microphone_talking else R.string.microphone_push_to_talk)

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = talkDescription
                    onClick {
                        onPushToTalkChanged(!isTransmitting)
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        pressed = true
                        currentPushToTalkChanged(true)
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            pressed = false
                            currentPushToTalkChanged(false)
                        }
                    }
                },
        shape = RoundedCornerShape(16.dp),
        color = if (active) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        contentColor = if (active) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 0.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            AppIcon(
                icon = UiIcon.Mic,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                talkDescription,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
