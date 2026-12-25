package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelSpacer
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant

@Composable
internal fun CarChannelPickerSheet(
    channels: List<Ts3Channel>,
    participants: List<Ts3Participant>,
    currentChannelId: Int?,
    switchingChannelId: Int?,
    onSelectChannel: (Ts3Channel) -> Unit,
    onDismiss: () -> Unit,
) {
    val joinableChannels = remember(channels) { channels.filter { ChannelSpacer.parse(it.name, it.parentId) == null } }
    SessionSheet(stringResource(R.string.car_mode_switch_channel), onDismiss, scrollable = false) {
        if (joinableChannels.isEmpty()) {
            Text(
                stringResource(R.string.car_mode_no_channels),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@SessionSheet
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("car_channel_picker_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(joinableChannels, key = { it.id }) { channel ->
                val isCurrent = channel.id == currentChannelId
                val isSwitchingTo = channel.id == switchingChannelId
                val count = participants.count { it.channelId == channel.id }
                val trailingText =
                    if (isSwitchingTo) {
                        stringResource(R.string.car_mode_channel_switching)
                    } else {
                        pluralStringResource(R.plurals.car_mode_channel_online, count, count)
                    }
                Surface(
                    onClick = { onSelectChannel(channel) },
                    enabled = switchingChannelId == null || isCurrent,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = if (isCurrent) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceContainerLow,
                    border =
                        BorderStroke(
                            if (isCurrent) 2.dp else 1.dp,
                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "# ${channel.name}",
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (channel.hasPassword) {
                                AppIcon(
                                    UiIcon.Lock,
                                    null,
                                    Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            trailingText,
                            color =
                                if (isCurrent || isSwitchingTo) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
        }
    }
}
