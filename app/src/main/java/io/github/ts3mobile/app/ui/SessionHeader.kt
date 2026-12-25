package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.protocol.ConnectionPhase

private val LightStageBackground = Color(0xFF231E19)
private val DarkStageBackground = Color(0xFF14110E)
internal val StageInk = Color(0xFFFAF6F0)
internal val StageAccent = Color(0xFFEE8964)
internal val StageDisconnectInk = Color(0xFFFFD6C6)
internal val StageMutedRed = Color(0xFFF97066)
internal val StageMenuBackground = Color(0xFF2C261F)
internal val StageMenuBorder = Color(0xFF473E34)
internal val UnifiedMenuShape = RoundedCornerShape(16.dp)

@Composable
internal fun sessionStageBackground(): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) DarkStageBackground else LightStageBackground

@Composable
internal fun SessionHeader(
    state: TeamSpeakServiceState,
    onDisconnect: () -> Unit,
    onPlaybackMutedChange: (Boolean) -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
    onReviewOutput: () -> Unit,
    compact: Boolean = false,
    showSpeakers: Boolean = false,
    onParticipantMutedChange: (String, Boolean) -> Unit = { _, _ -> },
    onParticipantVolumeChange: (String, Int) -> Unit = { _, _ -> },
    previews: ServerImagePreviewScope? = null,
    onOpenSearch: () -> Unit = {},
    onOpenPresence: () -> Unit = {},
    moreMenu: @Composable () -> Unit = {},
) {
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val stageBg = sessionStageBackground()
    val fontScale = LocalDensity.current.fontScale
    val titleStyle = if (compact || fontScale > 1.3f) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
    val currentChannelId = state.snapshot.currentChannelId
    val currentPeers =
        remember(state.snapshot.participants, currentChannelId) {
            if (currentChannelId == null) {
                emptyList()
            } else {
                state.snapshot.participants.filter { it.channelId == currentChannelId }
            }
        }
    var activePeerKey by remember(currentChannelId) { mutableStateOf<String?>(null) }
    val activePeer =
        currentPeers.firstOrNull {
            it.id != state.snapshot.ownClientId && it.audioControlKey() == activePeerKey
        }
    LaunchedEffect(activePeer?.id, activePeer?.uniqueIdentifier, currentChannelId, state.bookmarkConnection?.token) {
        if (activePeer == null) activePeerKey = null
    }

    Box(Modifier.fillMaxWidth().background(stageBg)) {
        if (showSpeakers && !compact) StageArtwork(Modifier.matchParentSize())
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (compact) 8.dp else 12.dp),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showPowerIcon = maxWidth >= 360.dp && fontScale <= 1.3f
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 4.dp, top = if (compact) 4.dp else 8.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(8.dp)
                                        .background(
                                            if (connected) StageAccent else MaterialTheme.colorScheme.tertiary,
                                            CircleShape,
                                        ),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                state.serverLabel.orEmpty(),
                                style = titleStyle,
                                fontWeight = FontWeight.Bold,
                                color = StageInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!compact) {
                            Text(
                                listOf(
                                    pluralStringResource(
                                        R.plurals.connected_channel_count,
                                        state.snapshot.channels.size,
                                        state.snapshot.channels.size,
                                    ),
                                    pluralStringResource(
                                        R.plurals.connected_online_count,
                                        state.snapshot.participants.size,
                                        state.snapshot.participants.size,
                                    ),
                                ).joinToString(" · "),
                                modifier = Modifier.padding(start = 16.dp, top = 1.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = StageInk.copy(alpha = 0.88f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    FilledTonalButton(
                        onClick = onDisconnect,
                        modifier = Modifier.guideAnchor(GuideAnchor.DISCONNECT),
                        colors =
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = StageAccent.copy(alpha = 0.22f),
                                contentColor = StageDisconnectInk,
                            ),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        if (showPowerIcon) {
                            AppIcon(UiIcon.Power, null, Modifier.size(15.dp), tint = StageDisconnectInk)
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            stringResource(R.string.action_disconnect),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    moreMenu()
                }
            }
            if (!compact) {
                SessionAudioActions(state, onPlaybackMutedChange, onAudioRouteSelected, onReviewOutput, onOpenSearch, onOpenPresence)
            }
            if (!compact && showSpeakers && currentPeers.isNotEmpty() && fontScale <= 1.3f) {
                SessionLiveSpeakerRail(
                    state = state,
                    participants = currentPeers,
                    stageBg = stageBg,
                    selectedPeerKey = activePeer?.audioControlKey(),
                    previews = previews,
                    onSelectPeer = { key -> activePeerKey = if (activePeerKey == key) null else key },
                )
                if (activePeer != null) {
                    val peerKey = activePeer.audioControlKey()
                    val settings = state.participantAudioSettings[peerKey] ?: ParticipantAudioSettings()
                    SessionSheet(activePeer.nickname, { activePeerKey = null }) {
                        StagePillVolumeBar(
                            peerKey = peerKey,
                            nickname = activePeer.nickname,
                            muted = settings.muted,
                            volumePercent = settings.volumePercent,
                            onMutedToggle = { onParticipantMutedChange(peerKey, !settings.muted) },
                            onVolumeChanged = { onParticipantVolumeChange(peerKey, it) },
                        )
                    }
                }
            }
        }
    }
}
