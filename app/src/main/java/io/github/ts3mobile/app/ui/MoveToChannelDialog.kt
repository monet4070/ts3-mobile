package io.github.ts3mobile.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelSpacer
import io.github.ts3mobile.protocol.ChannelTree
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.launch

@Composable
internal fun MoveToChannelDialog(
    participant: Ts3Participant,
    channels: List<Ts3Channel>,
    onSubmit: suspend (MoveClientRequest) -> ControlOutcome,
    onResult: (Ts3Channel, ControlOutcome) -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var submitting by remember { mutableStateOf(false) }
    val rows =
        remember(channels) {
            ChannelTree.flatten(channels).filterNot { row ->
                ChannelSpacer.parse(row.channel.name, row.channel.parentId) != null && row.channel.clientCount == 0
            }
        }

    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!submitting) onDismiss() },
        title = {
            FeatureTitle(
                UiIcon.ArrowRight,
                stringResource(R.string.moderation_move_channel_title, participant.nickname),
            )
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.moderation_move_channel_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    rows.forEachIndexed { index, row ->
                        val isCurrent = row.channel.id == participant.channelId
                        val enabled = !submitting && !isCurrent
                        val indent = (8 + row.depth * 20).coerceAtMost(88).dp
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .then(
                                        if (enabled) {
                                            Modifier.clickable {
                                                submitting = true
                                                coroutineScope.launch {
                                                    try {
                                                        val outcome = onSubmit(MoveClientRequest(participant.id, row.channel.id))
                                                        onResult(row.channel, outcome)
                                                        onDismiss()
                                                    } finally {
                                                        submitting = false
                                                    }
                                                }
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(start = indent, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIcon(
                                icon = if (row.channel.hasPassword) UiIcon.Lock else UiIcon.Channel,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint =
                                    if (isCurrent) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = row.channel.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color =
                                    if (isCurrent) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isCurrent) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                ) {
                                    Text(
                                        text = stringResource(R.string.label_current_badge),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (index < rows.lastIndex) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onDismiss, enabled = !submitting)
        },
    )
}
