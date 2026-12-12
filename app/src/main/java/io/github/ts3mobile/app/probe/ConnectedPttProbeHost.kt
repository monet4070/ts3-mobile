package io.github.ts3mobile.app.probe

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.floatingPttRecallIntent
import io.github.ts3mobile.app.service.ConnectedPttPreparation
import io.github.ts3mobile.app.service.FloatingPttDecision
import io.github.ts3mobile.app.service.FloatingPttEnvironment
import io.github.ts3mobile.app.service.FloatingPttEventReason
import io.github.ts3mobile.app.service.FloatingPttLifecycle
import io.github.ts3mobile.app.service.FloatingPttTalkEligibility
import io.github.ts3mobile.app.service.FloatingPttWindowPhase
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.floatingPttSessionStatus
import io.github.ts3mobile.app.service.floatingPttTarget
import io.github.ts3mobile.app.service.isRecoveringFloatingPttChannel
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.protocol.SessionSnapshot
import kotlinx.coroutines.flow.StateFlow

internal class ConnectedPttProbeHost(
    owner: Activity,
    private val preparation: ConnectedPttPreparation,
    private val state: StateFlow<TeamSpeakServiceState>,
) : Application.ActivityLifecycleCallbacks {
    private data class Press(val token: Long, val started: Long, val initialFrames: Long)

    private var pendingOwner: Activity? = owner
    private val application = owner.application
    private val context = owner.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val lifecycle = FloatingPttLifecycle(clockMs = SystemClock::elapsedRealtime)
    private var active: Press? = null
    private var registered = false
    private var watchingScreen = false
    private var lastRenderKey: RenderKey? = null
    private var lastAudioMode = AudioManager.MODE_NORMAL
    private var lastAudioModeCheckMs = Long.MIN_VALUE
    private val overlay =
        ProbeOverlay(
            context,
            ::press,
            ::release,
            stop = { preparation.disarm(FloatingPttEventReason.USER_CLOSED) },
            details = ::overlayDetails,
            windowLost = ::onWindowDetached,
            holdLabel = R.string.ptt_connected_hold,
            selectMode = ::selectMode,
            minimalStyle = context.floatingPttStyle == FloatingPttStyle.MINIMAL,
            windowVisibilityChanged = ::onWindowVisibilityChanged,
            restoreTalk = ::restoreTalkEligibility,
            togglePlaybackMute = {
                preparation.togglePlaybackMute()
                renderMicrophone()
            },
            edgeSnap = context.floatingPttEdgeSnap,
            idleOpacityPercent = context.floatingPttIdleOpacityPercent,
        )

    private data class RenderKey(
        val snapshot: SessionSnapshot,
        val recentSpeakers: Set<Int>,
        val mode: MicrophoneMode?,
        val label: Int,
        val activeTone: Boolean,
        val transmitting: Boolean,
        val listenOnly: Boolean,
        val reconnecting: Boolean,
        val playbackMuted: Boolean,
        val safetyMuted: Boolean,
    )

    private val screenEvents =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (!registered) return
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> handleScreenOff()
                    Intent.ACTION_USER_PRESENT -> {
                        main.removeCallbacks(tick)
                        main.post(tick)
                    }
                }
            }
        }

    private val reattach =
        Runnable {
            if (!registered || lifecycle.windowPhase != FloatingPttWindowPhase.OCCLUDED) return@Runnable
            val env = currentEnvironment(refreshAudioMode = true)
            val decision = lifecycle.evaluate(env, state.value.floatingPttSessionStatus(), preparation.isValid)
            when (decision) {
                is FloatingPttDecision.Close -> {
                    preparation.disarm(decision.reason)
                    return@Runnable
                }
                FloatingPttDecision.PauseForLock -> {
                    pauseForLock()
                    return@Runnable
                }
                is FloatingPttDecision.DowngradeListenOnly -> downgradeToListenOnly(decision.reason)
                FloatingPttDecision.RestoreAfterUnlock, FloatingPttDecision.Keep -> Unit
            }
            renderMicrophone()
            if (overlay.show()) {
                lifecycle.onReattached(succeeded = true)
                preparation.recordEvent(FloatingPttEventReason.REATTACH_SUCCEEDED)
                renderMicrophone()
            } else {
                lifecycle.onReattached(succeeded = false)
                preparation.disarm(FloatingPttEventReason.REATTACH_FAILED)
            }
        }

    private val tick =
        object : Runnable {
            override fun run() {
                if (!registered) return
                if (preparation.expireCaptureIfNeeded()) {
                    overlay.cancelActivePress()
                    active = null
                    preparation.recordEvent(FloatingPttEventReason.CAPTURE_TIMEOUT)
                    val localized = wrapAppLocaleContext(application)
                    Toast.makeText(localized, localized.getString(R.string.ptt_capture_timeout_notice), Toast.LENGTH_LONG).show()
                }
                val env = currentEnvironment(refreshAudioMode = false)
                val decision = lifecycle.evaluate(env, state.value.floatingPttSessionStatus(), preparation.isValid)
                when (decision) {
                    is FloatingPttDecision.Close -> {
                        preparation.disarm(decision.reason)
                        return
                    }
                    FloatingPttDecision.PauseForLock -> pauseForLock()
                    FloatingPttDecision.RestoreAfterUnlock -> if (!restoreAfterUnlock()) return
                    is FloatingPttDecision.DowngradeListenOnly -> {
                        downgradeToListenOnly(decision.reason)
                        if (lifecycle.windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED && !env.screenLocked) {
                            if (!restoreAfterUnlock()) return
                        }
                    }
                    FloatingPttDecision.Keep -> Unit
                }
                if (lifecycle.windowPhase != FloatingPttWindowPhase.PAUSED_LOCKED) renderMicrophone()
                val delay = if (lifecycle.windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED) LOCKED_TICK_MS else TICK_INTERVAL_MS
                main.postDelayed(this, delay)
            }
        }

    fun arm(
        leavingMainActivity: Boolean = false,
        userDeparture: Boolean = false,
    ): Boolean {
        val owner = pendingOwner ?: return false
        val target = state.value.floatingPttTarget() ?: return false
        if ((!userDeparture && !owner.hasWindowFocus()) || !currentEnvironment(refreshAudioMode = true).windowAllowed) return false
        if (!preparation.arm(leavingMainActivity, ::close)) return false
        if (!lifecycle.arm(target)) {
            preparation.disarm()
            return false
        }
        application.registerActivityLifecycleCallbacks(this)
        registered = true
        return try {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
            ContextCompat.registerReceiver(context, screenEvents, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            watchingScreen = true
            main.post(tick)
            Log.i(TAG, "armed")
            true
        } catch (error: RuntimeException) {
            Log.w(TAG, "receiver unavailable: ${error.javaClass.simpleName}")
            preparation.disarm()
            false
        }
    }

    override fun onActivityStarted(activity: Activity) = preparation.disarm(FloatingPttEventReason.APP_FOREGROUND)

    override fun onActivityStopped(activity: Activity) {
        if (activity !== pendingOwner) return
        if (activity.isChangingConfigurations) {
            preparation.disarm(FloatingPttEventReason.APP_FOREGROUND)
            return
        }
        val env = currentEnvironment(refreshAudioMode = true)
        when (val decision = lifecycle.evaluate(env, state.value.floatingPttSessionStatus(), preparation.isValid)) {
            is FloatingPttDecision.Close -> {
                preparation.disarm(decision.reason)
                return
            }
            FloatingPttDecision.PauseForLock -> {
                preparation.disarm(FloatingPttEventReason.SYSTEM_INTERRUPTED)
                return
            }
            is FloatingPttDecision.DowngradeListenOnly -> downgradeToListenOnly(decision.reason)
            FloatingPttDecision.RestoreAfterUnlock, FloatingPttDecision.Keep -> Unit
        }
        renderMicrophone()
        if (overlay.show()) {
            // Decouple from the launching Activity once visible so background Activity destruction keeps the overlay alive.
            pendingOwner = null
            lifecycle.onShown()
            preparation.recordEvent(FloatingPttEventReason.SHOWN)
        } else {
            preparation.disarm(FloatingPttEventReason.PERMISSION_REVOKED)
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity === pendingOwner) preparation.disarm(FloatingPttEventReason.APP_FOREGROUND)
    }

    override fun onActivityCreated(
        activity: Activity,
        savedInstanceState: Bundle?,
    ) = Unit

    override fun onActivityResumed(activity: Activity) = preparation.disarm(FloatingPttEventReason.APP_FOREGROUND)

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(
        activity: Activity,
        outState: Bundle,
    ) = Unit

    private fun handleScreenOff() {
        when (val decision = lifecycle.onScreenOff()) {
            is FloatingPttDecision.Close -> preparation.disarm(decision.reason)
            FloatingPttDecision.PauseForLock -> pauseForLock()
            FloatingPttDecision.Keep,
            FloatingPttDecision.RestoreAfterUnlock,
            is FloatingPttDecision.DowngradeListenOnly,
            -> Unit
        }
    }

    private fun pauseForLock() {
        main.removeCallbacks(reattach)
        overlay.cancelActivePress()
        active = null
        preparation.suspendCapture()
        overlay.hide()
        lastRenderKey = null
        preparation.recordEvent(FloatingPttEventReason.SCREEN_LOCKED_PAUSED)
    }

    private fun restoreAfterUnlock(): Boolean {
        renderMicrophone()
        if (overlay.show()) {
            lifecycle.onUnlockedShown()
            preparation.recordEvent(FloatingPttEventReason.SCREEN_UNLOCK_RESTORED)
            renderMicrophone()
            return true
        }
        preparation.disarm(FloatingPttEventReason.PERMISSION_REVOKED)
        return false
    }

    private fun currentEnvironment(refreshAudioMode: Boolean): FloatingPttEnvironment {
        val now = SystemClock.elapsedRealtime()
        if (refreshAudioMode || now - lastAudioModeCheckMs >= AUDIO_MODE_POLL_MS) {
            lastAudioMode = audio.mode
            lastAudioModeCheckMs = now
        }
        val inCall = lastAudioMode == AudioManager.MODE_IN_CALL || lastAudioMode == AudioManager.MODE_RINGTONE
        val micPermission =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return FloatingPttEnvironment(
            interactive = power.isInteractive,
            keyguardLocked = keyguard.isKeyguardLocked,
            overlayAllowed = Settings.canDrawOverlays(context),
            notificationsEnabled = notifications.areNotificationsEnabled(),
            inCallOrRinging = inCall,
            recordAudioGranted = micPermission,
            foregroundMicActive = preparation.isForegroundMicActive,
        )
    }

    private fun onWindowVisibilityChanged(visible: Boolean) {
        if (!registered || lifecycle.windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED) return
        if (!visible) {
            overlay.cancelActivePress()
            active = null
            preparation.suspendCapture()
            if (lifecycle.onWindowOccluded()) preparation.recordEvent(FloatingPttEventReason.WINDOW_OCCLUDED)
            renderMicrophone()
        } else if (lifecycle.onWindowRestored()) {
            preparation.recordEvent(FloatingPttEventReason.WINDOW_RESTORED)
            renderMicrophone()
        }
    }

    private fun onWindowDetached() {
        main.post {
            if (!registered || lifecycle.windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED) return@post
            overlay.cancelActivePress()
            active = null
            preparation.suspendCapture()
            preparation.recordEvent(FloatingPttEventReason.WINDOW_DETACHED)
            if (lifecycle.onWindowDetached()) {
                main.removeCallbacks(reattach)
                main.postDelayed(reattach, REATTACH_DELAY_MS)
            } else {
                preparation.disarm(FloatingPttEventReason.REATTACH_FAILED)
            }
        }
    }

    private fun downgradeToListenOnly(reason: FloatingPttEventReason) {
        overlay.cancelActivePress()
        active = null
        preparation.downgradeToListenOnly(reason)
        if (lifecycle.windowPhase != FloatingPttWindowPhase.PAUSED_LOCKED) renderMicrophone()
    }

    private fun restoreTalkEligibility() {
        if (!registered || lifecycle.talkEligibility != FloatingPttTalkEligibility.LISTEN_ONLY) return
        if (state.value.floatingPttTarget() == null) return
        try {
            context.startActivity(context.floatingPttRecallIntent())
        } catch (_: ActivityNotFoundException) {
            Log.w(TAG, "restore entry unavailable")
        } catch (_: RuntimeException) {
            Log.w(TAG, "restore entry rejected")
        }
    }

    private fun overlayDetails(strings: Context): ProbeOverlayDetails {
        val sample = lastRenderKey
        return if (sample == null) {
            val reconnecting = state.value.isRecoveringFloatingPttChannel
            val listenOnly = lifecycle.talkEligibility == FloatingPttTalkEligibility.LISTEN_ONLY
            strings.connectedPttOverlayDetails(
                state.value.snapshot,
                preparation.mode,
                preparation.recentSpeakerIds,
                listenOnly,
                reconnecting,
                state.value.playbackMuted,
                state.value.audioRouting.safetyMuted,
            )
        } else {
            strings.connectedPttOverlayDetails(
                sample.snapshot,
                sample.mode,
                sample.recentSpeakers,
                sample.listenOnly,
                sample.reconnecting,
                sample.playbackMuted,
                sample.safetyMuted,
            )
        }
    }

    private fun renderMicrophone() {
        val session = state.value
        val reconnecting = session.isRecoveringFloatingPttChannel
        val listenOnly = lifecycle.talkEligibility == FloatingPttTalkEligibility.LISTEN_ONLY
        val recording = !listenOnly && (session.isCapturing || session.actualAudioDevices.recording)
        val requested = !listenOnly && preparation.captureRequested
        val talkPowerBlocked = session.needsTalkPowerToSpeak
        val transmitting = requested && session.isTransmitting && !talkPowerBlocked
        val mode = if (listenOnly) null else preparation.mode
        val label =
            when {
                reconnecting -> R.string.ptt_overlay_reconnecting
                listenOnly -> R.string.ptt_overlay_listen_only_status
                talkPowerBlocked && (requested || recording || session.isTransmitting) -> R.string.microphone_talk_power_required
                transmitting -> R.string.ptt_connected_frames
                recording && !requested -> R.string.ptt_overlay_releasing
                recording && mode == MicrophoneMode.VOLUME_GATE -> R.string.ptt_connected_listening
                recording -> R.string.ptt_connected_capture
                requested -> R.string.ptt_overlay_starting
                talkPowerBlocked -> R.string.microphone_talk_power_required
                else -> R.string.ptt_overlay_idle
            }
        val activeTone = (recording || transmitting) && !talkPowerBlocked
        val key =
            RenderKey(
                session.snapshot,
                preparation.recentSpeakerIds,
                mode,
                label,
                activeTone,
                transmitting,
                listenOnly,
                reconnecting,
                session.playbackMuted,
                session.audioRouting.safetyMuted,
            )
        if (key == lastRenderKey) return
        lastRenderKey = key
        overlay.renderLabel(label, activeTone = activeTone, transmitting = transmitting)
    }

    private fun selectMode(mode: MicrophoneMode) {
        if (!lifecycle.canAcceptInput) return
        val env = currentEnvironment(refreshAudioMode = true)
        if (!env.windowAllowed) {
            if (env.screenLocked) {
                handleScreenOff()
            } else {
                preparation.disarm(env.windowBlockReason())
            }
            return
        }
        if (preparation.mode == mode) return
        if (preparation.selectMode(mode)) renderMicrophone()
    }

    private fun press(): Long? {
        if (!lifecycle.canAcceptInput) return null
        val env = currentEnvironment(refreshAudioMode = true)
        if (!env.windowAllowed) {
            if (env.screenLocked) {
                handleScreenOff()
            } else {
                preparation.disarm(env.windowBlockReason())
            }
            return null
        }
        if (!env.talkAllowed) {
            if (lifecycle.downgradeForExternalRevocation()) downgradeToListenOnly(FloatingPttEventReason.ELIGIBILITY_REVOKED)
            return null
        }
        val initialFrames = preparation.framesProvided
        val token = preparation.press() ?: return null
        active = Press(token, SystemClock.elapsedRealtime(), initialFrames)
        Log.i(TAG, "press=$token")
        return token
    }

    private fun release(token: Long) {
        preparation.release(token)
        val press = active?.takeIf { it.token == token } ?: return
        active = null
        val frames = preparation.framesProvided - press.initialFrames
        val heldMs = SystemClock.elapsedRealtime() - press.started
        Log.i(TAG, "release=$token frames=$frames held_ms=$heldMs")
    }

    private fun close() {
        lifecycle.close()
        pendingOwner = null
        main.removeCallbacksAndMessages(null)
        overlay.hide()
        lastRenderKey = null
        if (watchingScreen) context.unregisterReceiver(screenEvents)
        watchingScreen = false
        if (registered) application.unregisterActivityLifecycleCallbacks(this)
        registered = false
        Log.i(TAG, "disarmed")
    }

    private companion object {
        const val TAG = "TS3_ConnectedPtt"
        const val TICK_INTERVAL_MS = 100L
        const val LOCKED_TICK_MS = 1_000L
        const val AUDIO_MODE_POLL_MS = 500L
        const val REATTACH_DELAY_MS = 500L
    }
}

