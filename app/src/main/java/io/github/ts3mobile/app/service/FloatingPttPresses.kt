package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase

internal data class FloatingPttTarget(val connection: String, val channel: Int)

internal data class FloatingPttCapture(val token: Long, val mode: MicrophoneMode)

internal fun TeamSpeakServiceState.floatingPttTarget(): FloatingPttTarget? {
    if (status.phase != ConnectionPhase.CONNECTED || switchingChannelId != null) return null
    return FloatingPttTarget(bookmarkConnection?.token ?: return null, snapshot.currentChannelId ?: return null)
}

internal class FloatingPttPresses(
    private val clockMs: () -> Long,
    private val currentTarget: () -> FloatingPttTarget?,
) {
    private data class Lease(
        val target: FloatingPttTarget,
        val mode: MicrophoneMode,
        val capture: FloatingPttCapture? = null,
        val captureDeadline: Long? = null,
    )

    @Volatile private var lease: Lease? = null
    private var nextPress = 0L

    val isArmed: Boolean get() = lease != null
    val capture: FloatingPttCapture? get() = lease?.takeIf(::captureValid)?.capture
    val mode: MicrophoneMode? get() = lease?.takeIf(::targetMatches)?.mode
    val isValid: Boolean get() = lease?.let(::targetMatches) == true

    @Synchronized
    fun arm(mode: MicrophoneMode = MicrophoneMode.PUSH_TO_TALK): Boolean {
        if (isArmed) return false
        val initialMode = if (mode.requiresContinuousCapture) MicrophoneMode.PUSH_TO_TALK else mode
        lease = Lease(currentTarget() ?: return false, initialMode)
        return true
    }

    @Synchronized
    fun select(
        mode: MicrophoneMode,
        stop: () -> Unit,
    ): Boolean {
        val current = lease?.takeIf(::targetMatches) ?: return false
        if (current.mode == mode && (current.capture == null || captureValid(current))) return true
        val capture = if (mode.requiresContinuousCapture) FloatingPttCapture(++nextPress, mode) else null
        val deadline = if (capture != null) clockMs() + CONTINUOUS_MILLIS else null
        lease = current.copy(mode = mode, capture = capture, captureDeadline = deadline)
        if (current.capture != null) stop()
        return true
    }

    @Synchronized
    fun begin(): Long? {
        val ready = lease ?: return null
        if (!targetMatches(ready)) return null
        if (ready.capture != null && captureValid(ready)) return null
        if (ready.mode != MicrophoneMode.PUSH_TO_TALK) return null
        val token = ++nextPress
        lease = ready.copy(capture = FloatingPttCapture(token, ready.mode), captureDeadline = clockMs() + PRESS_MILLIS)
        return token
    }

    @Synchronized
    fun release(
        token: Long,
        stop: () -> Unit,
    ) {
        val active = lease ?: return
        if (active.mode != MicrophoneMode.PUSH_TO_TALK || active.capture?.token != token) return
        lease = if (targetMatches(active)) active.copy(capture = null, captureDeadline = null) else null
        stop()
    }

    @Synchronized
    fun expireCaptureIfNeeded(stop: () -> Unit): Boolean {
        val active = lease ?: return false
        if (active.capture == null || active.captureDeadline == null || clockMs() < active.captureDeadline) return false
        val nextMode = if (active.mode.requiresContinuousCapture) MicrophoneMode.PUSH_TO_TALK else active.mode
        lease = if (targetMatches(active)) active.copy(mode = nextMode, capture = null, captureDeadline = null) else null
        stop()
        return true
    }

    @Synchronized
    fun suspendCapture(stop: () -> Unit): Boolean {
        val active = lease ?: return false
        val hadCapture = active.capture != null
        val nextMode = if (active.mode.requiresContinuousCapture) MicrophoneMode.PUSH_TO_TALK else active.mode
        if (!hadCapture && nextMode == active.mode) return false
        lease = if (targetMatches(active)) active.copy(mode = nextMode, capture = null, captureDeadline = null) else null
        if (hadCapture) stop()
        return hadCapture
    }

    @Synchronized
    fun disarm(): Boolean {
        val active = lease ?: return false
        lease = null
        return active.capture != null
    }

    private fun targetMatches(current: Lease): Boolean = current.target == currentTarget()

    private fun captureValid(current: Lease): Boolean =
        targetMatches(current) && current.capture != null && current.captureDeadline != null && clockMs() < current.captureDeadline

    internal companion object {
        const val PRESS_MILLIS = 60_000L
        const val CONTINUOUS_MILLIS = 300_000L
    }
}
