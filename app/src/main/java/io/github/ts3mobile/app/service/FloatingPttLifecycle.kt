package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase

internal enum class FloatingPttWindowPhase {
    HIDDEN,
    PENDING,
    VISIBLE,
    OCCLUDED,
    PAUSED_LOCKED,
}

internal enum class FloatingPttTalkEligibility {
    NONE,
    READY,
    LISTEN_ONLY,
}

/** Closed numeric reason codes keep overlay lifecycle telemetry redacted. */
internal enum class FloatingPttEventReason(val code: Long) {
    ARMED(1),
    SHOWN(2),
    CAPTURE_TIMEOUT(3),
    ELIGIBILITY_REVOKED(4),
    WINDOW_OCCLUDED(5),
    WINDOW_RESTORED(6),
    WINDOW_DETACHED(7),
    REATTACH_SUCCEEDED(8),
    REATTACH_FAILED(9),
    PERMISSION_REVOKED(10),
    SESSION_OR_CHANNEL_CHANGED(11),
    USER_CLOSED(12),
    APP_FOREGROUND(13),
    SYSTEM_INTERRUPTED(14),
    SCREEN_LOCKED_PAUSED(15),
    SCREEN_UNLOCK_RESTORED(16),
}

internal data class FloatingPttEnvironment(
    val interactive: Boolean,
    val keyguardLocked: Boolean,
    val overlayAllowed: Boolean,
    val notificationsEnabled: Boolean,
    val inCallOrRinging: Boolean,
    val recordAudioGranted: Boolean,
    val foregroundMicActive: Boolean,
) {
    val screenLocked: Boolean get() = !interactive || keyguardLocked

    val windowAllowed: Boolean
        get() = !screenLocked && overlayAllowed && notificationsEnabled && !inCallOrRinging

    val talkAllowed: Boolean
        get() = windowAllowed && recordAudioGranted && foregroundMicActive

    fun windowBlockReason(): FloatingPttEventReason =
        when {
            screenLocked || inCallOrRinging -> FloatingPttEventReason.SYSTEM_INTERRUPTED
            else -> FloatingPttEventReason.PERMISSION_REVOKED
        }
}

internal data class FloatingPttSessionStatus(
    val phase: ConnectionPhase,
    val target: FloatingPttTarget?,
    val currentChannelId: Int?,
    val switchingChannelId: Int?,
)

internal val TeamSpeakServiceState.isRecoveringFloatingPttChannel: Boolean
    get() = status.phase == ConnectionPhase.RECONNECTING || (status.phase == ConnectionPhase.CONNECTED && restoringChannelAfterReconnect)

internal fun TeamSpeakServiceState.floatingPttSessionStatus(): FloatingPttSessionStatus =
    FloatingPttSessionStatus(
        phase = if (isRecoveringFloatingPttChannel) ConnectionPhase.RECONNECTING else status.phase,
        target = floatingPttTarget(),
        currentChannelId = snapshot.currentChannelId,
        switchingChannelId = switchingChannelId.takeUnless { isRecoveringFloatingPttChannel },
    )

internal sealed interface FloatingPttDecision {
    data object Keep : FloatingPttDecision

    data object PauseForLock : FloatingPttDecision

    data object RestoreAfterUnlock : FloatingPttDecision

    data class DowngradeListenOnly(val reason: FloatingPttEventReason) : FloatingPttDecision

    data class Close(val reason: FloatingPttEventReason) : FloatingPttDecision
}

/**
 * Separates overlay display intent from microphone talk eligibility so long idle listening
 * keeps the overlay visible, brief screen-off pauses hide the window and auto-restore on unlock
 * (degrading to listen-only after [lockHoldMicMillis] or platform revocation), and platform
 * limits or reconnects safely degrade without silent recording or infinite retries.
 */
