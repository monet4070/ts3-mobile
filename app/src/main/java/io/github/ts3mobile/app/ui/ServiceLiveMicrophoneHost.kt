package io.github.ts3mobile.app.ui

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.service.TeamSpeakService

/**
 * Provides [LocalLiveMicrophone] to standalone settings activities by passively binding to a
 * running [TeamSpeakService] (`flags = 0`, never auto-starting the service when offline).
 */
@Composable
internal fun ServiceLiveMicrophoneHost(
    existingSession: TeamSpeakService.SessionBinder? = null,
    usePassiveBinding: Boolean = existingSession == null,
    content: @Composable () -> Unit,
) {
    val activeSession = if (usePassiveBinding) rememberPassiveTeamSpeakSession() else existingSession
    val state = activeSession?.state?.collectAsStateWithLifecycle()?.value
    val live = state?.liveMicrophone { mode -> activeSession.setMicrophoneMode(mode) }
    CompositionLocalProvider(LocalLiveMicrophone provides live, content = content)
}

@Composable
private fun rememberPassiveTeamSpeakSession(): TeamSpeakService.SessionBinder? {
    val context = LocalContext.current
    var binder by remember { mutableStateOf<TeamSpeakService.SessionBinder?>(null) }
    DisposableEffect(context) {
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName,
                    service: IBinder,
                ) {
                    binder = service as? TeamSpeakService.SessionBinder
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    binder = null
                }

                override fun onNullBinding(name: ComponentName) {
                    binder = null
                }
            }
        val bound =
            runCatching {
                context.bindService(Intent(context, TeamSpeakService::class.java), connection, 0)
            }.getOrDefault(false)
        onDispose {
            binder = null
            if (bound) runCatching { context.unbindService(connection) }
        }
    }
    return binder
}
