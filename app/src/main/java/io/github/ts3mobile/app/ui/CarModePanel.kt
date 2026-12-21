package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3Channel

@Composable
internal fun CarModePanel(
    state: TeamSpeakServiceState,
    telemetry: SpeakerTelemetryState,
    landscape: Boolean,
    onLeft: Boolean,
    onOpenChannelPicker: () -> Unit,
    onOpenOutput: () -> Unit,
    modifier: Modifier,
    pad: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val gap = if (maxHeight < 280.dp || maxWidth < 360.dp) 12.dp else 16.dp
        val arrangement = Arrangement.spacedBy(gap)
        val info = @Composable {
            Column(Modifier.fillMaxSize(), verticalArrangement = arrangement) {
                CarChannelButton(state, onOpenChannelPicker)
                CarTelemetrySection(telemetry, state, onOpenOutput, Modifier.weight(1f).fillMaxWidth())
            }
        }
        val body = Modifier.fillMaxSize().padding(gap)
        if (landscape) {
            // Swap physical columns only. Text and controls keep their own reading direction.
            val infoFirst = onLeft == (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl)
            Row(body, horizontalArrangement = arrangement) {
                if (infoFirst) Box(Modifier.weight(0.48f).fillMaxHeight()) { info() }
                Box(Modifier.weight(0.52f).fillMaxHeight()) { pad() }
                if (!infoFirst) Box(Modifier.weight(0.48f).fillMaxHeight()) { info() }
            }
        } else {
            val infoHeight = (maxHeight * 0.36f).coerceIn(190.dp, 330.dp).coerceAtMost(maxHeight * 0.48f)
            Column(body, verticalArrangement = arrangement) {
                Box(Modifier.fillMaxWidth().height(infoHeight)) { info() }
                Box(Modifier.weight(1f).fillMaxWidth()) { pad() }
            }
        }
    }
}

private val channelNumber = Regex("""(\s*·\s*\d{1,6})$""")

@Composable
private fun CarChannelButton(
    state: TeamSpeakServiceState,
    open: () -> Unit,
) {
    val snapshot = state.snapshot
    val id = snapshot.currentChannelId
    val name = snapshot.channels.firstOrNull { it.id == id }?.name ?: stringResource(R.string.channel_unknown)
    val suffix = remember(name) { channelNumber.find(name)?.value.orEmpty() }
    val count = remember(snapshot.participants, id) { if (id == null) 0 else snapshot.participants.count { it.channelId == id } }
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val online = pluralStringResource(R.plurals.car_mode_channel_online, count, count)
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = open,
        enabled = connected && state.switchingChannelId == null,
        modifier = Modifier.fillMaxWidth().height(56.dp).testTag("car_channel_switcher").semantics { contentDescription = name },
        shape = RoundedCornerShape(17.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            AppIcon(UiIcon.Channel, null, Modifier.size(20.dp), tint = colors.primary)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    name.removeSuffix(suffix),
                    Modifier.weight(1f, fill = false),
                    style = style,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (suffix.isNotEmpty()) Text(suffix, style = style, maxLines = 1)
            }
            Row(
                Modifier.background(colors.surfaceContainerHighest, CircleShape).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AppIcon(UiIcon.Users, if (connected) online else null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Text(
                    if (connected) count.toString() else "–",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            AppIcon(UiIcon.ChevronDown, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CarChannels(
    state: TeamSpeakServiceState,
    join: (Int, String) -> Unit,
    dismiss: () -> Unit,
) {
    val current = state.snapshot.currentChannelId
    var passwordChannel by remember(current) { mutableStateOf<Ts3Channel?>(null) }
    val target = passwordChannel
    if (target == null) {
        CarChannelPickerSheet(
            channels = state.snapshot.channels,
            participants = state.snapshot.participants,
            currentChannelId = current,
            switchingChannelId = state.switchingChannelId,
            onSelectChannel = { channel ->
                when {
                    channel.id == current -> dismiss()
                    channel.hasPassword -> passwordChannel = channel
                    else -> {
                        dismiss()
                        join(channel.id, "")
                    }
                }
            },
            onDismiss = dismiss,
        )
    } else {
        ChannelPasswordDialog(target.name, dismiss) { password -> join(target.id, password) }
    }
}