internal fun Context.connectedPttOverlayDetails(
    snapshot: SessionSnapshot,
    mode: MicrophoneMode?,
    recentSpeakers: Set<Int>,
    listenOnly: Boolean = false,
    reconnecting: Boolean = false,
    playbackMuted: Boolean = false,
    safetyMuted: Boolean = false,
): ProbeOverlayDetails {
    val channelId = snapshot.currentChannelId
    val channel = snapshot.channels.firstOrNull { it.id == channelId }
    val members = snapshot.participants.filter { it.channelId == channelId }
    val speakers = members.filter { it.id in recentSpeakers && it.id != snapshot.ownClientId }
    val visibleSpeakers = speakers.take(ProbeSpeakerStrip.MAX_VISIBLE_SPEAKERS).map { it.nickname.take(30) }
    return ProbeOverlayDetails(
        title = channel?.name?.take(96) ?: getString(R.string.ptt_overlay_channel),
        membersLabel = resources.getQuantityString(R.plurals.ptt_overlay_members, members.size, members.size),
        speakers = visibleSpeakers,
        moreSpeakers = speakers.size - visibleSpeakers.size,
        mode = mode,
        listenOnly = listenOnly,
        reconnecting = reconnecting,
        playbackMuted = playbackMuted,
        safetyMuted = safetyMuted,
    )
}
