package io.github.ts3mobile.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChannelParticipantRow(
    participant: Ts3Participant,
    isOwnClient: Boolean,
    depth: Int,
    inCurrentChannel: Boolean = false,
    isSpeaking: Boolean = participant.isTalking,
    audioSettings: ParticipantAudioSettings = ParticipantAudioSettings(),
    channelNeededTalkPower: Int = 0,
    snapshot: SessionSnapshot? = null,
    previews: ServerImagePreviewScope? = null,
    longPressManaged: Boolean = false,
    isPeeking: Boolean = false,
    isDragging: Boolean = false,
    onBoundsChanged: ((Float, Float) -> Unit)? = null,
    onOpenDetails: (() -> Unit)? = null,
    onPoke: () -> Unit,
) {
    val ancestorGuideColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val guideColor =
        if (inCurrentChannel) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
        }
    val reduced = io.github.ts3mobile.app.appearance.LocalStage.current.reduceMotion
    val rowBg by
        animateColorAsState(
            targetValue =
                when {
                    isPeeking -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.58f)
                    else -> androidx.compose.ui.graphics.Color.Transparent
                },
            animationSpec = tween(if (reduced) 0 else 140),
            label = "participant-row-bg",
        )
    val rowScale by
        animateFloatAsState(
            targetValue = if (isPeeking) 1.015f else 1f,
            animationSpec = tween(if (reduced) 0 else 140),
            label = "participant-row-scale",
        )
    val rowAlpha by
        animateFloatAsState(
            targetValue = if (isDragging) 0.42f else 1f,
            animationSpec = tween(if (reduced) 0 else 120),
            label = "participant-row-alpha",
        )
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val layout = channelParticipantIndent(depth, screenWidthDp)
    val startPadding = layout.startPaddingDp.dp
    val guideX = layout.guideXDp.dp
    val detailsLabel = stringResource(R.string.member_details_action)
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = rowScale
                scaleY = rowScale
            }
            .alpha(rowAlpha)
            .background(rowBg)
            .then(
                if (onBoundsChanged != null) {
                    Modifier.onGloballyPositioned { coords ->
                        val top = coords.positionInRoot().y
                        onBoundsChanged(top, top + coords.size.height.toFloat())
                    }
                } else {
                    Modifier
                },
            )
            .then(
                when {
                    !longPressManaged && onOpenDetails != null ->
                        Modifier.combinedClickable(
                            onClick = {},
                            onLongClick = onOpenDetails,
                            onLongClickLabel = detailsLabel,
                        )
                    longPressManaged && onOpenDetails != null ->
                        Modifier.semantics {
                            onLongClick(label = detailsLabel) {
                                onOpenDetails()
                                true
                            }
                        }
                    else -> Modifier
                },
            )
            .heightIn(min = 48.dp)
            .drawBehind {
                val stroke = 1.dp.toPx()
                val rtl = layoutDirection == LayoutDirection.Rtl
                for (level in 0 until depth) {
                    val rawAncestorX = layout.ancestorGuideXDp(level).dp.toPx()
                    if (rawAncestorX < guideX.toPx() - 2.dp.toPx()) {
                        val ancestorX = mirroredGuideX(rawAncestorX, size.width, rtl)
                        drawLine(
                            color = ancestorGuideColor,
                            start = Offset(ancestorX, 0f),
                            end = Offset(ancestorX, size.height),
                            strokeWidth = stroke,
                        )
                    }
                }
                val rawX = guideX.toPx()
                val x = mirroredGuideX(rawX, size.width, rtl)
                drawLine(
                    color = guideColor,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
                val midY = size.height / 2f
                val branchEnd =
                    guideBranchEndX(
                        guideX = rawX,
                        branchLength = layout.branchLengthDp.dp.toPx(),
                        contentLimit = startPadding.toPx() - 4.dp.toPx(),
                        width = size.width,
                        rtl = rtl,
                    )
                drawLine(
                    color = guideColor,
                    start = Offset(x, midY),
                    end = Offset(branchEnd, midY),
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
            modifier = Modifier.weight(1f).widthIn(min = 56.dp),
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
        if (!isOwnClient && (audioSettings.muted || audioSettings.volumePercent != 100)) {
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
        if (snapshot != null) {
            ParticipantGroupIconsRow(participant, snapshot, previews, maxVisible = layout.maxVisibleGroupIcons)
        }
        if (isOwnClient) {
            Box(
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.participant_self),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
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
internal fun ParticipantRoleBadge(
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

internal data class ChannelParticipantIndent(
    val startPaddingDp: Int,
    val guideXDp: Int,
    val stepDp: Int,
    val ancestorBaseDp: Int,
    val branchLengthDp: Int,
    val maxVisibleGroupIcons: Int,
) {
    fun ancestorGuideXDp(level: Int): Int = ancestorBaseDp + level * stepDp
}

/**
 * Keeps deep subchannel rows legible on 320 dp screens so participant nicknames never collapse to
 * zero width even alongside role badges and group icons.
 */
internal fun channelParticipantIndent(
    depth: Int,
    screenWidthDp: Int,
): ChannelParticipantIndent {
    val safeDepth = depth.coerceAtLeast(0)
    return if (screenWidthDp < 360) {
        val start = (34 + safeDepth * 16).coerceAtMost(98)
        ChannelParticipantIndent(
            startPaddingDp = start,
            guideXDp = (start - 20).coerceAtLeast(10),
            stepDp = 16,
            ancestorBaseDp = 10,
            branchLengthDp = 14,
            maxVisibleGroupIcons = 1,
        )
    } else if (screenWidthDp < 400) {
        val start = (48 + safeDepth * 20).coerceAtMost(128)
        ChannelParticipantIndent(
            startPaddingDp = start,
            guideXDp = (start - 26).coerceAtLeast(14),
            stepDp = 20,
            ancestorBaseDp = 14,
            branchLengthDp = 18,
            maxVisibleGroupIcons = 2,
        )
    } else {
        val start = (64 + safeDepth * 24).coerceAtMost(156)
        ChannelParticipantIndent(
            startPaddingDp = start,
            guideXDp = (start - 30).coerceAtLeast(20),
            stepDp = 24,
            ancestorBaseDp = 20,
            branchLengthDp = 20,
            maxVisibleGroupIcons = 3,
        )
    }
}
