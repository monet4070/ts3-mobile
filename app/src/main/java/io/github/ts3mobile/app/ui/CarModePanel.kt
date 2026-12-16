package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.protocol.Ts3Channel

@Composable
internal fun CarModePanel(
    state: TeamSpeakServiceState,
    telemetry: SpeakerTelemetryState,
    nowMs: Long,
    onAudioRouteSelected: (Int) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    onJoinChannel: (Int, String) -> Unit,
) {
    val currentChannelId = state.snapshot.currentChannelId
    val currentChannel = state.snapshot.channels.firstOrNull { it.id == currentChannelId }
    val onlineCount =
        remember(state.snapshot.participants, currentChannelId) {
            if (currentChannelId == null) 0 else state.snapshot.participants.count { it.channelId == currentChannelId }
        }
    var showChannelSheet by rememberSaveable { mutableStateOf(false) }
    var passwordChannel by remember(state.bookmarkConnection?.token) { mutableStateOf<Ts3Channel?>(null) }
    val compactViewport = LocalConfiguration.current.screenHeightDp < 640 || LocalDensity.current.fontScale > 1.3f

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .then(if (compactViewport) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CarQuickControlsRow(
            channelName = currentChannel?.name ?: stringResource(R.string.channel_unknown),
            audioRouting = state.audioRouting,
            onOpenChannelPicker = {
                onPushToTalkChanged(false)
                showChannelSheet = true
            },
            onAudioRouteSelected = onAudioRouteSelected,
        )
        CarTelemetrySection(telemetry = telemetry, nowMs = nowMs)
        CarPttSection(
            state = state,
            telemetry = telemetry,
            nowMs = nowMs,
            onlineCount = onlineCount,
            circleSize = if (compactViewport) 80.dp else 108.dp,
            modifier =
                if (compactViewport) {
                    Modifier.fillMaxWidth().heightIn(min = 200.dp)
                } else {
                    Modifier.fillMaxWidth().weight(1f).heightIn(min = 180.dp)
                },
            onMicrophoneModeChanged = onMicrophoneModeChanged,
            onPushToTalkChanged = onPushToTalkChanged,
        )
    }

    if (showChannelSheet) {
        CarChannelPickerSheet(
            channels = state.snapshot.channels,
            participants = state.snapshot.participants,
            currentChannelId = currentChannelId,
            switchingChannelId = state.switchingChannelId,
            onSelectChannel = { channel ->
                showChannelSheet = false
                if (channel.id != currentChannelId) {
                    if (channel.hasPassword) passwordChannel = channel else onJoinChannel(channel.id, "")
                }
            },
            onDismiss = { showChannelSheet = false },
        )
    }
    passwordChannel?.let { target ->
        ChannelPasswordDialog(
            channelName = target.name,
            onDismiss = { passwordChannel = null },
            onJoin = { password -> onJoinChannel(target.id, password) },
        )
    }
}

@Composable
private fun CarQuickControlsRow(
    channelName: String,
    audioRouting: AudioRoutingState,
    onOpenChannelPicker: () -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
) {
    val context = LocalContext.current
    val selectedRoute = audioRouting.selectedRoute
    val isBluetooth = selectedRoute.kind == AudioRouteKind.BLUETOOTH
    val nextRouteId = remember(audioRouting) { nextCarAudioRouteId(audioRouting) }
    val audioLabel = if (isBluetooth) stringResource(R.string.car_mode_bluetooth_label) else selectedRoute.resolveLabel(context)
    val audioIcon =
        when (selectedRoute.kind) {
            AudioRouteKind.BLUETOOTH -> UiIcon.Bluetooth
            AudioRouteKind.SPEAKER -> UiIcon.Volume
            else -> UiIcon.Headphones
        }
    val toggleDescription = stringResource(R.string.car_mode_toggle_audio_output)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onOpenChannelPicker,
            modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("car_channel_switcher"),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "#",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        channelName,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(6.dp))
                AppIcon(UiIcon.ChevronDown, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Surface(
            onClick = { nextRouteId?.let(onAudioRouteSelected) },
            enabled = nextRouteId != null,
            modifier =
                Modifier
                    .heightIn(min = 44.dp)
                    .widthIn(max = 156.dp)
                    .testTag("car_bluetooth_toggle")
                    .semantics {
                        contentDescription = toggleDescription
                        stateDescription = audioLabel
                    },
            shape = CircleShape,
            color = if (isBluetooth) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, if (isBluetooth) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppIcon(
                    audioIcon,
                    null,
                    Modifier.size(18.dp),
                    tint = if (isBluetooth) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    audioLabel,
                    color = if (isBluetooth) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun nextCarAudioRouteId(routing: AudioRoutingState): Int? {
    val routes = routing.routes
    if (routes.size <= 1) return null
    val selected = routing.selectedRoute
    if (selected.kind == AudioRouteKind.BLUETOOTH) {
        return routes.firstOrNull { it.kind == AudioRouteKind.SPEAKER }?.id
            ?: routes.firstOrNull { it.kind != AudioRouteKind.BLUETOOTH }?.id
    }
    routes.firstOrNull { it.kind == AudioRouteKind.BLUETOOTH }?.let { return it.id }
    val currentIndex = routes.indexOfFirst { it.id == routing.selectedRouteId }
    val nextIndex = if (currentIndex < 0) 0 else (currentIndex + 1) % routes.size
    return routes[nextIndex].id
}
