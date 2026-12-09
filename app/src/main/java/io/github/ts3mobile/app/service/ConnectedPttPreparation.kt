package io.github.ts3mobile.app.service

import androidx.annotation.MainThread
import io.github.ts3mobile.protocol.sanitizedFailureTypes

@MainThread
internal class ConnectedPttPreparation(
    private val microphone: MicrophoneController,
    private val sessionActive: () -> Boolean,
    private val speakers: FloatingPttSpeakerActivity,
    private val foregroundMicActive: () -> Boolean = { true },
    private val onEvent: (FloatingPttEventReason) -> Unit = {},
    private val onTogglePlaybackMute: (() -> Unit)? = null,
    private val setForegroundReady: (Boolean) -> Unit,
) {
    private var onDisarmed: (() -> Unit)? = null
    private var talkReady = false

    val isActive: Boolean get() = onDisarmed != null
    val isValid: Boolean get() = talkReady && onDisarmed != null && sessionActive() && microphone.floatingPttValid
    val isForegroundMicActive: Boolean get() = foregroundMicActive()
    val framesProvided: Long get() = microphone.floatingPttFrameCount
    val mode: MicrophoneMode? get() = if (talkReady) microphone.floatingPttMode else null
    val captureRequested: Boolean get() = isValid && microphone.floatingPttCaptureRequested
    val recentSpeakerIds: Set<Int> get() = speakers.recentClientIds()

    fun arm(
        leavingMainActivity: Boolean = false,
        onDisarm: () -> Unit,
    ): Boolean {
        if (onDisarmed != null || !sessionActive() || !microphone.armFloatingPtt(leavingMainActivity)) return false
        return try {
            setForegroundReady(true)
            speakers.setObserving(true)
            onDisarmed = onDisarm
            talkReady = true
            recordEvent(FloatingPttEventReason.ARMED)
            true
        } catch (error: RuntimeException) {
            microphone.disarmFloatingPtt()
            System.err.println("TS3_PTT: preparation failed: ${error.sanitizedFailureTypes()}")
            false
        }
    }

    fun selectMode(mode: MicrophoneMode): Boolean = isValid && microphone.selectFloatingPttMode(mode)

    fun togglePlaybackMute() = onTogglePlaybackMute?.invoke()

    fun press(): Long? = if (isValid) microphone.pressFloatingPtt() else null

    fun release(token: Long) = microphone.releaseFloatingPtt(token)

    fun expireCaptureIfNeeded(): Boolean = microphone.expireFloatingPttCaptureIfNeeded()

    fun suspendCapture(): Boolean = microphone.suspendFloatingPttCapture()

    fun downgradeToListenOnly(reason: FloatingPttEventReason = FloatingPttEventReason.ELIGIBILITY_REVOKED): Boolean {
        if (onDisarmed == null || !talkReady) return false
        talkReady = false
        microphone.disarmFloatingPtt()
        try {
            setForegroundReady(false)
        } catch (error: RuntimeException) {
            System.err.println("TS3_PTT: downgrading preparation failed: ${error.sanitizedFailureTypes()}")
        }
        recordEvent(reason)
        return true
    }

    fun recordEvent(reason: FloatingPttEventReason) = onEvent(reason)

    fun disarm(reason: FloatingPttEventReason? = null) {
        val cleanup = onDisarmed ?: return
        onDisarmed = null
        val wasTalkReady = talkReady
        talkReady = false
        speakers.setObserving(false)
        microphone.disarmFloatingPtt()
        if (wasTalkReady) {
            try {
                setForegroundReady(false)
            } catch (error: RuntimeException) {
                System.err.println("TS3_PTT: removing preparation failed: ${error.sanitizedFailureTypes()}")
            }
        }
        reason?.let(onEvent)
        cleanup()
    }
}
