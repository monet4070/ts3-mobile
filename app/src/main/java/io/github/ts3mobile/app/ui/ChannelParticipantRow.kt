package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.protocol.Ts3Participant

@Composable
internal fun ChannelParticipantRow(
    participant: Ts3Participant,
    isOwnClient: Boolean,
    depth: Int,
    inCurrentChannel: Boolean = false,
    isSpeaking: Boolean = participant.isTalking,
    audioSettings: ParticipantAudioSettings = ParticipantAudioSettings(),
    channelNeededTalkPower: Int = 0,
    onPoke: () -> Unit,
) {
    val ancestorGuideColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val guideColor =
        if (inCurrentChannel) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
        }
    val startPadding = (84 + depth * 32).coerceAtMost(200).dp
    val guideX = (50 + depth * 32).coerceAtMost(166).dp
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .drawBehind {
                val stroke = 1.dp.toPx()
                for (level in 0 until depth) {
                    val ancestorX = (25 + level * 32).coerceAtMost(137).dp.toPx()
                    drawLine(
                        color = ancestorGuideColor,
                        start = Offset(ancestorX, 0f),
                        end = Offset(ancestorX, size.height),
                        strokeWidth = stroke,
                    )
                }
                val x = guideX.toPx()
                drawLine(
                    color = guideColor,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
                val midY = size.height / 2f
                drawLine(
                    color = guideColor,
                    start = Offset(x, midY),
                    end = Offset(x + 22.dp.toPx(), midY),
                    strokeWidth = stroke,
                )
            }
            .padding(start = startPadding, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSpeaking) {
            SpeakingWaveIcon(
                contentDescription = stringResource(R.string.participant_talking),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp),
            )
        } else {
            AppIcon(
                icon =
                    when {
                        participant.isInputMuted -> UiIcon.MicOff
                        participant.isOutputMuted -> UiIcon.VolumeOff
                        else -> UiIcon.User
                    },
                contentDescription =
                    when {
                        participant.isInputMuted -> stringResource(R.string.participant_input_muted)
                        participant.isOutputMuted -> stringResource(R.string.participant_output_muted)
                        else -> null
                    },
                modifier = Modifier.size(17.dp),
                tint =
                    if (participant.isInputMuted || participant.isOutputMuted) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (participant.isAway) stringResource(R.string.participant_away_name, participant.nickname) else participant.nickname,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isSpeaking || isOwnClient) FontWeight.SemiBold else FontWeight.Normal,
            color =
                when {
                    isSpeaking || isOwnClient -> MaterialTheme.colorScheme.onSurface
                    inCurrentChannel -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ParticipantRoleBadge(participant, channelNeededTalkPower)
        if (isOwnClient) {
            Text(
                stringResource(R.string.participant_self),
                modifier = Modifier.padding(end = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            if (audioSettings.muted || audioSettings.volumePercent != 100) {
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color =
                        if (audioSettings.muted) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                    contentColor =
                        if (audioSettings.muted) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (audioSettings.muted) {
                            AppIcon(
                                icon = UiIcon.VolumeOff,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text = stringResource(R.string.participant_local_muted_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        } else {
                            Text(
                                text = "${audioSettings.volumePercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            val description = stringResource(R.string.poke_participant, participant.nickname)
            IconButton(
                onClick = onPoke,
                modifier = Modifier.size(48.dp),
            ) {
                AppIcon(UiIcon.Poke, description, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ParticipantRoleBadge(
    participant: Ts3Participant,
    channelNeededTalkPower: Int,
) {
    val labelRes =
        when {
            participant.talkRequest -> R.string.participant_badge_talk_request
            participant.isPrioritySpeaker -> R.string.participant_badge_priority
            channelNeededTalkPower > 0 && participant.isTalker -> R.string.participant_badge_talker
            else -> return
        }
    Spacer(Modifier.width(6.dp))
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
        contentColor = MaterialTheme.colorScheme.primary,
    ) {
        Text(
            text = stringResource(labelRes),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
