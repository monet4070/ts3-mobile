package io.github.ts3mobile.app.probe

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings

internal sealed interface FloatingPttNotificationBlock {
    data object App : FloatingPttNotificationBlock

    data class Channel(val id: String) : FloatingPttNotificationBlock
}

internal fun NotificationManager.floatingPttNotificationBlock(channelId: String): FloatingPttNotificationBlock? =
    when {
        !areNotificationsEnabled() -> FloatingPttNotificationBlock.App
        getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE ->
            FloatingPttNotificationBlock.Channel(channelId)
        else -> null
    }

internal fun FloatingPttNotificationBlock.settingsIntent(packageName: String): Intent =
    when (this) {
        FloatingPttNotificationBlock.App -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        is FloatingPttNotificationBlock.Channel ->
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, id)
    }.putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
