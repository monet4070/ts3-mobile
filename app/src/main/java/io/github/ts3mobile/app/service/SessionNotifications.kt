package io.github.ts3mobile.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.floatingPttRecallIntent
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.app.ui.resolve
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import java.util.UUID

/** Foreground types cover playback, capture and explicit floating PTT preparation. */
internal class SessionNotifications(
    private val service: Service,
    private val onTypesApplied: (Int) -> Unit,
) {
    private val manager = service.getSystemService(NotificationManager::class.java)
    val channelId =
        SessionNotificationChannel.register(manager, wrapAppLocaleContext(service).getString(R.string.notification_channel_name))
    private val playbackActions = PlaybackNotificationActions()
    private val listeningIntent =
        NotificationIntentSlot(
            create = { id ->
                val intent =
                    Intent(service, TeamSpeakService::class.java)
                        .setAction(TeamSpeakService.ACTION_SET_PLAYBACK_MUTED)
                        .setData(Uri.fromParts("ts3-notification", id, null))
                PendingIntent.getService(service, 3, intent, PendingIntent.FLAG_IMMUTABLE)
            },
            cancel = PendingIntent::cancel,
        )
    private val handler = Handler(Looper.getMainLooper())
    private val callbackToken = Any()
    private var stopped = false
    private var foregroundActive = false
    private val delivery =
        LatestNotificationDelivery<Notification>(
            schedule = { task, delay ->
                handler.postAtTime({ synchronized(this) { task.run() } }, callbackToken, SystemClock.uptimeMillis() + delay)
            },
            cancel = { handler.removeCallbacksAndMessages(callbackToken) },
            deliver = { manager.notify(NOTIFICATION_ID, it) },
            confirmed = { expected ->
                manager.activeNotifications.any { posted ->
                    posted.id == NOTIFICATION_ID && posted.notification.extras.getString(REVISION) == expected.extras.getString(REVISION)
                }
            },
            onUndelivered = { System.err.println("TS3_NOTIFICATION: final update was not confirmed") },
        )
    private val recallIntent by lazy {
        PendingIntent.getActivity(service, 4, service.floatingPttRecallIntent(), PendingIntent.FLAG_IMMUTABLE)
    }
    private var pttPrepared = false

    @Synchronized
    fun startConnecting(host: String) {
        promote(
            build(TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTING), serverLabel = host)),
            includeMicrophone = false,
        )
    }

    /** Android still requires promotion when a rejected foreground start remains bound. */
    @Synchronized
    fun rejectStart(message: Int): Boolean {
        if (foregroundActive) return false
        val strings = wrapAppLocaleContext(service)
        val notification =
            NotificationCompat.Builder(service, channelId)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(strings.getString(R.string.app_name))
                .setContentText(strings.getString(message))
                .setOnlyAlertOnce(true)
                .build()
        promote(notification, includeMicrophone = false)
        stop()
        return true
    }

    @Synchronized
    fun update(readState: () -> TeamSpeakServiceState) {
        if (stopped) return
        val state = readState()
        if (state.status.phase !in foregroundPhases || state.serverLabel == null) return
        delivery.offer(build(state).withRevision())
    }

    @Synchronized
    fun updateType(
        readState: () -> TeamSpeakServiceState,
        includeMicrophone: Boolean,
    ) {
        if (stopped) return
        val state = readState()
        if (pttPrepared || state.status.phase !in foregroundPhases || state.serverLabel == null) return
        promote(build(state.copy(isCapturing = includeMicrophone)), includeMicrophone)
    }

    @Synchronized
    fun setPttPrepared(
        state: TeamSpeakServiceState,
        ready: Boolean,
        inputReleased: () -> Boolean,
    ) {
        if (stopped) return
        if (ready) {
            check(state.floatingPttTarget() != null && state.serverLabel != null)
            val channel = manager.getNotificationChannel(channelId)
            check(manager.areNotificationsEnabled() && channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE)
            promote(build(state, prepared = true), includeMicrophone = true)
        } else if (state.status.phase in foregroundPhases && state.serverLabel != null) {
            pttPrepared = false
            promote(build(state), includeMicrophone = !inputReleased())
        }
        pttPrepared = ready
    }

    fun hasMicrophoneForegroundType(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            service.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0

    @Synchronized
    fun suspendUpdates() {
        stopped = true
        delivery.clear()
    }

    @Synchronized
    fun stop() {
        suspendUpdates()
        pttPrepared = false
        playbackActions.clear()
        listeningIntent.clear()
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        foregroundActive = false
    }

    fun consumePlaybackAction(
        id: String?,
        state: TeamSpeakServiceState,
        liveSafetyMuted: Boolean,
    ): Boolean? = playbackActions.consume(id, state, liveSafetyMuted)

    @SuppressLint("InlinedApi")
    private fun promote(
        notification: Notification,
        includeMicrophone: Boolean,
    ) {
        val types =
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                if (includeMicrophone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val posted = notification.withRevision()
        ServiceCompat.startForeground(service, NOTIFICATION_ID, posted, types)
        foregroundActive = true
        stopped = false
        delivery.offer(posted, alreadyPosted = true)
        onTypesApplied(types)
    }

    private fun Notification.withRevision(): Notification = apply { extras.putString(REVISION, UUID.randomUUID().toString()) }

    private fun build(
        state: TeamSpeakServiceState,
        prepared: Boolean = pttPrepared,
    ): Notification {
        val strings = wrapAppLocaleContext(service)
        val host = state.serverLabel.orEmpty()
        val onlineCount = state.snapshot.participants.size
        val recovery = state.recoveryStep
        val text =
            when {
                recovery == RecoveryStep.RESTORING -> strings.getString(R.string.recovery_restoring)
                state.waitingForVoiceChannel -> strings.getString(R.string.voice_channel_waiting)
                state.microphonePausedForChannel && state.status.phase == ConnectionPhase.CONNECTED -> {
                    val currentId = state.snapshot.currentChannelId
                    if (state.microphonePausedByServerMove && currentId != null && currentId > 0) {
                        val channel = state.snapshot.channels.firstOrNull { it.id == currentId }?.name ?: "#$currentId"
                        strings.getString(R.string.voice_channel_moved_paused, channel)
                    } else {
                        strings.getString(R.string.voice_channel_paused)
                    }
                }
                prepared && state.isCapturing -> strings.getString(R.string.notification_floating_ptt_capture)
                prepared -> strings.getString(R.string.notification_floating_ptt_ready)
                state.hasPlaybackFailure ->
                    strings.getString(R.string.playback_failed)
                state.microphoneError == UserMessage.MicrophoneResumeInApp && state.status.phase == ConnectionPhase.CONNECTED ->
                    strings.getString(R.string.notification_resume_microphone)
                state.isCapturing && !state.isTransmitting && state.microphoneMode == MicrophoneMode.VOLUME_GATE ->
                    strings.getString(R.string.notification_microphone_listening)
                state.isTransmitting && state.needsTalkPowerToSpeak ->
                    strings.getString(R.string.microphone_talk_power_required)
                state.isTransmitting -> strings.getString(R.string.notification_microphone_active, host, onlineCount)
                recovery == RecoveryStep.CHECKING -> strings.getString(R.string.recovery_checking)
                recovery == RecoveryStep.DIFFERENT -> strings.getString(R.string.recovery_notification_different)
                else ->
                    when (state.status.phase) {
                        ConnectionPhase.CONNECTING -> strings.getString(R.string.notification_connecting, host)
                        ConnectionPhase.RECONNECTING ->
                            state.statusMessage?.resolve(strings)
                                ?: strings.getString(R.string.notification_reconnecting, host)
                        ConnectionPhase.DISCONNECTING -> strings.getString(R.string.notification_disconnecting, host)
                        ConnectionPhase.CONNECTED ->
                            strings.resources.getQuantityString(R.plurals.notification_connected, onlineCount, host, onlineCount)
                        ConnectionPhase.DISCONNECTED,
                        ConnectionPhase.ERROR,
                        -> host
                    }
            }
        val disconnect =
            NotificationCompat.Action(
                0,
                strings.getString(R.string.notification_disconnect),
                serviceAction(1, TeamSpeakService.ACTION_DISCONNECT),
            )
        val listening = listeningControl(state, strings)
        val recall =
            if (!prepared && !state.isCapturing && state.floatingPttTarget() != null) {
                NotificationCompat.Action(0, strings.getString(R.string.notification_show_floating_ptt), recallIntent)
            } else {
                null
            }
        val builder =
            NotificationCompat.Builder(service, channelId)
                .setSmallIcon(R.drawable.ic_app)
                .setContentTitle(strings.getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(openApp())
                .addAction(disconnect)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (recall == null && state.microphoneMode.requiresContinuousCapture) {
            builder.addAction(
                0,
                strings.getString(R.string.notification_mute_microphone),
                serviceAction(2, TeamSpeakService.ACTION_MUTE_MICROPHONE),
            )
        }
        listening?.let { builder.addAction(it) }
        recall?.let { builder.addAction(it) }
        if (state.status.phase == ConnectionPhase.CONNECTED) {
            builder.showConnectedControls(strings, text, disconnect, listening, recall)
        }
        return builder.build()
    }

    private fun listeningControl(
        state: TeamSpeakServiceState,
        strings: android.content.Context,
    ): NotificationCompat.Action? {
        val action = playbackActions.render(state)
        if (action !is PlaybackNotificationAction.SetMuted) listeningIntent.clear()
        return when (action) {
            PlaybackNotificationAction.CheckRoute ->
                NotificationCompat.Action(0, strings.getString(R.string.notification_check_route), openApp())
            is PlaybackNotificationAction.SetMuted -> {
                val label = if (action.muted) R.string.notification_mute_playback else R.string.notification_resume_playback
                NotificationCompat.Action(
                    0,
                    strings.getString(label),
                    listeningIntent.get(action.id),
                )
            }
            null -> null
        }
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            service,
            0,
            Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun serviceAction(
        requestCode: Int,
        action: String,
    ): PendingIntent =
        PendingIntent.getService(
            service,
            requestCode,
            Intent(service, TeamSpeakService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        const val NOTIFICATION_ID = 4103
        private const val REVISION = "io.github.ts3mobile.app.notification.revision"
        private val foregroundPhases =
            setOf(
                ConnectionPhase.CONNECTING,
                ConnectionPhase.RECONNECTING,
                ConnectionPhase.CONNECTED,
                ConnectionPhase.DISCONNECTING,
            )
    }
}
