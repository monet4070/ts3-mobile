package io.github.ts3mobile.app.ui

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.PokeNotifications
import io.github.ts3mobile.app.service.PrivateMessageNotifications
import io.github.ts3mobile.app.service.SessionNotificationChannel

internal enum class NotificationChannelState { ENABLED, DISABLED, NOT_CREATED }

internal fun notificationChannelState(importance: Int?): NotificationChannelState =
    when (importance) {
        null -> NotificationChannelState.NOT_CREATED
        NotificationManager.IMPORTANCE_NONE -> NotificationChannelState.DISABLED
        else -> NotificationChannelState.ENABLED
    }

internal data class NotificationChannelStatus(
    val appEnabled: Boolean,
    val connection: NotificationChannelState,
    val privateMessage: NotificationChannelState,
    val poke: NotificationChannelState,
) {
    private val channels get() = listOf(connection, privateMessage, poke)
    val disabledCount get() = if (appEnabled) channels.count { it == NotificationChannelState.DISABLED } else channels.size
    val pendingCount get() = if (appEnabled) channels.count { it == NotificationChannelState.NOT_CREATED } else 0
}

internal fun Context.readNotificationChannelStatus(): NotificationChannelStatus {
    val manager = getSystemService(NotificationManager::class.java)

    fun channel(id: String) = notificationChannelState(manager?.getNotificationChannel(id)?.importance)
    return NotificationChannelStatus(
        manager?.areNotificationsEnabled() == true,
        channel(SessionNotificationChannel.preferredId(manager)),
        channel(PrivateMessageNotifications.CHANNEL_ID),
        channel(PokeNotifications.CHANNEL_ID),
    )
}

@Composable
internal fun NotificationsSettingsScreen(
    onOpenPrivateMessageChannel: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf(context.readNotificationChannelStatus()) }
    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) status = context.readNotificationChannelStatus()
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SettingsPage(R.string.notifications_settings_title, onBack) {
        NotificationChannelsSection(status, onOpenPrivateMessageChannel)
    }
}

@Composable
internal fun NotificationChannelsSection(
    status: NotificationChannelStatus,
    onOpenPrivateMessageChannel: () -> Unit,
) {
    val context = LocalContext.current
    SettingsSection(
        title = stringResource(R.string.notifications_channels_section),
        icon = UiIcon.Chat,
        infoTitle = stringResource(R.string.notifications_privacy_info_title),
        infoBody = stringResource(R.string.notifications_privacy_info_body),
    ) {
        if (!status.appEnabled) {
            FeatureNotice(UiIcon.Info, stringResource(R.string.notifications_app_disabled_hint), error = true)
            FeatureAction(
                UiIcon.ExternalLink,
                stringResource(R.string.notifications_enable_app_action),
                { context.openChannelSettings(null) },
                modifier = Modifier.fillMaxWidth(),
                style = FeatureActionStyle.PRIMARY,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        NotificationChannelRow(
            title = stringResource(R.string.notifications_connection_title),
            description = stringResource(R.string.notifications_connection_desc),
            appEnabled = status.appEnabled,
            channelState = status.connection,
            onClick = {
                val manager = context.getSystemService(NotificationManager::class.java)
                context.openChannelSettings(
                    manager?.let { SessionNotificationChannel.register(it, context.getString(R.string.notification_channel_name)) },
                )
            },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NotificationChannelRow(
            title = stringResource(R.string.private_message_notification_settings),
            description = stringResource(R.string.notifications_dm_desc),
            appEnabled = status.appEnabled,
            channelState = status.privateMessage,
            modifier = Modifier.guideAnchor(GuideAnchor.NOTIFICATION_SETTINGS),
            onClick = onOpenPrivateMessageChannel,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NotificationChannelRow(
            title = stringResource(R.string.notifications_poke_title),
            description = stringResource(R.string.notifications_poke_desc),
            appEnabled = status.appEnabled,
            channelState = status.poke,
            onClick = {
                PokeNotifications.registerChannel(context)
                context.openChannelSettings(PokeNotifications.CHANNEL_ID)
            },
        )
    }
}

@Composable
private fun NotificationChannelRow(
    title: String,
    description: String,
    appEnabled: Boolean,
    channelState: NotificationChannelState,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val disabled = !appEnabled || channelState == NotificationChannelState.DISABLED
    val statusText =
        when {
            !appEnabled -> R.string.notifications_app_disabled
            channelState == NotificationChannelState.DISABLED -> R.string.notifications_channel_disabled
            else -> R.string.notifications_channel_enabled
        }
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            SettingsStatusBadge(
                text = stringResource(statusText),
                tone = if (disabled) SettingsBadgeTone.ERROR else SettingsBadgeTone.OK,
            )
        }
        AppIcon(UiIcon.ExternalLink, stringResource(R.string.notifications_open_system), Modifier.size(16.dp), colors.onSurfaceVariant)
    }
}

private fun SessionNotificationChannel.preferredId(manager: NotificationManager?): String =
    manager?.let { preferredId(it) } ?: SessionNotificationChannel.ID

internal fun Context.openChannelSettings(channelId: String?) {
    val channelIntent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
    val fallbackIntent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
    try {
        val manager = getSystemService(NotificationManager::class.java)
        val hasChannel = channelId != null && manager?.getNotificationChannel(channelId) != null
        startActivity(if (hasChannel && manager?.areNotificationsEnabled() == true) channelIntent else fallbackIntent)
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(fallbackIntent)
        } catch (_: ActivityNotFoundException) {
            android.util.Log.w("TS3_SETTINGS", "Notification settings unavailable")
        }
    }
}
