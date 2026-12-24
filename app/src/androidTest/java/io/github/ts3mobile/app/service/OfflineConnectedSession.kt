package io.github.ts3mobile.app.service

import android.app.Instrumentation
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun Instrumentation.withOfflineConnectedSession(
    publishNotification: Boolean = true,
    awaitServiceShutdown: Boolean = false,
    test: (TeamSpeakService, TeamSpeakService.SessionBinder) -> Unit,
) {
    val ready = CountDownLatch(1)
    var bound: TeamSpeakService.SessionBinder? = null
    val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName,
                binder: IBinder,
            ) {
                bound = binder as TeamSpeakService.SessionBinder
                ready.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
    val context = targetContext
    val intent = Intent(context, TeamSpeakService::class.java)
    val notifications = context.getSystemService(NotificationManager::class.java)
    notifications.cancelFixtureNotification(SessionNotifications.NOTIFICATION_ID)
    assertTrue(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
    var fixtureService: TeamSpeakService? = null
    try {
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        val binder = checkNotNull(bound)
        val owner = binder.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }
        val service = owner.get(binder) as TeamSpeakService
        fixtureService = service
        runOnMainSync {
            // Route and locale callbacks can also queue updates once the fixture is connected.
            // Start the no-notification case stopped, before exposing the synthetic session.
            if (!publishNotification) service.removeForegroundNotification()
            service.sessionGeneration.beginSession()
            service.mutableState.value =
                TeamSpeakServiceState(
                    status = ConnectionStatus(ConnectionPhase.CONNECTED),
                    serverLabel = "fixture.example.invalid",
                    bookmarkConnection = BookmarkConnection("fixture-token", "fixture.example.invalid", 9987, "Fixture"),
                )
            if (publishNotification) service.updateNotification()
        }
        test(service, binder)
    } finally {
        try {
            runOnMainSync { fixtureService?.removeForegroundNotification() }
        } finally {
            context.unbindService(connection)
            context.stopService(intent)
            waitForIdleSync()
            notifications.cancelFixtureNotification(SessionNotifications.NOTIFICATION_ID)
            // An activity can keep the service bound. Only the last owner can wait for its
            // background observers to finish cancelling notifications in their finally blocks.
            if (awaitServiceShutdown) {
                val serviceJob = fixtureService?.serviceScope?.coroutineContext?.job
                if (serviceJob != null) runBlocking { withTimeout(5_000) { serviceJob.join() } }
            }
        }
    }
}