internal class FloatingPttLifecycle(
    private val clockMs: () -> Long = { 0L },
    private val maxReattachAttempts: Int = MAX_REATTACH_ATTEMPTS,
    private val lockHoldMicMillis: Long = LOCK_HOLD_MIC_MILLIS,
) {
    var windowPhase = FloatingPttWindowPhase.HIDDEN
        private set
    var talkEligibility = FloatingPttTalkEligibility.NONE
        private set
    var target: FloatingPttTarget? = null
        private set
    var reattachAttempts = 0
        private set
    private var lockedSinceMs: Long? = null

    val isActive: Boolean get() = windowPhase != FloatingPttWindowPhase.HIDDEN
    val canReattach: Boolean get() = isActive && reattachAttempts < maxReattachAttempts
    val canAcceptInput: Boolean
        get() = windowPhase == FloatingPttWindowPhase.VISIBLE && talkEligibility == FloatingPttTalkEligibility.READY

    fun arm(initialTarget: FloatingPttTarget): Boolean {
        if (isActive) return false
        target = initialTarget
        windowPhase = FloatingPttWindowPhase.PENDING
        talkEligibility = FloatingPttTalkEligibility.READY
        reattachAttempts = 0
        lockedSinceMs = null
        return true
    }

    fun onShown(): Boolean {
        if (windowPhase != FloatingPttWindowPhase.PENDING) return false
        windowPhase = FloatingPttWindowPhase.VISIBLE
        return true
    }

    fun onUnlockedShown(): Boolean {
        if (windowPhase != FloatingPttWindowPhase.PAUSED_LOCKED) return false
        windowPhase = FloatingPttWindowPhase.VISIBLE
        lockedSinceMs = null
        return true
    }

    fun onWindowOccluded(): Boolean {
        if (windowPhase != FloatingPttWindowPhase.VISIBLE) return false
        windowPhase = FloatingPttWindowPhase.OCCLUDED
        return true
    }

    fun onWindowRestored(): Boolean {
        if (windowPhase != FloatingPttWindowPhase.OCCLUDED) return false
        windowPhase = FloatingPttWindowPhase.VISIBLE
        return true
    }

    fun onWindowDetached(): Boolean {
        if (windowPhase != FloatingPttWindowPhase.VISIBLE && windowPhase != FloatingPttWindowPhase.OCCLUDED) return false
        if (reattachAttempts >= maxReattachAttempts) {
            close()
            return false
        }
        reattachAttempts++
        windowPhase = FloatingPttWindowPhase.OCCLUDED
        return true
    }

    fun onReattached(succeeded: Boolean): Boolean {
        if (windowPhase != FloatingPttWindowPhase.OCCLUDED) return false
        if (succeeded) {
            windowPhase = FloatingPttWindowPhase.VISIBLE
            return true
        }
        close()
        return false
    }

    fun onScreenOff(): FloatingPttDecision {
        if (!isActive) return FloatingPttDecision.Keep
        if (windowPhase == FloatingPttWindowPhase.PENDING) {
            close()
            return FloatingPttDecision.Close(FloatingPttEventReason.SYSTEM_INTERRUPTED)
        }
        if (windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED) return FloatingPttDecision.Keep
        windowPhase = FloatingPttWindowPhase.PAUSED_LOCKED
        lockedSinceMs = clockMs()
        return FloatingPttDecision.PauseForLock
    }

    fun evaluate(
        environment: FloatingPttEnvironment,
        session: FloatingPttSessionStatus,
        pressesValid: Boolean,
    ): FloatingPttDecision {
        if (!isActive) return FloatingPttDecision.Keep
        if (!environment.overlayAllowed || !environment.notificationsEnabled) {
            close()
            return FloatingPttDecision.Close(FloatingPttEventReason.PERMISSION_REVOKED)
        }
        if (environment.inCallOrRinging) {
            close()
            return FloatingPttDecision.Close(FloatingPttEventReason.SYSTEM_INTERRUPTED)
        }
        val expected = target ?: return FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED).also { close() }
        if (session.switchingChannelId != null) {
            close()
            return FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
        }
        when (session.phase) {
            ConnectionPhase.CONNECTED -> {
                val current = session.target
                if (current == null || session.currentChannelId != expected.channel) {
                    close()
                    return FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
                }
            }
            ConnectionPhase.RECONNECTING -> Unit
            ConnectionPhase.CONNECTING,
            ConnectionPhase.DISCONNECTING,
            ConnectionPhase.DISCONNECTED,
            ConnectionPhase.ERROR,
            -> {
                close()
                return FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
            }
        }
        if (environment.screenLocked) {
            if (windowPhase == FloatingPttWindowPhase.PENDING) {
                close()
                return FloatingPttDecision.Close(FloatingPttEventReason.SYSTEM_INTERRUPTED)
            }
            if (windowPhase != FloatingPttWindowPhase.PAUSED_LOCKED) {
                windowPhase = FloatingPttWindowPhase.PAUSED_LOCKED
                lockedSinceMs = clockMs()
                return FloatingPttDecision.PauseForLock
            }
            val lockExpired = lockedSinceMs?.let { clockMs() - it >= lockHoldMicMillis } == true
            val shouldDegrade =
                lockExpired ||
                    needsListenOnlyDegradation(expected, environment, session, pressesValid, ignoreScreenLock = true)
            return if (shouldDegrade) downgrade(FloatingPttEventReason.ELIGIBILITY_REVOKED) else FloatingPttDecision.Keep
        }
        if (windowPhase == FloatingPttWindowPhase.PAUSED_LOCKED) {
            val lockExpired = lockedSinceMs?.let { clockMs() - it >= lockHoldMicMillis } == true
            if (lockExpired || needsListenOnlyDegradation(expected, environment, session, pressesValid, ignoreScreenLock = false)) {
                val downgraded = downgrade(FloatingPttEventReason.ELIGIBILITY_REVOKED)
                if (downgraded is FloatingPttDecision.DowngradeListenOnly) return downgraded
            }
            return FloatingPttDecision.RestoreAfterUnlock
        }
        if (needsListenOnlyDegradation(expected, environment, session, pressesValid, ignoreScreenLock = false)) {
            return downgrade(FloatingPttEventReason.ELIGIBILITY_REVOKED)
        }
        return FloatingPttDecision.Keep
    }

    fun downgradeForExternalRevocation(): Boolean {
        if (!isActive || talkEligibility != FloatingPttTalkEligibility.READY) return false
        talkEligibility = FloatingPttTalkEligibility.LISTEN_ONLY
        return true
    }

    fun close() {
        windowPhase = FloatingPttWindowPhase.HIDDEN
        talkEligibility = FloatingPttTalkEligibility.NONE
        target = null
        reattachAttempts = 0
        lockedSinceMs = null
    }

    private fun needsListenOnlyDegradation(
        expected: FloatingPttTarget,
        environment: FloatingPttEnvironment,
        session: FloatingPttSessionStatus,
        pressesValid: Boolean,
        ignoreScreenLock: Boolean,
    ): Boolean {
        if (talkEligibility != FloatingPttTalkEligibility.READY) return false
        if (session.phase == ConnectionPhase.RECONNECTING) return true
        val current = session.target ?: return true
        // A different connection token in the same channel indicates a real reconnect rather than same-session survival.
        if (current.connection != expected.connection) return true
        val micAllowed =
            if (ignoreScreenLock) {
                environment.recordAudioGranted && environment.foregroundMicActive
            } else {
                environment.talkAllowed
            }
        return !micAllowed || !pressesValid
    }

    private fun downgrade(reason: FloatingPttEventReason): FloatingPttDecision {
        if (talkEligibility == FloatingPttTalkEligibility.LISTEN_ONLY) return FloatingPttDecision.Keep
        talkEligibility = FloatingPttTalkEligibility.LISTEN_ONLY
        return FloatingPttDecision.DowngradeListenOnly(reason)
    }

    companion object {
        const val MAX_REATTACH_ATTEMPTS = 1
        const val LOCK_HOLD_MIC_MILLIS = 600_000L
    }
}
