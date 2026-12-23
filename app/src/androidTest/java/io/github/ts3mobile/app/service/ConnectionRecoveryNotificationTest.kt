package io.github.ts3mobile.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class ConnectionRecoveryNotificationTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun notificationFollowsTheConfirmedLocationWithoutNamingTheChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.withOfflineConnectedSession { service, binder ->
                val lobby =
                    SessionSnapshot(
                        channels = listOf(Ts3Channel(1, 0, 0, "Private lobby", 1, false, true)),
                        participants = listOf(Ts3Participant(1, 1, "Fixture", false, false, false)),
                        ownClientId = 1,
                    )
                val connected = binder.state.value.observeVoiceChannel(lobby)
                val restoring = connected.copy(channelBeforeReconnect = 2, switchingChannelId = 2, restoringChannelAfterReconnect = true)

                fun publish(
                    state: TeamSpeakServiceState,
                    expected: Int,
                ) {
                    instrumentation.runOnMainSync {
                        service.mutableState.value = state
                        service.updateNotification()
                    }
                    val manager = context.getSystemService(NotificationManager::class.java)
                    val message = wrapAppLocaleContext(context).getString(expected)
                    rule.waitUntil(5_000) {
                        val entry = manager.activeNotifications.singleOrNull { it.id == SessionNotifications.NOTIFICATION_ID }
                        entry?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == message
                    }
                }
                publish(connected.copy(networkCheck = NetworkCheck.CHECKING), R.string.recovery_checking)
                publish(restoring, R.string.recovery_restoring)
                publish(connected.copy(channelBeforeReconnect = 2), R.string.recovery_notification_different)
                assertFalse(binder.state.value.isCapturing)
                assertFalse(binder.state.value.isTransmitting)
            }
        }
    }
}
