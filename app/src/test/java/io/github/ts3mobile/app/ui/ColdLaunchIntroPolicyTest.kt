package io.github.ts3mobile.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdLaunchIntroPolicyTest {
    @Test fun splashExitTimingHoldsRemainingStrokeAndSettleWithoutDelayingSlowStarts() {
        // Fast start (180 ms elapsed out of 480 ms stroke + 160 ms settle = 640 ms) -> holds 460 ms.
        assertEquals(460L, SplashExitTiming.computeHoldDelayMs(elapsedSinceIconStartMs = 180L, animationDurationMs = 480L))
        // Medium start (420 ms elapsed) -> holds remaining 220 ms.
        assertEquals(220L, SplashExitTiming.computeHoldDelayMs(elapsedSinceIconStartMs = 420L, animationDurationMs = 480L))
        // Slow start (700 ms elapsed) -> exits immediately with 0 ms extra delay.
        assertEquals(0L, SplashExitTiming.computeHoldDelayMs(elapsedSinceIconStartMs = 700L, animationDurationMs = 480L))
        // Vendor ROM reporting null start falls back to a short visible settle hold.
        assertEquals(SplashExitTiming.FALLBACK_HOLD_MS, SplashExitTiming.computeHoldDelayMs(null, 480L))
        // Zero duration reported by ROM uses default target stroke duration.
        assertEquals(440L, SplashExitTiming.computeHoldDelayMs(elapsedSinceIconStartMs = 200L, animationDurationMs = 0L))
    }

    @Test fun playsOnlyOnFreshLauncherStartWithMotionEnabled() {
        assertTrue(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = true,
            ),
        )
        assertFalse(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = false,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = true,
            ),
        )
        assertFalse(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = true,
                isLauncherIntent = false,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = true,
            ),
        )
        assertFalse(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = true,
                reduceMotion = false,
                animatorsEnabled = true,
            ),
        )
        assertFalse(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = true,
                animatorsEnabled = true,
            ),
        )
        assertFalse(
            ColdLaunchIntroGate.shouldPlay(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = false,
            ),
        )
    }

    @Test fun tryAcquireSucceedsAtMostOncePerProcess() {
        val first =
            ColdLaunchIntroGate.tryAcquire(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = true,
            )
        val second =
            ColdLaunchIntroGate.tryAcquire(
                isFreshCreation = true,
                isLauncherIntent = true,
                hasDirectEntryTarget = false,
                reduceMotion = false,
                animatorsEnabled = true,
            )
        assertTrue(first)
        assertFalse(second)
    }
}
