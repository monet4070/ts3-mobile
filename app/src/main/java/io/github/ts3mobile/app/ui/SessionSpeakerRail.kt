package io.github.ts3mobile.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.protocol.Ts3Participant

private val StageSpeakingRing = Color(0xFFFF9F76)

@Composable
internal fun SessionLiveSpeakerRail(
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
                animationSpec =
                    tween(
                        if (LocalStage.current.reduceMotion) {
                            0
                        } else if (speaking) {
                            110
                        } else {
                            140
                        },
                    ),
                label = "speakerRing",
            )
            val displayLabel = if (isOwn) stringResource(R.string.participant_self) else participant.nickname
            val actionDesc =
                if (isOwn) {
                    displayLabel
                } else {
                    stringResource(R.string.action_adjust_volume, participant.nickname)
                }
            val spokenStatus =
                when {
                    speaking -> speakingLabel
                    peerAudio.muted -> stringResource(R.string.participant_local_muted_badge)
                    participant.isInputMuted -> stringResource(R.string.participant_input_muted)
                    participant.isOutputMuted -> stringResource(R.string.participant_output_muted)
                    else -> null
                }
            Column(
                modifier =
                    Modifier
                        .widthIn(min = 58.dp, max = 68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .then(
                            if (!isOwn) {
                                Modifier.clickable(onClickLabel = actionDesc, role = Role.Button) {
                                    onSelectPeer(peerKey)
                                }
                            } else {
                                Modifier
                            },
                        )
                        .clearAndSetSemantics {
                            contentDescription = actionDesc
                            if (spokenStatus != null) stateDescription = spokenStatus
                            if (!isOwn) {
                                role = Role.Button
                                onClick(label = actionDesc) {
                                    onSelectPeer(peerKey)
                                    true
                                }
                            }
                            selected = isSelected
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
                        StageAvatar(participant, previews, Modifier.fillMaxSize())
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
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (speaking || isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (speaking || isSelected) StageInk else StageInk.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun StageAvatar(
    participant: Ts3Participant,
    previews: ServerImagePreviewScope?,
    modifier: Modifier,
) {
    val avatar = participant.avatar
    var bitmap by remember(avatar, previews) { mutableStateOf(avatar?.let { previews?.cachedAvatar(it) }) }
    LaunchedEffect(avatar, previews) {
        if (avatar != null && previews != null && bitmap == null) bitmap = previews.loadAvatar(avatar)
    }
    val thumbnail = previews?.uploadedThumbnail(avatar) ?: bitmap
    if (thumbnail == null) {
        DefaultAvatar(participant.nickname, participant.audioControlKey(), modifier)
    } else {
        Image(remember(thumbnail) { thumbnail.asImageBitmap() }, null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
    }
}
