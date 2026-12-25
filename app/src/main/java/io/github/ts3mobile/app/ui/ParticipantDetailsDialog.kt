package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.protocol.ClientDetails
import io.github.ts3mobile.protocol.ClientInfoResult
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.GroupIconRef
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3GroupInfo
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal fun countryCodeToFlagEmoji(code: String?): String? {
    val clean = code?.trim()?.uppercase() ?: return null
    if (clean.length != 2 || clean.any { it !in 'A'..'Z' }) return null
    val first = 0x1F1E6 + (clean[0].code - 'A'.code)
    val second = 0x1F1E6 + (clean[1].code - 'A'.code)
    return String(Character.toChars(first)) + String(Character.toChars(second))
}

internal fun formatConnectedDurationParts(connectedTimeMs: Long): Triple<Long, Long, Long> {
    val totalSeconds = (connectedTimeMs / 1_000L).coerceAtLeast(0L)
    val days = totalSeconds / 86_400L
    val hours = (totalSeconds % 86_400L) / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    return Triple(days, hours, minutes)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParticipantDetailsDialog(
    participant: Ts3Participant,
    isOwnClient: Boolean,
    snapshot: SessionSnapshot,
    previews: ServerImagePreviewScope?,
    onLoadDetails: (suspend (Int) -> ClientInfoResult)?,
    audioSettings: ParticipantAudioSettings = ParticipantAudioSettings(),
    onMutedChange: ((Boolean) -> Unit)? = null,
    onVolumeChange: ((Int) -> Unit)? = null,
    onToggleTalker: (suspend (Boolean) -> ControlOutcome)? = null,
    onMoveToChannel: (() -> Unit)? = null,
    onPrivateMessage: (() -> Unit)? = null,
    onPoke: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val participantKey = participant.id to participant.uniqueIdentifier
    var loading by remember(participantKey) { mutableStateOf(onLoadDetails != null) }
    var details by remember(participantKey) { mutableStateOf<ClientDetails?>(null) }
    var loadFailed by remember(participantKey) { mutableStateOf(false) }
    var submittingTalker by remember(participantKey) { mutableStateOf(false) }
    var talkerFeedback by remember(participantKey) { mutableStateOf<Pair<Int, Boolean>?>(null) }

    LaunchedEffect(participantKey, onLoadDetails) {
        if (onLoadDetails == null) return@LaunchedEffect
        loading = true
        loadFailed = false
        val result = onLoadDetails(participant.id)
        ensureActive()
        if (result.outcome.status == ControlStatus.ACCEPTED && result.details != null) {
            details = result.details
        } else {
            loadFailed = true
        }
        loading = false
    }

    val avatar = participant.avatar
    var avatarBitmap by remember(avatar, previews) { mutableStateOf<Bitmap?>(avatar?.let { previews?.cachedAvatar(it) }) }
    LaunchedEffect(avatar, previews) {
        if (avatar != null && previews != null && avatarBitmap == null) {
            avatarBitmap = previews.loadAvatar(avatar)
        }
    }

    val country = details?.country
    val flag = remember(country) { countryCodeToFlagEmoji(country) }
    val displayName = details?.nickname?.takeIf { it.isNotBlank() } ?: participant.nickname
    val serverGroupIds = details?.serverGroupIds?.takeIf { it.isNotEmpty() } ?: participant.serverGroupIds
    val channelGroupId = details?.channelGroupId ?: participant.channelGroupId
    val resolvedServerGroups =
        remember(serverGroupIds, snapshot.serverGroups, snapshot.serverGroupIcons) {
            serverGroupIds.map { id ->
                snapshot.serverGroups[id] ?: Ts3GroupInfo(id = id, name = "#$id", icon = snapshot.serverGroupIcons[id])
            }
        }
    val resolvedChannelGroup =
        remember(channelGroupId, snapshot.channelGroups, snapshot.channelGroupIcons) {
            channelGroupId?.let { id ->
                snapshot.channelGroups[id] ?: Ts3GroupInfo(id = id, name = "#$id", icon = snapshot.channelGroupIcons[id])
            }
        }

    InputDialog(
        scrollable = false,
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.User, stringResource(R.string.member_details_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val bitmap = avatarBitmap?.takeIf { !it.isRecycled }
                    Surface(
                        modifier =
                            Modifier
                                .size(60.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .then(
                                    if (avatar != null && previews != null) {
                                        Modifier.clickable { previews.open(ServerImageTarget.Participant(participant.id), avatar) }
                                    } else {
                                        Modifier
                                    },
                                ),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = displayName,
                                modifier = Modifier.size(60.dp),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                AppIcon(
                                    UiIcon.User,
                                    null,
                                    Modifier.size(28.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (flag != null) {
                                Text(flag, style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val channelName = snapshot.channels.firstOrNull { it.id == participant.channelId }?.name
                        if (!channelName.isNullOrBlank()) {
                            Text(
                                channelName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (participant.isAway) {
                            val awayMsg = details?.awayMessage ?: participant.awayMessage.takeIf { it.isNotBlank() }
                            Text(
                                awayMsg?.let { stringResource(R.string.member_details_away_with_msg, it) }
                                    ?: stringResource(R.string.presence_away),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                when {
                    loading -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.member_details_loading))
                    loadFailed && details == null ->
                        FeatureNotice(UiIcon.Info, stringResource(R.string.member_details_partial))
                }

                ParticipantTalkRequestNotice(participant)

                details?.let { info ->
                    Panel(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val versionPlatform =
                                listOfNotNull(info.version, info.platform).joinToString(" · ")
                            if (versionPlatform.isNotBlank()) {
                                MemberDetailLine(stringResource(R.string.member_details_version), versionPlatform)
                            }
                            info.connectedTimeMs?.let { durationMs ->
                                MemberDetailLine(
                                    stringResource(R.string.member_details_online_time),
                                    formatOnlineDuration(durationMs),
                                )
                            }
                            if (country != null) {
                                val label = if (flag != null) "$flag $country" else country
                                MemberDetailLine(stringResource(R.string.member_details_region), label)
                            }
                            info.description?.let { desc ->
                                MemberDetailLine(stringResource(R.string.member_details_description), desc)
                            }
                        }
                    }
                }

                if (resolvedServerGroups.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.member_details_server_groups),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            resolvedServerGroups.forEach { group ->
                                MemberGroupChip(group, previews)
                            }
                        }
                    }
                }

                if (resolvedChannelGroup != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.member_details_channel_group),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MemberGroupChip(resolvedChannelGroup, previews)
                    }
                }

                if (!isOwnClient && (onMutedChange != null || onVolumeChange != null)) {
                    MemberDetailsVolumeSection(
                        participantKey = participantKey,
                        nickname = displayName,
                        audioSettings = audioSettings,
                        onMutedChange = onMutedChange,
                        onVolumeChange = onVolumeChange,
                    )
                }

                if (onToggleTalker != null || onMoveToChannel != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.member_details_admin_actions),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (onToggleTalker != null) {
                                val grant = !participant.isTalker
                                FeatureAction(
                                    icon = if (grant) UiIcon.Mic else UiIcon.MicOff,
                                    label =
                                        stringResource(
                                            if (grant) R.string.moderation_grant_talk_power else R.string.moderation_revoke_talk_power,
                                        ),
                                    enabled = !submittingTalker,
                                    onClick = {
                                        talkerFeedback = null
                                        submittingTalker = true
                                        coroutineScope.launch {
                                            try {
                                                val outcome = onToggleTalker(grant)
                                                val succeeded = outcome.status == ControlStatus.ACCEPTED
                                                talkerFeedback = outcome.talkerFeedbackRes(grant) to succeeded
                                            } finally {
                                                submittingTalker = false
                                            }
                                        }
                                    },
                                )
                            }
                            if (onMoveToChannel != null) {
                                FeatureAction(
                                    icon = UiIcon.ArrowRight,
                                    label = stringResource(R.string.moderation_move_to_channel),
                                    onClick = {
                                        onDismiss()
                                        onMoveToChannel()
                                    },
                                )
                            }
                        }
                        talkerFeedback?.let { (messageRes, succeeded) ->
                            Text(
                                stringResource(messageRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!isOwnClient && onPrivateMessage != null) {
                FeatureAction(
                    UiIcon.Chat,
                    stringResource(R.string.chat_open_private),
                    onClick = {
                        onDismiss()
                        onPrivateMessage()
                    },
                    style = FeatureActionStyle.PRIMARY,
                )
            }
            if (!isOwnClient && onPoke != null) {
                FeatureAction(
                    UiIcon.Poke,
                    stringResource(R.string.poke_action),
                    onClick = {
                        onDismiss()
                        onPoke()
                    },
                )
            }
            FeatureAction(UiIcon.Close, stringResource(R.string.action_close), onDismiss)
        },
    )
}

@Composable
private fun MemberDetailsVolumeSection(
    participantKey: Pair<Int, String>,
    nickname: String,
    audioSettings: ParticipantAudioSettings,
    onMutedChange: ((Boolean) -> Unit)?,
    onVolumeChange: ((Int) -> Unit)?,
) {
    val volumeLabelMinWidth = 44.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    var dragValue by remember(participantKey) { mutableStateOf<Float?>(null) }
    val activeVolume = dragValue ?: audioSettings.volumePercent.toFloat()
    val displayPercent = activeVolume.roundToInt().coerceIn(0, 200)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.member_details_volume_title),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Panel(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (onMutedChange != null) {
                    IconButton(onClick = { onMutedChange(!audioSettings.muted) }) {
                        AppIcon(
                            icon = if (audioSettings.muted) UiIcon.VolumeOff else UiIcon.Volume,
                            contentDescription =
                                stringResource(
                                    if (audioSettings.muted) R.string.action_unmute_participant else R.string.action_mute_participant,
                                    nickname,
                                ),
                            tint = if (audioSettings.muted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (onVolumeChange != null) {
                    CapsuleSlider(
                        value = activeVolume,
                        onValueChange = { value ->
                            dragValue = value
                            val volume = value.roundToInt().coerceIn(0, 200)
                            if (volume != audioSettings.volumePercent) {
                                onVolumeChange(volume)
                            }
                        },
                        onValueChangeFinished = { dragValue = null },
                        modifier = Modifier.weight(1f),
                        valueRange = 0f..200f,
                    )
                    Text(
                        text = "$displayPercent%",
                        modifier = Modifier.widthIn(min = volumeLabelMinWidth).padding(end = 6.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            when {
                                audioSettings.muted -> MaterialTheme.colorScheme.error
                                displayPercent != 100 -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemberDetailLine(
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun MemberGroupChip(
    group: Ts3GroupInfo,
    previews: ServerImagePreviewScope?,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val icon: GroupIconRef? = group.icon
            if (icon != null) {
                GroupIconBadge(icon, previews)
            } else {
                Surface(Modifier.size(8.dp), shape = CircleShape, color = MaterialTheme.colorScheme.outlineVariant) {}
            }
            Text(
                group.name.ifBlank { "#${group.id}" },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun formatOnlineDuration(connectedTimeMs: Long): String {
    val context = LocalContext.current
    val totalSeconds = (connectedTimeMs / 1_000L).coerceAtLeast(0L)
    val (days, hours, minutes) = formatConnectedDurationParts(connectedTimeMs)
    val seconds = totalSeconds % 60L
    return when {
        days > 0L -> context.getString(R.string.member_details_duration_days_hours, days, hours)
        hours > 0L -> context.getString(R.string.member_details_duration_hours_mins, hours, minutes)
        minutes > 0L -> context.getString(R.string.member_details_duration_mins_secs, minutes, seconds)
        else -> context.getString(R.string.member_details_duration_secs, seconds)
    }
}
