package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import kotlin.math.roundToInt

@Composable
internal fun ParticipantList(
    state: TeamSpeakServiceState,
    onMutedChange: (String, Boolean) -> Unit,
    onVolumeChange: (String, Int) -> Unit,
    onPrivateMessage: (Int) -> Unit = {},
    onPoke: (Ts3Participant) -> Unit = {},
    previews: ServerImagePreviewScope? = null,
    onOpenDetails: ((Ts3Participant) -> Unit)? = null,
    moderationActionsFor: ((Ts3Participant) -> List<ParticipantMenuExtraAction>)? = null,
) {
    val volumeLabelMinWidth = 44.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val channelsById =
        remember(state.snapshot.channels) {
            state.snapshot.channels.associateBy { it.id }
        }
    var expandedKey by remember { mutableStateOf<String?>(null) }
    if (state.snapshot.participants.isEmpty()) {
        EmptyList(stringResource(R.string.empty_participants))
        return
    }

    val currentChannelId = state.snapshot.currentChannelId
    val (currentPeers, otherPeers) =
        remember(state.snapshot.participants, currentChannelId) {
            if (currentChannelId == null) {
                state.snapshot.participants to emptyList()
            } else {
                state.snapshot.participants.partition { it.channelId == currentChannelId }
            }
        }
    val listState = rememberLazyListState()
    val visibleParticipantsState =
        remember(listState) {
            derivedStateOf { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }.toSet() }
        }
    val guideParticipant = state.snapshot.participants.firstOrNull { it.id != state.snapshot.ownClientId }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp),
    ) {
        if (currentChannelId != null && currentPeers.isNotEmpty()) {
            item(key = "section-current") {
                ParticipantSectionHeader(
                    title = "${stringResource(R.string.participants_current_channel)} (${currentPeers.size})",
                    accented = true,
                )
            }
        }
        participantSectionItems(
            participants = currentPeers,
            primaryGroup = true,
            state = state,
            channelsById = channelsById,
            guideParticipantId = guideParticipant?.id,
            visibleParticipants = { visibleParticipantsState.value },
            expandedKey = expandedKey,
            volumeLabelMinWidth = volumeLabelMinWidth,
            onToggleExpand = { key -> expandedKey = if (expandedKey == key) null else key },
            onMutedChange = onMutedChange,
            onVolumeChange = onVolumeChange,
            onPrivateMessage = onPrivateMessage,
            onPoke = onPoke,
            previews = previews,
            onOpenDetails = onOpenDetails,
            moderationActionsFor = moderationActionsFor,
        )
        if (otherPeers.isNotEmpty()) {
            item(key = "section-other") {
                ParticipantSectionHeader(
                    title = "${stringResource(R.string.participants_other_channels)} (${otherPeers.size})",
                    accented = false,
                )
            }
            participantSectionItems(
                participants = otherPeers,
                primaryGroup = false,
                state = state,
                channelsById = channelsById,
                guideParticipantId = guideParticipant?.id,
                visibleParticipants = { visibleParticipantsState.value },
                expandedKey = expandedKey,
                volumeLabelMinWidth = volumeLabelMinWidth,
                onToggleExpand = { key -> expandedKey = if (expandedKey == key) null else key },
                onMutedChange = onMutedChange,
                onVolumeChange = onVolumeChange,
                onPrivateMessage = onPrivateMessage,
                onPoke = onPoke,
                previews = previews,
                onOpenDetails = onOpenDetails,
                moderationActionsFor = moderationActionsFor,
            )
        }
    }
}

