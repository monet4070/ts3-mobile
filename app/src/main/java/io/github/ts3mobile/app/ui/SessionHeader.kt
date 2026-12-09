package io.github.ts3mobile.app.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3Participant
import kotlin.math.abs
import kotlin.math.roundToInt

private val LightStageBackground = Color(0xFF231E19)
private val DarkStageBackground = Color(0xFF14110E)
internal val StageInk = Color(0xFFFAF6F0)
internal val StageAccent = Color(0xFFEE8964)
private val StageSpeakingRing = Color(0xFFFF9F76)
private val StageDisconnectInk = Color(0xFFFFD6C6)
private val StageMutedRed = Color(0xFFF97066)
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

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(stageBg)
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
                            style = MaterialTheme.typography.titleMedium,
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
                            color = StageInk.copy(alpha = 0.64f),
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
            SessionAudioActions(state, onPlaybackMutedChange, onAudioRouteSelected, onOpenSearch, onOpenPresence, onDarkStage = true)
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

@Composable
private fun SessionLiveSpeakerRail(
    state: TeamSpeakServiceState,
    participants: List<Ts3Participant>,
    stageBg: Color,
    selectedPeerKey: String?,
    previews: ServerImagePreviewScope?,
    onSelectPeer: (String) -> Unit,
) {
    val ownClientId = state.snapshot.ownClientId
    val speakingLabel = stringResource(R.string.participant_talking)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        participants.forEach { participant ->
            val isOwn = participant.id == ownClientId
            val peerKey = participant.audioControlKey()
            val peerAudio = if (isOwn) ParticipantAudioSettings() else state.participantAudioSettings[peerKey] ?: ParticipantAudioSettings()
            val isSelected = !isOwn && peerKey == selectedPeerKey
            val speaking = state.isParticipantSpeaking(participant)
            val speakingProgress by animateFloatAsState(
                targetValue = if (speaking) 1f else 0f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
                label = "speakerRing",
            )
            val displayLabel = if (isOwn) stringResource(R.string.participant_self) else participant.nickname
            val actionDesc =
                if (isOwn) {
                    displayLabel
                } else {
                    stringResource(R.string.action_adjust_volume, participant.nickname)
                }
            val avatar = participant.avatar
            var avatarBitmap by remember(avatar, previews) {
                mutableStateOf(avatar?.let { previews?.cachedAvatar(it) })
            }
            LaunchedEffect(avatar, previews) {
                if (avatar != null && previews != null && avatarBitmap == null) {
                    avatarBitmap = previews.loadAvatar(avatar)
                }
            }

            Column(
                modifier =
                    Modifier
                        .widthIn(min = 58.dp, max = 68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .then(if (!isOwn) Modifier.clickable { onSelectPeer(peerKey) } else Modifier)
                        .clearAndSetSemantics {
                            contentDescription = actionDesc
                            if (speaking) stateDescription = speakingLabel
                            if (!isOwn) role = Role.Button
                        },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(56.dp)
                            .drawBehind {
                                if (speakingProgress > 0.01f) {
                                    val baseRadius = 24.dp.toPx()
                                    drawCircle(
                                        color = StageAccent.copy(alpha = 0.36f * speakingProgress),
                                        radius = baseRadius + 3.5.dp.toPx() * speakingProgress,
                                        style = Stroke(width = (3.5.dp.toPx() * speakingProgress).coerceAtLeast(1f)),
                                    )
                                    drawCircle(
                                        color = StageSpeakingRing.copy(alpha = speakingProgress.coerceIn(0f, 1f)),
                                        radius = baseRadius + 1.4.dp.toPx() * speakingProgress,
                                        style = Stroke(width = 2.4.dp.toPx()),
                                    )
                                } else if (isSelected) {
                                    drawCircle(
                                        color = StageInk.copy(alpha = 0.72f),
                                        radius = 25.dp.toPx(),
                                        style = Stroke(width = 2.dp.toPx()),
                                    )
                                }
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(46.dp)
                                .graphicsLayer {
                                    val scale = 1f + 0.04f * speakingProgress
                                    scaleX = scale
                                    scaleY = scale
                                }
                                .clip(CircleShape)
                                .background(
                                    if (speaking) {
                                        StageAccent.copy(alpha = 0.28f)
                                    } else {
                                        Color.White.copy(alpha = 0.12f)
                                    },
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val thumbnail = previews?.uploadedThumbnail(avatar) ?: avatarBitmap
                        if (thumbnail != null) {
                            Image(
                                bitmap = remember(thumbnail) { thumbnail.asImageBitmap() },
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                text = speakerInitials(participant.nickname),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (speaking) StageDisconnectInk else StageInk,
                                maxLines = 1,
                            )
                        }
                    }
                    if (!isOwn && (peerAudio.muted || peerAudio.volumePercent != 100)) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(if (peerAudio.muted) Color(0xFF47201E) else Color(0xFF4D2F22))
                                    .border(1.dp, stageBg, RoundedCornerShape(7.dp))
                                    .padding(horizontal = if (peerAudio.muted) 3.dp else 4.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (peerAudio.muted) {
                                AppIcon(
                                    icon = UiIcon.VolumeOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(10.dp),
                                    tint = StageMutedRed,
                                )
                            } else {
                                Text(
                                    text = "${peerAudio.volumePercent}%",
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = StageDisconnectInk,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (participant.isInputMuted || participant.isOutputMuted) {
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(2.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(stageBg)
                                    .border(1.5.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppIcon(
                                icon = if (participant.isInputMuted) UiIcon.MicOff else UiIcon.VolumeOff,
                                contentDescription = null,
                                modifier = Modifier.size(10.dp),
                                tint = StageMutedRed,
                            )
                        }
                    }
                }
                Text(
                    text = displayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (speaking || isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (speaking || isSelected) StageInk else StageInk.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StagePillVolumeBar(
    peerKey: String,
    nickname: String,
    muted: Boolean,
    volumePercent: Int,
    onMutedToggle: () -> Unit,
    onVolumeChanged: (Int) -> Unit,
) {
    val currentOnVolumeChanged by rememberUpdatedState(onVolumeChanged)
    var dragFraction by remember(peerKey) { mutableStateOf<Float?>(null) }
    val activeFraction = dragFraction ?: (volumePercent / 200f).coerceIn(0f, 1f)
    val displayPercent = dragFraction?.let { (it * 200f).roundToInt().coerceIn(0, 200) } ?: volumePercent
    val muteDescription =
        stringResource(
            if (muted) R.string.action_unmute_participant else R.string.action_mute_participant,
            nickname,
        )
    val volumeDescription = stringResource(R.string.action_adjust_volume, nickname)
    val fillBrush = remember { Brush.horizontalGradient(listOf(Color(0xFFD96B43), StageAccent)) }
    val mutedFillColor = remember { Color.White.copy(alpha = 0.22f) }

    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.08f),
        contentColor = StageInk,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier =
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onMutedToggle),
                shape = RoundedCornerShape(10.dp),
                color = if (muted) StageMutedRed.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.11f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    AppIcon(
                        icon = if (muted) UiIcon.VolumeOff else UiIcon.Volume,
                        contentDescription = muteDescription,
                        modifier = Modifier.size(18.dp),
                        tint = if (muted) StageMutedRed else StageInk,
                    )
                }
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.12f))
                        .drawBehind {
                            if (activeFraction > 0f) {
                                val width = size.width * activeFraction
                                val radius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                                if (muted) {
                                    drawRoundRect(
                                        color = mutedFillColor,
                                        size = Size(width, size.height),
                                        cornerRadius = radius,
                                    )
                                } else {
                                    drawRoundRect(
                                        brush = fillBrush,
                                        size = Size(width, size.height),
                                        cornerRadius = radius,
                                    )
                                }
                            }
                        }
                        .semantics {
                            contentDescription = volumeDescription
                            setProgress { target ->
                                currentOnVolumeChanged(target.roundToInt().coerceIn(0, 200))
                                true
                            }
                        }
                        .pointerInput(peerKey) {
                            var lastTapTime = 0L
                            var lastTapX = 0f
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val width = size.width.toFloat()
                                if (width <= 0f) return@awaitEachGesture
                                val pointerId = down.id
                                val startX = down.position.x
                                val doubleTapWindow = viewConfiguration.doubleTapTimeoutMillis
                                val tapSlop = viewConfiguration.touchSlop
                                val doubleTapCandidate =
                                    down.uptimeMillis - lastTapTime <= doubleTapWindow &&
                                        abs(startX - lastTapX) <= tapSlop * 2f
                                var moved = false
                                var lastEmitted = -1

                                fun emitAt(x: Float) {
                                    val fraction = (x / width).coerceIn(0f, 1f)
                                    dragFraction = fraction
                                    val percent = (fraction * 200f).roundToInt().coerceIn(0, 200)
                                    if (percent != lastEmitted) {
                                        lastEmitted = percent
                                        currentOnVolumeChanged(percent)
                                    }
                                }

                                if (!doubleTapCandidate) {
                                    emitAt(startX)
                                }
                                down.consume()
                                var upTime = down.uptimeMillis
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) {
                                        upTime = change.uptimeMillis
                                        change.consume()
                                        break
                                    }
                                    if (!moved && abs(change.position.x - startX) > tapSlop * 0.5f) {
                                        moved = true
                                    }
                                    if (moved || !doubleTapCandidate) {
                                        emitAt(change.position.x)
                                    }
                                    change.consume()
                                }
                                dragFraction = null
                                if (!moved && doubleTapCandidate) {
                                    lastTapTime = 0L
                                    currentOnVolumeChanged(100)
                                } else if (!moved) {
                                    lastTapTime = upTime
                                    lastTapX = startX
                                } else {
                                    lastTapTime = 0L
                                }
                            }
                        },
            ) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .width(1.5.dp)
                            .height(16.dp)
                            .background(Color.White.copy(alpha = 0.32f), RoundedCornerShape(1.dp)),
                )
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = nickname,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "$displayPercent%",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun speakerInitials(nickname: String): String {
    val trimmed = nickname.trim()
    if (trimmed.isEmpty()) return "?"
    val ascii = trimmed.all { it.code < 128 }
    return if (ascii) trimmed.take(2) else trimmed.take(1)
}
