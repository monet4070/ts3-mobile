package io.github.ts3mobile.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.app.chat.ChatStore
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.Ts3Participant
import io.github.ts3mobile.protocol.Ts3PokeEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PokeNotificationsTest {
    @get:Rule val notificationCleanup = NotificationCleanup(PokeNotifications.NOTIFICATION_ID)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Test fun backgroundPokePostsGenericNotificationThenForegroundClearsIt() {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val needsPermission =
            Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        val notifications = PokeNotifications(context)
        notifications.clear()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store =
            ChatStore().apply {
                begin(1)
                bind(
                    1,
                    1,
                    ChatBinding(1, 1, 1, 1),
                    participants = listOf(Ts3Participant(2, 1, "Private sender", false, false, false, "fixture-uid")),
                )
            }
        val observer = PokeAlertObserver(scope, store.state, notifications::show, notifications::clear)
        try {
            store.receivePoke(1, 1, Ts3PokeEvent(2, "fixture-uid", "Private sender", "private reason"))
            await { manager.activeNotifications.any { it.id == PokeNotifications.NOTIFICATION_ID } }
            val notification = manager.activeNotifications.single { it.id == PokeNotifications.NOTIFICATION_ID }.notification
            assertEquals(
                context.getString(R.string.poke_notification_received),
                notification.extras.getCharSequence(Notification.EXTRA_TEXT),
            )
            assertFalse(notification.extras.toString().contains("private reason"))
            assertFalse(notification.extras.toString().contains("Private sender"))
            assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
            assertNotNull(notification.contentIntent)
            val channel = manager.getNotificationChannel(PokeNotifications.CHANNEL_ID)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
            observer.setAppVisible(true)
            await { manager.activeNotifications.none { it.id == PokeNotifications.NOTIFICATION_ID } }
        } finally {
            observer.close()
            // The observer's final clear must complete before another test can reuse the ID.
            runBlocking { withTimeout(5_000) { scope.coroutineContext.job.cancelAndJoin() } }
        }
    }

    @Test fun deniedNotificationPermissionDoesNotBreakThePendingInAppNotice() {
        val notifications = PokeNotifications(context, permissionGranted = { false })
        notifications.clear()
        val store =
            ChatStore().apply {
                begin(1)
                bind(1, 1, ChatBinding(1, 1, 1, 1), participants = emptyList())
                receivePoke(1, 1, Ts3PokeEvent(2, "fixture-uid", "Sender", ""))
            }
        notifications.show()
        assertFalse(notifications.allowsCustomBackgroundFeedback())
        assertTrue(manager.activeNotifications.none { it.id == PokeNotifications.NOTIFICATION_ID })
        assertNotNull(store.state.value.pokeNotice)
    }

    @Test fun permissionRevocationDuringPublicationDoesNotEscape() {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        var attempted = false
        val notifications =
            PokeNotifications(context, permissionGranted = { true }, publish = { _, _, _ ->
                attempted = true
                throw SecurityException("fixture permission revoked")
            })
        notifications.clear()

        notifications.show()

        assertTrue(attempted)
        assertTrue(manager.activeNotifications.none { it.id == PokeNotifications.NOTIFICATION_ID })
    }

    @Test fun silentBackgroundPokePostsVisualNotificationWithoutSoundOrVibration() {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        val notifications = PokeNotifications(context)
        notifications.clear()
        try {
            notifications.show(silent = true)
            await { manager.activeNotifications.any { it.id == PokeNotifications.NOTIFICATION_ID } }
            val posted = manager.activeNotifications.single { it.id == PokeNotifications.NOTIFICATION_ID }.notification
            assertEquals(
                context.getString(R.string.poke_notification_received),
                posted.extras.getCharSequence(Notification.EXTRA_TEXT),
            )
            assertEquals(Notification.VISIBILITY_PUBLIC, posted.visibility)
            assertEquals(Notification.GROUP_ALERT_SUMMARY, posted.groupAlertBehavior)
            assertEquals(0, posted.flags and Notification.FLAG_GROUP_SUMMARY)
        } finally {
            notifications.clear()
        }
    }

    @Test fun backgroundPokeDefersToAndroidDuringDoNotDisturb() {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        val original = manager.currentInterruptionFilter
        val restoreMode =
            when (original) {
                NotificationManager.INTERRUPTION_FILTER_NONE -> "none"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
                NotificationManager.INTERRUPTION_FILTER_ALL -> "all"
                else -> error("Cannot restore interruption filter: $original")
            }
        val notifications = PokeNotifications(context)
        try {
            setDoNotDisturb("priority")
            await { manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY }
            assertFalse(notifications.allowsCustomBackgroundFeedback())
        } finally {
            setDoNotDisturb(restoreMode)
            await { manager.currentInterruptionFilter == original }
        }
    }

    @Test fun aPokeAlreadyReceivedWhenReconnectStartsStillPostsItsNotification() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val app = context.applicationContext as Ts3MobileApplication
        val posted = AtomicReference<Notification>()
        val notifications = PokeNotifications(context, publish = { _, _, notification -> posted.set(notification) })
        val reconnecting =
            MutableStateFlow(
                TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.RECONNECTING), playbackMuted = true),
            )
        val store =
            ChatStore().apply {
                begin(1)
                bind(1, 1, ChatBinding(1, 1, 1, 1), participants = emptyList())
                receivePoke(1, 1, Ts3PokeEvent(2, "fixture-uid", "Sender", ""))
                pause(1, 1)
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        SessionAudioFeedbackCoordinator(context, app.soundCuePreferences, app.hapticFeedback) {}.use { coordinator ->
            try {
                PokeAlertObserver(
                    scope,
                    store.state,
                    clearAlert = {},
                    onPoke = { coordinator.onPokeReceived(it, reconnecting, notifications) },
                ).use {
                    await { posted.get() != null }
                    assertEquals(Notification.GROUP_ALERT_SUMMARY, posted.get().groupAlertBehavior)
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun zeroNotificationVolumeDisablesCustomBackgroundFeedback() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        var volumeRead = false
        val notifications =
            PokeNotifications(context, readNotificationVolume = {
                volumeRead = true
                0
            })
        assertFalse(notifications.allowsCustomBackgroundFeedback())
        assertTrue(volumeRead)
    }

    private fun setDoNotDisturb(mode: String) {
        shell("cmd notification set_dnd $mode")
    }

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue("Notification state did not settle", condition())
    }
}
