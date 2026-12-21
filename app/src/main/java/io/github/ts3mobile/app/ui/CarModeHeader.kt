package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
internal fun CarModeHeader(
    state: TeamSpeakServiceState,
    landscape: Boolean,
    onLeft: Boolean,
    trigger: CarPttTriggerMode,
    onBack: () -> Unit,
    onSwap: () -> Unit,
    onMode: () -> Unit,
    onOutput: () -> Unit,
    onMute: () -> Unit,
) {
    val routing = state.audioRouting
    val muted = state.playbackMuted || routing.safetyMuted
    val route = routing.selectedRoute.kind
    val bluetooth = route == AudioRouteKind.BLUETOOTH
    val device = stringResource(if (bluetooth) R.string.car_mode_bluetooth_label else route.labelId())
    val mode = stringResource(if (trigger == CarPttTriggerMode.TAP_TO_TOGGLE) R.string.car_mode_tap else R.string.car_mode_hold)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 380.dp || LocalDensity.current.fontScale > 1.25f
        val compact = maxWidth < 345.dp || LocalDensity.current.fontScale > 1.45f
        Row(
            Modifier.fillMaxWidth().height(if (landscape && maxWidth < 700.dp) 50.dp else 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 2.dp else 4.dp),
        ) {
            IconButton(onBack, Modifier.testTag("car_mode_back")) {
                AppIcon(
                    UiIcon.ArrowRight,
                    stringResource(R.string.car_mode_exit),
                    Modifier.size(23.dp).rotate(if (LocalLayoutDirection.current == LayoutDirection.Ltr) 180f else 0f),
                    StageInk,
                )
            }
            Column(Modifier.weight(1f)) {
                val connected = state.status.phase == ConnectionPhase.CONNECTED
                val server = state.serverLabel.orEmpty()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).background(if (connected) Color(0xFF86D697) else Color(0xFFEDBE6B), CircleShape))
                    Text(
                        stringResource(if (connected) R.string.car_mode_title else R.string.status_reconnecting),
                        Modifier.semantics { heading() },
                        fontSize = if (narrow) 14.sp else 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (landscape && server.isNotBlank() && this@BoxWithConstraints.maxWidth > 580.dp) {
                        Text(
                            "·  $server",
                            color = StageInk.copy(alpha = 0.8f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!landscape && server.isNotBlank() && LocalDensity.current.fontScale <= 1.25f) {
                    Text(server, color = StageInk.copy(alpha = 0.8f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (landscape) {
                val swap = stringResource(if (onLeft) R.string.car_mode_move_right else R.string.car_mode_move_left)
                Row(
                    Modifier.height(48.dp).widthIn(min = 48.dp).testTag("car_swap").clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onSwap).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_car_swap), swap, Modifier.size(18.dp), StageInk)
                    if (!narrow) {
                        Text(
                            stringResource(R.string.car_mode_swap),
                            color = StageInk,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            CarHeaderButton(
                label = if (compact) null else device,
                description = stringResource(R.string.action_select_audio_device, device),
                highlighted = bluetooth || routing.safetyMuted,
                modifier = Modifier.testTag("car_bluetooth_toggle"),
                onClick = onOutput,
            ) { tint ->
                AppIcon(if (routing.safetyMuted) UiIcon.VolumeOff else route.carIcon(), null, Modifier.size(18.dp), tint)
            }
            CarHeaderButton(
                label = mode,
                description = stringResource(R.string.car_mode_ptt_mode) + ", " + mode,
                highlighted = false,
                modifier = Modifier.testTag("car_trigger"),
                onClick = onMode,
            ) { tint ->
                if (!narrow) Icon(painterResource(R.drawable.ic_car_touch), null, Modifier.size(17.dp), tint)
            }
            IconButton(onMute, Modifier.testTag("car_playback_mute")) {
                val action =
                    when {
                        routing.safetyMuted -> R.string.notification_check_route
                        muted -> R.string.car_mode_resume
                        else -> R.string.car_mode_mute
                    }
                AppIcon(
                    if (muted) UiIcon.VolumeOff else UiIcon.Volume,
                    stringResource(action),
                    Modifier.size(22.dp),
                    if (muted) StageMutedRed else StageInk,
                )
            }
        }
    }
}

@Composable
private fun CarHeaderButton(
    label: String?,
    description: String,
    highlighted: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val tint = if (highlighted) Color(0xFFFFCFB5) else StageInk
    Box(
        modifier.height(48.dp).widthIn(min = 48.dp, max = 112.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = if (highlighted) Color(0x42F19B74) else Color(0x1AFFFDF7),
            border = BorderStroke(1.dp, tint.copy(alpha = if (highlighted) 0.48f else 0.22f)),
        ) {
            Row(
                Modifier.height(36.dp).widthIn(min = 46.dp).padding(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                icon(tint)
                if (label != null) {
                    Text(
                        label,
                        color = tint,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

internal fun AudioRouteKind.carIcon(): UiIcon =
    when (this) {
        AudioRouteKind.BLUETOOTH -> UiIcon.Bluetooth
        AudioRouteKind.SPEAKER -> UiIcon.Volume
        else -> UiIcon.Headphones
    }
