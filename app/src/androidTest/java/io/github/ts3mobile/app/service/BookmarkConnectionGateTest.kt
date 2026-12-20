package io.github.ts3mobile.app.service

import android.Manifest
import android.app.ActivityManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.ConnectionRequest
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.MainViewModel
import io.github.ts3mobile.app.settings.ConnectionSettingsVault
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ServerConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BookmarkConnectionGateTest {
    @Suppress("DEPRECATION")
    @Test
    fun lateMicrophoneMuteDoesNotLeaveAnOfflineServiceStarted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(ActivityManager::class.java)
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, binder ->
                instrumentation.runOnMainSync {
                    service.mutableState.value =
                        binder.state.value.copy(
                            status = ConnectionStatus(ConnectionPhase.DISCONNECTED),
                            microphoneMode = MicrophoneMode.PUSH_TO_TALK,
                        )
                    context.startService(Intent(context, TeamSpeakService::class.java).setAction(TeamSpeakService.ACTION_MUTE_MICROPHONE))
                }
                runBlocking {
                    withTimeout(5_000L) { binder.state.first { it.microphoneMode == MicrophoneMode.OFF } }
                    withTimeout(5_000L) {
                        while (manager.getRunningServices(
                                100,
                            ).any { it.service.className == TeamSpeakService::class.java.name && it.started }
                        ) {
                            delay(20)
                        }
                    }
                }
            }
        }
    }

    @Test fun pendingConnectionRemainsQueuedWhileTheActivityIsPaused() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.withOfflineConnectedSession { _, _ ->
                scenario.moveToState(Lifecycle.State.STARTED)
                val request = ConnectionRequest(ServerConfig("other.example.invalid", nickname = "Fixture"), false, true)
                scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].enqueueConnection(request) }
                instrumentation.waitForIdleSync()
                scenario.onActivity { assertSame(request, ViewModelProvider(it)[MainViewModel::class.java].pendingConnection) }

                scenario.moveToState(Lifecycle.State.RESUMED)

                scenario.onActivity { assertNull(ViewModelProvider(it)[MainViewModel::class.java].pendingConnection) }
            }
        }
    }

    @Test fun deniedForegroundStartClearsTheRequestAndAllowsAnImmediateRetry() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context =
            object : ContextWrapper(instrumentation.targetContext) {
                override fun startForegroundService(service: Intent): ComponentName? {
                    throw ForegroundServiceStartNotAllowedException("fixture start restriction")
                }
            }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.onActivity {
                val model = ViewModelProvider(it)[MainViewModel::class.java]
                val request = ConnectionRequest(ServerConfig("first.example.invalid", nickname = "Fixture"), false, false)
                model.enqueueConnection(request)
                assertEquals(
                    false,
                    model.startPendingConnection(request) { current ->
                        TeamSpeakService.tryConnect(context, current.config, current.fromInvite, current.requireIdle)
                    },
                )
                assertNull(model.pendingConnection)

                val retry = ConnectionRequest(ServerConfig("second.example.invalid", nickname = "Fixture"), false, false)
                model.enqueueConnection(retry)
                assertSame(retry, model.pendingConnection)
                assertEquals(true, model.startPendingConnection(retry) { current -> current === retry })
                assertNull(model.pendingConnection)
            }
        }
    }

    @Test fun rotatingWhileTheFormSaveIsPendingQueuesTheRequestOnTheRetainedViewModel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val vault = ConnectionSettingsVault(instrumentation.targetContext)
        val previous = runBlocking { vault.read() }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.moveToState(Lifecycle.State.STARTED)
                lateinit var model: MainViewModel
                scenario.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
                val field = MainViewModel::class.java.getDeclaredField("saveMutex").apply { isAccessible = true }
                val save = field.get(model) as Mutex
                runBlocking { withTimeout(5_000) { save.lock() } }
                try {
                    scenario.onActivity {
                        model.setHost("rotation.example.invalid")
                        model.setPort("9987")
                        model.setNickname("Fixture")
                        model.submitAndRemember()
                    }
                    scenario.recreate()
                    scenario.moveToState(Lifecycle.State.STARTED)
                    scenario.onActivity {
                        assertSame(model, ViewModelProvider(it)[MainViewModel::class.java])
                        assertNull(model.pendingConnection)
                    }
                } finally {
                    save.unlock()
                }
                runBlocking {
                    withTimeout(5_000) {
                        while (true) {
                            var queued = false
                            scenario.onActivity { queued = model.pendingConnection?.config?.host == "rotation.example.invalid" }
                            if (queued) break
                            delay(20)
                        }
                    }
                }
            }
        } finally {
            runBlocking { if (previous == null) vault.clear() else vault.write(previous) }
        }
    }

    @Test fun rejectingAGuardedStartWhileDisconnectingSettlesTheForegroundDeadline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession(publishNotification = false) { service, binder ->
                assertFalse(manager.activeNotifications.any { it.id == SessionNotifications.NOTIFICATION_ID })
                instrumentation.runOnMainSync {
                    service.mutableState.value = binder.state.value.copy(status = ConnectionStatus(ConnectionPhase.DISCONNECTING))
                    val config = ServerConfig("other.example.invalid", nickname = "Fixture")
                    assertTrue(TeamSpeakService.tryConnect(context, config, fromInvite = false, requireIdle = true))
                }
                // Android can report missed foreground promotion several seconds after onStartCommand returns.
                Thread.sleep(12_000L)
                assertEquals(ConnectionPhase.DISCONNECTING, binder.state.value.status.phase)
                assertFalse(manager.activeNotifications.any { it.id == SessionNotifications.NOTIFICATION_ID })
            }
        }
    }

    @Test fun rejectingAnotherConnectionPreservesAnActiveForegroundNotification() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, binder ->
                val field = TeamSpeakService::class.java.getDeclaredField("notifications").apply { isAccessible = true }
                val notifications = field.get(service) as SessionNotifications
                instrumentation.runOnMainSync {
                    notifications.startConnecting("fixture.example.invalid")
                    val original = binder.state.value.bookmarkConnection
                    val intent =
                        TeamSpeakService.connectionIntent(
                            context,
                            ServerConfig("other.example.invalid", nickname = "Fixture"),
                            requireIdle = true,
                        )
                    service.onStartCommand(intent, 0, 1)

                    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType)
                    assertEquals(original, binder.state.value.bookmarkConnection)
                }
            }
        }
    }

    @Test fun guardedBookmarkIntentDoesNotReplaceAnAlreadyConnectedSession() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.withOfflineConnectedSession { service, binder ->
            val original = binder.state.value.bookmarkConnection
            instrumentation.runOnMainSync {
                val intent =
                    TeamSpeakService.connectionIntent(
                        instrumentation.targetContext,
                        ServerConfig("other.example.invalid", nickname = "Fixture"),
                        requireIdle = true,
                    )
                service.onStartCommand(intent, 0, 1)
                assertEquals(ConnectionPhase.CONNECTED, binder.state.value.status.phase)
                assertEquals(original, binder.state.value.bookmarkConnection)
            }
        }
    }
}
