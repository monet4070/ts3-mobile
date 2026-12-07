package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingPttLifecycleTest {
    private val initialTarget = FloatingPttTarget("conn-1", 42)
    private val healthyEnv =
        FloatingPttEnvironment(
            interactive = true,
            keyguardLocked = false,
            overlayAllowed = true,
            notificationsEnabled = true,
            inCallOrRinging = false,
            recordAudioGranted = true,
            foregroundMicActive = true,
        )
    private val connectedSession =
        FloatingPttSessionStatus(
            phase = ConnectionPhase.CONNECTED,
            target = initialTarget,
            currentChannelId = initialTarget.channel,
            switchingChannelId = null,
        )

    @Test fun sameSessionIdleAndNetworkSurvivalKeepWindowVisibleAndTalkReady() {
        val lifecycle = FloatingPttLifecycle()
        assertTrue(lifecycle.arm(initialTarget))
        assertFalse(lifecycle.arm(initialTarget))
        assertEquals(FloatingPttWindowPhase.PENDING, lifecycle.windowPhase)
        assertTrue(lifecycle.onShown())
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.READY, lifecycle.talkEligibility)

        assertEquals(FloatingPttDecision.Keep, lifecycle.evaluate(healthyEnv, connectedSession, pressesValid = true))
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.READY, lifecycle.talkEligibility)
    }

    @Test fun realReconnectDegradesToListenOnlyAndDoesNotAutoRestoreTalkEligibility() {
        val lifecycle = FloatingPttLifecycle()
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())

        val reconnecting =
            FloatingPttSessionStatus(
                phase = ConnectionPhase.RECONNECTING,
                target = null,
                currentChannelId = initialTarget.channel,
                switchingChannelId = null,
            )
        assertEquals(
            FloatingPttDecision.DowngradeListenOnly(FloatingPttEventReason.ELIGIBILITY_REVOKED),
            lifecycle.evaluate(healthyEnv, reconnecting, pressesValid = false),
        )
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)

        // Subsequent ticks while still reconnecting stay degraded without repeated downgrades.
        assertEquals(FloatingPttDecision.Keep, lifecycle.evaluate(healthyEnv, reconnecting, pressesValid = false))

        // Reconnecting back to the same channel with a new connection token keeps listen-only until explicit restore.
        val reconnected =
            FloatingPttSessionStatus(
                phase = ConnectionPhase.CONNECTED,
                target = FloatingPttTarget("conn-2", initialTarget.channel),
                currentChannelId = initialTarget.channel,
                switchingChannelId = null,
            )
        assertEquals(FloatingPttDecision.Keep, lifecycle.evaluate(healthyEnv, reconnected, pressesValid = false))
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)

        // Reconnecting into a different channel closes the overlay safely.
        val differentChannel = reconnected.copy(target = FloatingPttTarget("conn-2", 99), currentChannelId = 99)
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED),
            lifecycle.evaluate(healthyEnv, differentChannel, pressesValid = false),
        )
        assertEquals(FloatingPttWindowPhase.HIDDEN, lifecycle.windowPhase)
    }

    @Test fun micPermissionOrForegroundTypeLossDegradesWhileOverlayOrSystemInterruptCloses() {
        val lifecycle = FloatingPttLifecycle()
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())

        val micRevoked = healthyEnv.copy(recordAudioGranted = false)
        assertEquals(
            FloatingPttDecision.DowngradeListenOnly(FloatingPttEventReason.ELIGIBILITY_REVOKED),
            lifecycle.evaluate(micRevoked, connectedSession, pressesValid = false),
        )
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)

        // Losing overlay permission closes even from listen-only.
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.PERMISSION_REVOKED),
            lifecycle.evaluate(micRevoked.copy(overlayAllowed = false), connectedSession, pressesValid = false),
        )
        assertFalse(lifecycle.isActive)

        // Re-arm and verify phone call / channel switch close cleanly.
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.SYSTEM_INTERRUPTED),
            lifecycle.evaluate(healthyEnv.copy(inCallOrRinging = true), connectedSession, pressesValid = true),
        )
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED),
            lifecycle.evaluate(healthyEnv, connectedSession.copy(switchingChannelId = 7), pressesValid = false),
        )
    }

    @Test fun briefLockPausesAndRestoresReadyOnUnlockWhileLongLockDegradesToListenOnly() {
        var nowMs = 1_000L
        val lifecycle = FloatingPttLifecycle(clockMs = { nowMs }, lockHoldMicMillis = 600_000L)
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())
        assertTrue(lifecycle.canAcceptInput)

        // Screen off pauses without closing and blocks any input while locked.
        assertEquals(FloatingPttDecision.PauseForLock, lifecycle.onScreenOff())
        assertEquals(FloatingPttWindowPhase.PAUSED_LOCKED, lifecycle.windowPhase)
        assertFalse(lifecycle.canAcceptInput)

        val lockedEnv = healthyEnv.copy(interactive = false, keyguardLocked = true)
        nowMs += 300_000L
        assertEquals(FloatingPttDecision.Keep, lifecycle.evaluate(lockedEnv, connectedSession, pressesValid = true))
        assertEquals(FloatingPttTalkEligibility.READY, lifecycle.talkEligibility)

        // Unlocking within the brief window restores directly to READY.
        assertEquals(FloatingPttDecision.RestoreAfterUnlock, lifecycle.evaluate(healthyEnv, connectedSession, pressesValid = true))
        assertTrue(lifecycle.onUnlockedShown())
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertTrue(lifecycle.canAcceptInput)

        // Locking longer than the hold cap degrades talk eligibility to LISTEN_ONLY, then unlock shows listen-only.
        assertEquals(FloatingPttDecision.PauseForLock, lifecycle.evaluate(lockedEnv, connectedSession, pressesValid = true))
        nowMs += 600_000L
        assertEquals(
            FloatingPttDecision.DowngradeListenOnly(FloatingPttEventReason.ELIGIBILITY_REVOKED),
            lifecycle.evaluate(lockedEnv, connectedSession, pressesValid = true),
        )
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)
        assertEquals(FloatingPttDecision.RestoreAfterUnlock, lifecycle.evaluate(healthyEnv, connectedSession, pressesValid = false))
        assertTrue(lifecycle.onUnlockedShown())
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)
        assertFalse(lifecycle.canAcceptInput)
    }

    @Test fun pendingLockOrLockTimeChannelChangeClosesInsteadOfAutoRestoring() {
        val lifecycle = FloatingPttLifecycle()
        assertTrue(lifecycle.arm(initialTarget))
        // Never-shown pending preparation closes on screen-off rather than surfacing unexpectedly after unlock.
        assertEquals(FloatingPttDecision.Close(FloatingPttEventReason.SYSTEM_INTERRUPTED), lifecycle.onScreenOff())
        assertFalse(lifecycle.isActive)

        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())
        assertEquals(FloatingPttDecision.PauseForLock, lifecycle.onScreenOff())
        val lockedEnv = healthyEnv.copy(interactive = false, keyguardLocked = true)
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED),
            lifecycle.evaluate(lockedEnv, connectedSession.copy(currentChannelId = 99), pressesValid = false),
        )
        assertFalse(lifecycle.isActive)
    }

    @Test fun temporaryOcclusionRestoresAndWindowDetachmentAllowsAtMostOneBoundedReattach() {
        val lifecycle = FloatingPttLifecycle(maxReattachAttempts = 1)
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())

        assertTrue(lifecycle.onWindowOccluded())
        assertEquals(FloatingPttWindowPhase.OCCLUDED, lifecycle.windowPhase)
        assertTrue(lifecycle.onWindowRestored())
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)

        // First unexpected detach schedules one bounded reattach.
        assertTrue(lifecycle.onWindowDetached())
        assertEquals(1, lifecycle.reattachAttempts)
        assertFalse(lifecycle.canReattach)
        assertTrue(lifecycle.onReattached(succeeded = true))
        assertEquals(FloatingPttWindowPhase.VISIBLE, lifecycle.windowPhase)

        // A second detach exceeds the retry bound and closes instead of looping forever.
        assertFalse(lifecycle.onWindowDetached())
        assertEquals(FloatingPttWindowPhase.HIDDEN, lifecycle.windowPhase)
        assertEquals(FloatingPttTalkEligibility.NONE, lifecycle.talkEligibility)
    }

    @Test fun failedReattachClosesCleanlySoRapidRecallCanArmAgainWithoutDuplicates() {
        val lifecycle = FloatingPttLifecycle(maxReattachAttempts = 1)
        assertTrue(lifecycle.arm(initialTarget))
        assertTrue(lifecycle.onShown())
        assertTrue(lifecycle.onWindowDetached())
        assertFalse(lifecycle.onReattached(succeeded = false))
        assertFalse(lifecycle.isActive)
        assertTrue(lifecycle.arm(initialTarget))
        assertEquals(0, lifecycle.reattachAttempts)
        assertEquals(FloatingPttWindowPhase.PENDING, lifecycle.windowPhase)
    }
}