@Composable
private fun ParticipantSectionHeader(
    title: String,
    accented: Boolean,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = title,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (accented) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun LazyListScope.participantSectionItems(
    participants: List<Ts3Participant>,
    primaryGroup: Boolean,
    state: TeamSpeakServiceState,
    channelsById: Map<Int, Ts3Channel>,
    guideParticipantId: Int?,
    visibleParticipants: () -> Set<Int>,
    expandedKey: String?,
    volumeLabelMinWidth: Dp,
    onToggleExpand: (String) -> Unit,
    onMutedChange: (String, Boolean) -> Unit,
    onVolumeChange: (String, Int) -> Unit,
    onPrivateMessage: (Int) -> Unit,
    onPoke: (Ts3Participant) -> Unit,
    previews: ServerImagePreviewScope?,
    onOpenDetails: ((Ts3Participant) -> Unit)? = null,
    moderationActionsFor: ((Ts3Participant) -> List<ParticipantMenuExtraAction>)? = null,
) {
    // Several connected clients may share an identity; list rows are client instances.
    items(participants, key = { it.id }) { participant ->
        val key = participant.audioControlKey()
        val settings = state.participantAudioSettings[key] ?: ParticipantAudioSettings()
        val isOwnClient = participant.id == state.snapshot.ownClientId
        val isSpeaking = state.isParticipantSpeaking(participant)
        val isExpanded = !isOwnClient && expandedKey == key
        val guideTarget = if (participant.id == guideParticipantId) Modifier.guideAnchor(GuideAnchor.MEMBER_ACTIONS) else Modifier
        val rowBackground =
            if (isExpanded) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        Column(
            Modifier
                .fillMaxWidth()
                .background(rowBackground),
        ) {
            Row(
                modifier =
                    guideTarget
                        .fillMaxWidth()
                        .then(if (!isOwnClient) Modifier.clickable { onToggleExpand(key) } else Modifier)
                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ParticipantAvatarTile(
                    participant = participant,
                    previews = previews,
                    visible = previews != null && participant.id in visibleParticipants(),
                    isSpeaking = isSpeaking,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text =
                                if (participant.isAway) {
                                    stringResource(R.string.participant_away_name, participant.nickname)
                                } else {
                                    participant.nickname
                                },
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (primaryGroup || isSpeaking) FontWeight.SemiBold else FontWeight.Normal,
                            color =
                                if (primaryGroup) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ParticipantGroupIconsRow(participant, state.snapshot, previews)
                        ParticipantRoleBadge(participant, channelsById[participant.channelId]?.neededTalkPower ?: 0)
                    }
                    Text(
                        text =
                            participantAudioDetail(
                                channelName = channelsById[participant.channelId]?.name.orEmpty(),
                                settings = settings,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            when {
                                settings.muted -> MaterialTheme.colorScheme.error
                                settings.volumePercent != 100 -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (participant.isAway && participant.awayMessage.isNotBlank()) {
                        Text(
                            participant.awayMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!isOwnClient) {
                    ParticipantChatAction(
                        participant.nickname,
                        { onPrivateMessage(participant.id) },
                        { onPoke(participant) },
                        onOpenDetails?.let { open -> { open(participant) } },
                        moderationActionsFor?.invoke(participant).orEmpty(),
                    )
                    IconButton(onClick = { onMutedChange(key, !settings.muted) }) {
                        AppIcon(
                            icon = if (settings.muted) UiIcon.VolumeOff else UiIcon.Volume,
                            contentDescription =
                                stringResource(
                                    if (settings.muted) R.string.action_unmute_participant else R.string.action_mute_participant,
                                    participant.nickname,
                                ),
                            tint = if (settings.muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onToggleExpand(key) }) {
                        AppIcon(
                            icon = UiIcon.Sliders,
                            contentDescription = stringResource(R.string.action_adjust_volume, participant.nickname),
                            tint =
                                if (isExpanded || settings.volumePercent != 100) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                }
            }
            if (isExpanded) {
                var dragValue by remember(key) { mutableStateOf<Float?>(null) }
                val activeVolume = dragValue ?: settings.volumePercent.toFloat()
                val displayPercent = activeVolume.roundToInt().coerceIn(0, 200)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(start = 52.dp, end = 16.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CapsuleSlider(
                        value = activeVolume,
                        onValueChange = { value ->
                            dragValue = value
                            val volume = value.roundToInt().coerceIn(0, 200)
                            if (volume != settings.volumePercent) {
                                onVolumeChange(key, volume)
                            }
                        },
                        onValueChangeFinished = { dragValue = null },
                        modifier = Modifier.weight(1f),
                        valueRange = 0f..200f,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "$displayPercent%",
                        modifier = Modifier.widthIn(min = volumeLabelMinWidth),
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (displayPercent != 100) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        maxLines = 1,
                    )
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    }
}

@Composable
private fun participantAudioDetail(
    channelName: String,
    settings: ParticipantAudioSettings,
): String =
    when {
        settings.muted -> stringResource(R.string.participant_channel_muted, channelName)
        settings.volumePercent != 100 -> "$channelName · ${settings.volumePercent}%"
        else -> channelName
    }

@Composable
internal fun EmptyList(label: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
