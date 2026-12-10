package io.github.ts3mobile.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.protocol.ChannelTree
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChannelList(
    state: TeamSpeakServiceState,
    onJoinChannel: (Int, String) -> Unit,
    onPoke: (Ts3Participant) -> Unit = {},
    previews: ServerImagePreviewScope? = null,
    onOpenChannelDetails: ((Ts3Channel) -> Unit)? = null,
) {
    var passwordChannel by remember(state.bookmarkConnection?.token) { mutableStateOf<Ts3Channel?>(null) }
    var expandedChannelIds by rememberSaveable { mutableStateOf(intArrayOf()) }
    val currentChannelId = state.snapshot.currentChannelId
    val rows =
        remember(state.snapshot.channels) {
            ChannelTree.flatten(state.snapshot.channels)
        }
    val participantsByChannel =
        remember(state.snapshot.participants) {
            state.snapshot.participants.groupBy(Ts3Participant::channelId)
        }
    val requestJoin: (Ts3Channel) -> Unit = { channel ->
        if (state.status.phase == ConnectionPhase.CONNECTED && state.switchingChannelId == null &&
            channel.id != currentChannelId && state.snapshot.channels.count { it.id == channel.id } == 1
        ) {
            if (channel.hasPassword) passwordChannel = channel else onJoinChannel(channel.id, "")
        }
    }
    LaunchedEffect(state.status.phase, state.snapshot.channels) {
        if (state.status.phase != ConnectionPhase.CONNECTED ||
            passwordChannel?.let { selected -> state.snapshot.channels.count { it.id == selected.id } != 1 } == true
        ) {
            passwordChannel = null
        }
    }

    LaunchedEffect(currentChannelId) {
        if (currentChannelId != null && currentChannelId !in expandedChannelIds) {
            expandedChannelIds += currentChannelId
        }
    }

    passwordChannel?.let { channel ->
        ChannelPasswordDialog(channel.name, onDismiss = { passwordChannel = null }) { password ->
            if (state.status.phase == ConnectionPhase.CONNECTED && state.snapshot.channels.count { it.id == channel.id } == 1) {
                onJoinChannel(channel.id, password)
            }
            passwordChannel = null
        }
    }

    if (rows.isEmpty()) {
        EmptyList(stringResource(R.string.empty_channels))
        return
    }

    val accentColor = MaterialTheme.colorScheme.primary
    val guideColor = MaterialTheme.colorScheme.outlineVariant
    val currentBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    val currentMembersBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp),
    ) {
        item(key = "channel-list-summary") {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = pluralStringResource(R.plurals.connected_channel_count, rows.size, rows.size),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
            }
        }
        val serverIcon = state.snapshot.serverIcon
        if (serverIcon != null && previews != null) {
            item(key = "server-image") {
                FeatureAction(
                    UiIcon.Image,
                    stringResource(R.string.server_image_server_icon),
                    { previews.open(ServerImageTarget.Server, serverIcon) },
                )
            }
        }
        items(rows, key = { it.channel.id }) { row ->
            val isCurrent = row.channel.id == currentChannelId
            val isSwitching = row.channel.id == state.switchingChannelId
            val participants = participantsByChannel[row.channel.id].orEmpty()
            val isExpanded = row.channel.id in expandedChannelIds
            val joinDescription = stringResource(R.string.channel_join_named, row.channel.name)
            val detailsDescription = stringResource(R.string.channel_details_named, row.channel.name)
            val canJoin = !isCurrent && state.switchingChannelId == null && state.status.phase == ConnectionPhase.CONNECTED
            val currentChannelDesc = stringResource(R.string.label_current_channel)

            val rowIndent = (16 + row.depth * 32).coerceAtMost(144).dp
            Column(
                Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        drawContent()
                        if (isCurrent) {
                            val barWidth = 3.dp.toPx()
                            drawLine(
                                color = accentColor,
                                start = Offset(barWidth / 2f, 0f),
                                end = Offset(barWidth / 2f, size.height),
                                strokeWidth = barWidth,
                            )
                        }
                    },
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (isCurrent) 54.dp else 52.dp)
                            .background(if (isCurrent) currentBg else MaterialTheme.colorScheme.surface)
                            .drawBehind {
                                val stroke = 1.dp.toPx()
                                for (level in 0 until row.depth) {
                                    val x = (25 + level * 32).coerceAtMost(137).dp.toPx()
                                    val isInnermost = level == row.depth - 1
                                    drawLine(
                                        color = guideColor.copy(alpha = if (isInnermost) 0.92f else 0.55f),
                                        start = Offset(x, 0f),
                                        end = Offset(x, size.height),
                                        strokeWidth = stroke,
                                    )
                                    if (isInnermost) {
                                        val midY = size.height / 2f
                                        drawLine(
                                            color = guideColor.copy(alpha = 0.92f),
                                            start = Offset(x, midY),
                                            end = Offset(x + 14.dp.toPx(), midY),
                                            strokeWidth = stroke,
                                        )
                                    }
                                }
                            }
                            .combinedClickable(
                                onClickLabel =
                                    stringResource(
                                        if (isExpanded) R.string.action_collapse_channel else R.string.action_expand_channel,
                                    ),
                                onClick = {
                                    expandedChannelIds =
                                        if (isExpanded) {
                                            expandedChannelIds.filterNot { it == row.channel.id }.toIntArray()
                                        } else {
                                            expandedChannelIds + row.channel.id
                                        }
                                },
                                onDoubleClick = { requestJoin(row.channel) },
                                onLongClick = onOpenChannelDetails?.let { open -> { open(row.channel) } },
                            )
                            .semantics {
                                val actions = mutableListOf<CustomAccessibilityAction>()
                                if (canJoin) {
                                    actions +=
                                        CustomAccessibilityAction(joinDescription) {
                                            requestJoin(row.channel)
                                            true
                                        }
                                }
                                if (onOpenChannelDetails != null) {
                                    actions +=
                                        CustomAccessibilityAction(detailsDescription) {
                                            onOpenChannelDetails(row.channel)
                                            true
                                        }
                                }
                                if (actions.isNotEmpty()) customActions = actions
                            }
                            .padding(
                                start = rowIndent,
                                end = 6.dp,
                                top = 6.dp,
                                bottom = 6.dp,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(
                        icon = if (isExpanded) UiIcon.ChevronDown else UiIcon.ChevronRight,
                        contentDescription = stringResource(if (isExpanded) R.string.state_expanded else R.string.state_collapsed),
                        modifier = Modifier.size(18.dp),
                        tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(7.dp))
                    AppIcon(
                        icon = if (row.channel.hasPassword) UiIcon.Lock else UiIcon.Channel,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint =
                            if (row.channel.isDefault || isCurrent) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = row.channel.name,
                        modifier = Modifier.weight(1f),
                        style =
                            when {
                                isCurrent -> MaterialTheme.typography.titleSmall
                                row.depth == 0 -> MaterialTheme.typography.bodyLarge
                                else -> MaterialTheme.typography.bodyMedium
                            },
                        fontWeight =
                            when {
                                isCurrent -> FontWeight.Bold
                                row.depth == 0 -> FontWeight.SemiBold
                                else -> FontWeight.Medium
                            },
                        color =
                            when {
                                isCurrent -> MaterialTheme.colorScheme.onSurface
                                row.depth == 0 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                                else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.84f)
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (row.channel.clientCount > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = row.channel.clientCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val channelIcon = row.channel.icon
                    if (channelIcon != null && previews != null) {
                        val target = ServerImageTarget.Channel(row.channel.id)
                        ServerImagePreviewButton(target) { previews.open(target, channelIcon) }
                    }
                    if (isCurrent) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = currentChannelDesc },
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(
                                text = stringResource(R.string.label_current_badge),
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    } else if (isSwitching) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 10.dp).size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        IconButton(
                            onClick = { requestJoin(row.channel) },
                            enabled = canJoin,
                            modifier = Modifier.size(40.dp),
                        ) {
                            AppIcon(
                                icon = UiIcon.ArrowRight,
                                contentDescription = joinDescription,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (isExpanded && participants.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isCurrent) currentMembersBg else MaterialTheme.colorScheme.surface)
                            .padding(bottom = 3.dp),
                    ) {
                        participants.forEach { participant ->
                            val audioSettings =
                                state.participantAudioSettings[participant.audioControlKey()] ?: ParticipantAudioSettings()
                            ChannelParticipantRow(
                                participant = participant,
                                isOwnClient = participant.id == state.snapshot.ownClientId,
                                isSpeaking = state.isParticipantSpeaking(participant),
                                audioSettings = audioSettings,
                                depth = row.depth,
                                inCurrentChannel = isCurrent,
                                channelNeededTalkPower = row.channel.neededTalkPower,
                                onPoke = { onPoke(participant) },
                            )
                        }
                    }
                }
            }
            HorizontalDivider(
                modifier = Modifier.padding(start = rowIndent, end = 14.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            )
        }
    }
}
