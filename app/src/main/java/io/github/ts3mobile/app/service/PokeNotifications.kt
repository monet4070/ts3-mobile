package io.github.ts3mobile.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.wrapAppLocaleContext

/** A generic alert: sender, server, reason and identity never enter notification content or extras. */
internal class PokeNotifications(
    private val context: Context,
    private val permissionGranted: () -> Boolean = {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    },
    private val publish: (NotificationManager, Int, Notification) -> Unit = NotificationManager::notify,
    private val readNotificationVolume: (AudioManager) -> Int = { it.getStreamVolume(AudioManager.STREAM_NOTIFICATION) },
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val audioManager = context.getSystemService(AudioManager::class.java)

    init {
        registerChannel(context)
    }

    fun allowsCustomBackgroundFeedback(): Boolean {
        if (!permissionGranted() || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (readNotificationVolume(audioManager) <= 0) return false
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
        return channel.importance >= NotificationManager.IMPORTANCE_DEFAULT && channel.sound != null &&
            manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL &&
            audioManager.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            !audioManager.isStreamMute(AudioManager.STREAM_NOTIFICATION)
    }

    fun show(silent: Boolean = false) {
        if (!permissionGranted()) return
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return
        try {
            publish(manager, NOTIFICATION_ID, build(silent))
        } catch (_: SecurityException) {
            // Notification permission can change after the preflight checks.
        }
    }

    fun clear() = manager.cancel(NOTIFICATION_ID)

    internal fun build(silent: Boolean = false): Notification {
        val strings = wrapAppLocaleContext(context)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_poke)
            .setContentTitle(strings.getString(R.string.app_name))
            .setContentText(strings.getString(R.string.poke_notification_received))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(silent)
            // The entire content is generic, so it is safe to show on the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    NOTIFICATION_ID,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
    }

    internal companion object {
        const val CHANNEL_ID = "ts3_pokes"
        const val NOTIFICATION_ID = 4104

        fun registerChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.poke_notification_channel), NotificationManager.IMPORTANCE_HIGH),
            )
        }
    }
}
