package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import kotlin.math.roundToInt

internal enum class ChannelMemberPressPhase { IDLE, PEEKING, DRAGGING }

internal data class ChannelDropBand(
    val channelId: Int,
    val topY: Float,
    val bottomY: Float,
)

internal data class ParticipantHitBand(
    val participant: Ts3Participant,
    val topY: Float,
    val bottomY: Float,
)

internal fun resolveDropChannelId(
    pointerY: Float,
    bands: Collection<ChannelDropBand>,
): Int? = bands.firstOrNull { pointerY >= it.topY && pointerY <= it.bottomY }?.channelId

internal fun resolveHitParticipant(
    pointerY: Float,
    bands: Collection<ParticipantHitBand>,
): Ts3Participant? = bands.firstOrNull { pointerY >= it.topY && pointerY <= it.bottomY }?.participant

internal fun computeDragAutoScrollDelta(
    localPointerY: Float,
    viewportHeight: Float,
    edgeZonePx: Float,
    maxStepPx: Float,
): Float {
    if (viewportHeight <= 0f || edgeZonePx <= 0f || maxStepPx <= 0f) return 0f
    return when {
        localPointerY < edgeZonePx -> {
            val ratio = ((edgeZonePx - localPointerY) / edgeZonePx).coerceIn(0f, 1f)
            -maxStepPx * ratio
        }
        localPointerY > viewportHeight - edgeZonePx -> {
            val ratio = ((localPointerY - (viewportHeight - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
            maxStepPx * ratio
        }
        else -> 0f
    }
}

internal class ChannelDragMoveState {
    var activeParticipant by mutableStateOf<Ts3Participant?>(null)
        private set
    var phase by mutableStateOf(ChannelMemberPressPhase.IDLE)
        private set
    var pressRootY by mutableFloatStateOf(0f)
        private set
    var pointerRootY by mutableFloatStateOf(0f)
        private set
    var hoveredChannelId by mutableStateOf<Int?>(null)
        private set

    val peekingParticipant: Ts3Participant?
        get() = activeParticipant.takeIf { phase == ChannelMemberPressPhase.PEEKING }

    val draggingParticipant: Ts3Participant?
        get() = activeParticipant.takeIf { phase == ChannelMemberPressPhase.DRAGGING }

    private val channelBands = LinkedHashMap<Int, ChannelDropBand>()
    private val participantBands = LinkedHashMap<Int, ParticipantHitBand>()

    fun recordChannelBand(
        channelId: Int,
        topY: Float,
        bottomY: Float,
    ) {
        channelBands[channelId] = ChannelDropBand(channelId, topY, bottomY)
        if (phase == ChannelMemberPressPhase.DRAGGING) {
            hoveredChannelId = resolveDropChannelId(pointerRootY, channelBands.values)
        }
    }

    fun removeChannelBand(channelId: Int) {
        channelBands.remove(channelId)
    }

    fun recordParticipantBand(
        participant: Ts3Participant,
        topY: Float,
        bottomY: Float,
    ) {
        participantBands[participant.id] = ParticipantHitBand(participant, topY, bottomY)
    }

    fun removeParticipantBand(participantId: Int) {
        participantBands.remove(participantId)
    }

    fun hitParticipantAt(rootY: Float): Ts3Participant? = resolveHitParticipant(rootY, participantBands.values)

    fun beginPeek(
        participant: Ts3Participant,
        rootY: Float,
    ) {
        activeParticipant = participant
        phase = ChannelMemberPressPhase.PEEKING
        pressRootY = rootY
        pointerRootY = rootY
        hoveredChannelId = null
    }

    fun beginDrag(
        participant: Ts3Participant,
        rootY: Float,
    ) {
        activeParticipant = participant
        phase = ChannelMemberPressPhase.DRAGGING
        pressRootY = rootY
        pointerRootY = rootY
        hoveredChannelId = resolveDropChannelId(rootY, channelBands.values)
    }

    fun promoteToDrag(rootY: Float) {
        if (activeParticipant == null) return
        phase = ChannelMemberPressPhase.DRAGGING
        pointerRootY = rootY
        hoveredChannelId = resolveDropChannelId(rootY, channelBands.values)
    }

    fun updatePointer(rootY: Float) {
        pointerRootY = rootY
        if (phase == ChannelMemberPressPhase.DRAGGING) {
            hoveredChannelId = resolveDropChannelId(rootY, channelBands.values)
        }
    }

    fun refreshHoveredChannel() {
        if (phase == ChannelMemberPressPhase.DRAGGING) {
            hoveredChannelId = resolveDropChannelId(pointerRootY, channelBands.values)
        }
    }

    fun finishPeek(): Ts3Participant? {
        val target = peekingParticipant
        cancelDrag()
        return target
    }

    fun finishDrag(): Int? {
        val target = if (phase == ChannelMemberPressPhase.DRAGGING) hoveredChannelId else null
        cancelDrag()
        return target
    }

    fun cancelDrag() {
        activeParticipant = null
        phase = ChannelMemberPressPhase.IDLE
        hoveredChannelId = null
    }
}

@Composable
internal fun MemberPeekPreviewCard(
    participant: Ts3Participant,
    isOwnClient: Boolean,
    audioSettings: ParticipantAudioSettings,
    snapshot: SessionSnapshot,
    previews: ServerImagePreviewScope?,
    dragMoveEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val channelName = snapshot.channels.firstOrNull { it.id == participant.channelId }?.name
    val avatarBitmap = participant.avatar?.let { previews?.cachedAvatar(it) }?.takeIf { !it.isRecycled }

    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Surface(
                    modifier = Modifier.width(36.dp).height(4.dp),
                    shape = RoundedCornerShape(2.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                ) {}
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            AppIcon(
                                UiIcon.User,
                                null,
                                Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = participant.nickname,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ParticipantGroupIconsRow(participant, snapshot, previews)
                    }
                    if (!channelName.isNullOrBlank()) {
                        Text(
                            text = channelName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!isOwnClient && (audioSettings.muted || audioSettings.volumePercent != 100)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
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
                        Text(
                            text =
                                if (audioSettings.muted) {
                                    stringResource(R.string.participant_local_muted_badge)
                                } else {
                                    "${audioSettings.volumePercent}%"
                                },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppIcon(
                        icon = if (dragMoveEnabled) UiIcon.ArrowRight else UiIcon.Info,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text =
                            stringResource(
                                if (dragMoveEnabled) R.string.member_peek_hint_admin else R.string.member_peek_hint_basic,
                            ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ChannelDragFloatingPill(
    participant: Ts3Participant,
    targetChannelName: String?,
    localOffsetY: Float,
    modifier: Modifier = Modifier,
) {
    val hasTarget = targetChannelName != null
    Surface(
        modifier =
            modifier
                .offset { IntOffset(0, localOffsetY.roundToInt()) }
                .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (hasTarget) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (hasTarget) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        border =
            if (hasTarget) {
                null
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            },
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppIcon(
                icon = UiIcon.ArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (hasTarget) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
            )
            Text(
                text =
                    if (targetChannelName != null) {
                        stringResource(R.string.moderation_drag_move_to, participant.nickname, targetChannelName)
                    } else {
                        stringResource(R.string.moderation_drag_move_hint, participant.nickname)
                    },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
