package io.github.ts3mobile.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.widget.Button
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.settings.AppLanguage
import io.github.ts3mobile.app.settings.readCurrentAppLanguage
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class PlaybackNotificationDeliveryTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Test fun boundSessionClearsTheQuickTileAndRejectsClicksWithAStaleSnapshot() {
        val app = context.applicationContext as Ts3MobileApplication
        instrumentation.withOfflineConnectedSession { service, binder ->
            instrumentation.runOnMainSync {
                val connectedTile = app.quickTile.snapshot.value
                assertTrue(connectedTile.connected)

                service.mutableState.value = binder.state.value.copy(status = ConnectionStatus())
                assertFalse(app.quickTile.requestMuteToggle())
                assertFalse(binder.state.value.playbackMuted)

                service.removeForegroundNotification()
                assertEquals(QuickTileSnapshot(), app.quickTile.snapshot.value)
                assertEquals(QuickTileClickAction.OPEN_APP, QuickTilePolicy.resolveClick(app.quickTile.snapshot.value))
            }
        }
    }

    @Test fun activeNotificationRefreshesWhenTheLanguageChanges() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val app = context.applicationContext as Ts3MobileApplication
        val original = readCurrentAppLanguage(app)
        try {
            instrumentation.runOnMainSync { app.appLocale.select(app, AppLanguage.EN) }
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.withOfflineConnectedSession { _, _ ->
                    waitForLocalizedMuteAction(Locale.ENGLISH)
                    instrumentation.runOnMainSync { app.appLocale.select(app, AppLanguage.ZH_CN) }
                    waitForLocalizedMuteAction(Locale.SIMPLIFIED_CHINESE)
                }
            }
        } finally {
            instrumentation.runOnMainSync { app.appLocale.select(app, original) }
        }
    }

    @Test fun offlineFixtureRemovesItsNotificationBeforeClosingTheActivity() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { _, _ -> waitForAction(R.string.notification_mute_playback) }
            assertFalse(manager.activeNotifications.any { it.id == SessionNotifications.NOTIFICATION_ID })
        }
    }

    @Test fun immutableNotificationActionsMuteResumeAndShowRouteCheckWhenProtected() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, _ ->
                val mute = waitForAction(R.string.notification_mute_playback)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) assertTrue(mute.actionIntent.isImmutable)
                mute.actionIntent.send()
                rule.waitUntil(5_000) { service.mutableState.value.playbackMuted }
                val resume = waitForAction(R.string.notification_resume_playback)
                assertThrows(PendingIntent.CanceledException::class.java) { mute.actionIntent.send() }
                resume.actionIntent.send()
                rule.waitUntil(5_000) { !service.mutableState.value.playbackMuted }
                waitForAction(R.string.notification_mute_playback).actionIntent.send()
                rule.waitUntil(5_000) { service.mutableState.value.playbackMuted }
                val currentResume = waitForAction(R.string.notification_resume_playback)
                instrumentation.runOnMainSync {
                    val state = service.mutableState.value
                    service.mutableState.value =
                        state.copy(
                            playbackMuted = true,
                            audioRouting = state.audioRouting.copy(safetyMuted = true),
                        )
                    service.updateNotification()
                }
                waitForAction(R.string.notification_check_route)
                assertNull(action(R.string.notification_resume_playback))
                assertThrows(PendingIntent.CanceledException::class.java) { currentResume.actionIntent.send() }
                instrumentation.waitForIdleSync()
                assertTrue(service.mutableState.value.playbackMuted)
            }
        }
    }

    @Test fun compactCardShowsBothButtonsAndDrivesGuardedListeningWithoutExpansion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, _ ->
                waitForAction(R.string.notification_mute_playback)
                instrumentation.runOnMainSync {
                    val notification = activeSessionNotification()
                    val compact = checkNotNull(notification.contentView).apply(context, null)
                    val disconnect = compact.findViewById<Button>(R.id.session_notification_disconnect)
                    val listening = compact.findViewById<Button>(R.id.session_notification_listening)
                    assertEquals(context.getString(R.string.notification_disconnect), disconnect.text.toString())
                    assertEquals(context.getString(R.string.notification_mute_playback), listening.text.toString())
                    assertTrue(disconnect.hasOnClickListeners())
                    assertTrue(listening.performClick())

                    val expanded = checkNotNull(notification.bigContentView).apply(context, null)
                    assertEquals(View.GONE, expanded.findViewById<View>(R.id.session_notification_controls).visibility)
                }
                rule.waitUntil(5_000) { service.mutableState.value.playbackMuted }
                waitForAction(R.string.notification_resume_playback)
                instrumentation.runOnMainSync {
                    val compact = checkNotNull(activeSessionNotification().contentView).apply(context, null)
                    val listening = compact.findViewById<Button>(R.id.session_notification_listening)
                    assertEquals(context.getString(R.string.notification_resume_playback), listening.text.toString())
                    assertTrue(listening.performClick())
                }
                rule.waitUntil(5_000) { !service.mutableState.value.playbackMuted }
                instrumentation.runOnMainSync {
                    assertFalse(service.mutableState.value.isTransmitting)
                    val state = service.mutableState.value
                    service.mutableState.value =
                        state.copy(playbackMuted = true, audioRouting = state.audioRouting.copy(safetyMuted = true))
                    service.updateNotification()
                }
                waitForAction(R.string.notification_check_route)
                instrumentation.runOnMainSync {
                    val compact = checkNotNull(activeSessionNotification().contentView).apply(context, null)
                    val listening = compact.findViewById<Button>(R.id.session_notification_listening)
                    assertEquals(context.getString(R.string.notification_check_route), listening.text.toString())
                    assertTrue(listening.hasOnClickListeners())
                }
            }
        }
    }

    @Test fun aBurstSettlesOnTheFinalRouteActionAndDoesNotApplyAStaleResume() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, _ ->
                waitForAction(R.string.notification_mute_playback).actionIntent.send()
                val oldResume = waitForAction(R.string.notification_resume_playback)
                instrumentation.runOnMainSync {
                    val initial = service.mutableState.value
                    repeat(30) { index ->
                        service.mutableState.value = initial.copy(playbackMuted = index % 2 == 0)
                        service.updateNotification()
                    }
                    service.mutableState.value = initial.copy(audioRouting = initial.audioRouting.copy(safetyMuted = true))
                    service.updateNotification()
                }
                waitForAction(R.string.notification_check_route)
                assertNull(action(R.string.notification_resume_playback))
                assertThrows(PendingIntent.CanceledException::class.java) { oldResume.actionIntent.send() }
                instrumentation.waitForIdleSync()
                assertTrue(service.mutableState.value.playbackMuted)
                assertFalse(service.mutableState.value.isCapturing)
            }
        }
    }

    private fun activeSessionNotification(): Notification =
        manager.activeNotifications.single { it.id == SessionNotifications.NOTIFICATION_ID }.notification

    private fun waitForLocalizedMuteAction(locale: Locale) {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val strings = context.createConfigurationContext(configuration)
        val label = strings.getString(R.string.notification_mute_playback)
        rule.waitUntil(5_000) { actionWithTitle(label) != null }
    }

    private fun action(label: Int): Notification.Action? = actionWithTitle(context.getString(label))

    private fun actionWithTitle(title: String): Notification.Action? =
        manager.activeNotifications.asSequence()
            .filter { it.id == SessionNotifications.NOTIFICATION_ID }
            .flatMap { it.notification.actions.orEmpty().asSequence() }
            .firstOrNull { it.title.toString() == title }

    private fun waitForAction(label: Int): Notification.Action {
        var found: Notification.Action? = null
        rule.waitUntil(5_000) { action(label).also { found = it } != null }
        return checkNotNull(found)
    }
}
