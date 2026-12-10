package io.github.ts3mobile.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.wrapAppLocaleContext

/** OS policy controls delivery. Notification content contains no conversation information. */
internal class PrivateMessageNotifications(
    private val context: Context,
    private val permissionGranted: () -> Boolean = {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    },
    private val publish: (NotificationManager, Int, Notification) -> Unit = NotificationManager::notify,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val openMessage =
        NotificationIntentSlot(
            create = { token ->
                PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID,
                    PrivateMessageNotificationIntent.create(context, token),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            },
            cancel = PendingIntent::cancel,
        )

    init {
        registerChannel(context)
    }

    @Synchronized fun show(
        token: String,
        onlyAlertOnce: Boolean,
    ): Boolean {
        if (!permissionGranted() || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        return try {
            openMessage.publish(token) { intent -> publish(manager, NOTIFICATION_ID, build(intent, onlyAlertOnce)) }
            true
        } catch (_: SecurityException) {
            // Permission can be revoked after the check. In-app unread state is unaffected.
            false
        }
    }

    @Synchronized fun clear() {
        openMessage.clear()
        manager.cancel(NOTIFICATION_ID)
    }

    @Synchronized internal fun build(
        token: String,
        onlyAlertOnce: Boolean,
    ): Notification = build(openMessage.get(token), onlyAlertOnce)

    private fun build(
        intent: PendingIntent,
        onlyAlertOnce: Boolean,
    ): Notification {
        val strings = wrapAppLocaleContext(context)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_lucide_message_circle)
            .setContentTitle(strings.getString(R.string.app_name))
            .setContentText(strings.getString(R.string.private_message_notification_received))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(intent)
            .build()
    }

    internal companion object {
        const val CHANNEL_ID = "ts3_private_messages"
        const val NOTIFICATION_ID = 4105

        fun registerChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.private_message_notification_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }

        fun settingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
    }
}
