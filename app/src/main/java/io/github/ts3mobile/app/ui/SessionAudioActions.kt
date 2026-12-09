package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
internal fun SessionAudioActions(
    state: TeamSpeakServiceState,
    onPlaybackMutedChange: (Boolean) -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenPresence: () -> Unit,
    onDarkStage: Boolean = true,
) {
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val iconColor =
        if (onDarkStage) {
            Color(0xFFFAF6F0).copy(alpha = 0.84f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val muteTint =
        if (state.playbackMuted) {
            if (onDarkStage) Color(0xFFFF8A80) else MaterialTheme.colorScheme.error
        } else {
            iconColor
        }
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, bottom = 4.dp).guideAnchor(GuideAnchor.OUTPUT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { AudioRouteMenu(state.audioRouting, onAudioRouteSelected, onDarkStage) }
        IconButton(onClick = onOpenSearch, enabled = connected) {
            AppIcon(UiIcon.Search, stringResource(R.string.discovery_title), Modifier.size(20.dp), tint = iconColor)
        }
        AwayStatusButton(state.presence, connected, onOpenPresence, onDarkStage = onDarkStage)
        IconButton(onClick = { onPlaybackMutedChange(!state.playbackMuted) }) {
            AppIcon(
                if (state.playbackMuted) UiIcon.VolumeOff else UiIcon.Volume,
                stringResource(if (state.playbackMuted) R.string.action_unmute_playback else R.string.action_mute_playback),
                Modifier.size(20.dp),
                tint = muteTint,
            )
        }
    }
}

@Composable
private fun AudioRouteMenu(
    routing: AudioRoutingState,
    onRouteSelected: (Int) -> Unit,
    onDarkStage: Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = routing.selectedRoute.resolveLabel(LocalContext.current)
    val routeDescription = stringResource(R.string.action_select_audio_device, label)
    val containerColor =
        if (onDarkStage) {
            Color.White.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        }
    val contentColor =
        if (onDarkStage) {
            Color(0xFFFAF6F0)
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        }
    Box {
        Surface(
            modifier =
                Modifier
                    .clip(CircleShape)
                    .semantics { contentDescription = routeDescription }
                    .clickable(role = Role.Button) { expanded = true }
                    .heightIn(min = 34.dp),
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(UiIcon.Headphones, null, Modifier.size(15.dp), tint = contentColor)
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(4.dp))
                AppIcon(UiIcon.ChevronDown, null, Modifier.size(13.dp), tint = contentColor.copy(alpha = 0.78f))
            }
        }
        val menuBg = if (onDarkStage) StageMenuBackground else MaterialTheme.colorScheme.surfaceContainer
        val menuBorder = if (onDarkStage) StageMenuBorder else MaterialTheme.colorScheme.outlineVariant
        val itemInk = if (onDarkStage) StageInk else MaterialTheme.colorScheme.onSurface
        val checkTint = if (onDarkStage) StageAccent else MaterialTheme.colorScheme.primary
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = UnifiedMenuShape,
            containerColor = menuBg,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, menuBorder),
        ) {
            routing.routes.forEach { route ->
                val selected = route.id == routing.selectedRouteId
                DropdownMenuItem(
                    text = {
                        Text(
                            route.resolveLabel(LocalContext.current),
                            color = if (selected) checkTint else itemInk,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        expanded = false
                        onRouteSelected(route.id)
                    },
                    leadingIcon = {
                        if (selected) AppIcon(UiIcon.Check, null, tint = checkTint) else Spacer(Modifier.size(20.dp))
                    },
                )
            }
        }
    }
}
