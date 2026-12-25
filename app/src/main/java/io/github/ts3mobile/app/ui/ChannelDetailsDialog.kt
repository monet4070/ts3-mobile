package io.github.ts3mobile.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelDetails
import io.github.ts3mobile.protocol.ChannelInfoResult
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.Ts3Channel

@Composable
internal fun ChannelDetailsDialog(
    channel: Ts3Channel,
    loadDetails: suspend (Int) -> ChannelInfoResult,
    onDismiss: () -> Unit,
) {
    var retryKey by remember(channel.id) { mutableIntStateOf(0) }
    var loading by remember(channel.id, retryKey) { mutableStateOf(true) }
    var result by remember(channel.id, retryKey) { mutableStateOf<ChannelInfoResult?>(null) }
    var copied by remember(channel.id) { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(channel.id, retryKey) {
        loading = true
        result = loadDetails(channel.id)
        loading = false
    }

    val details: ChannelDetails? = result?.details
    val displayName = details?.name?.takeIf { it.isNotBlank() } ?: channel.name
    val topic = (details?.topic ?: channel.topic)?.takeIf { it.isNotBlank() }
    val unlimited = details?.unlimitedClients ?: channel.unlimitedClients
    val maxClients = details?.maxClients ?: channel.maxClients
    val neededTalkPower = details?.neededTalkPower ?: channel.neededTalkPower
    val description = details?.description?.takeIf { it.isNotBlank() }

    InputDialog(
        scrollable = false,
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.Info, displayName) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ChannelMetadataSummary(topic, unlimited, maxClients, neededTalkPower)
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                when {
                    loading -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.channel_details_loading))
                    result?.outcome?.status == ControlStatus.ACCEPTED -> {
                        if (description != null) {
                            Panel(Modifier.fillMaxWidth()) {
                                Column(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ChatRichBody(body = description, truncated = false)
                                }
                            }
                            if (copied) {
                                FeatureNotice(UiIcon.Check, stringResource(R.string.channel_details_copied))
                            }
                        } else {
                            FeatureNotice(UiIcon.Info, stringResource(R.string.channel_details_no_description))
                        }
                    }
                    result?.outcome?.status == ControlStatus.REJECTED ->
                        FeatureNotice(UiIcon.Info, stringResource(R.string.channel_details_denied), error = true)
                    else -> FeatureNotice(UiIcon.Info, stringResource(R.string.channel_details_failed), error = true)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!loading && result?.outcome?.status != ControlStatus.ACCEPTED) {
                    FeatureAction(
                        UiIcon.Refresh,
                        stringResource(R.string.action_retry_control),
                        onClick = { retryKey++ },
                        style = FeatureActionStyle.PRIMARY,
                    )
                } else if (!loading && description != null) {
                    FeatureAction(
                        UiIcon.Copy,
                        stringResource(R.string.action_copy),
                        onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText(displayName, description))
                            copied = true
                        },
                    )
                }
                FeatureAction(UiIcon.Close, stringResource(R.string.action_close), onClick = onDismiss)
            }
        },
    )
}

@Composable
private fun ChannelMetadataSummary(
    topic: String?,
    unlimited: Boolean?,
    maxClients: Int?,
    neededTalkPower: Int,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (topic != null) {
            Text(
                text = stringResource(R.string.channel_details_topic, topic),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
        }
        val capacityLabel =
            when {
                unlimited == true -> stringResource(R.string.channel_details_capacity_unlimited)
                maxClients != null -> stringResource(R.string.channel_details_capacity_limited, maxClients)
                else -> null
            }
        if (capacityLabel != null) {
            Text(
                text = capacityLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (neededTalkPower > 0) {
            Text(
                text = stringResource(R.string.channel_details_needed_talk_power, neededTalkPower),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
