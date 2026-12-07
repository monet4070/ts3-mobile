package io.github.ts3mobile.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingPttPressesTest {
    private var now = 0L
    private var target: FloatingPttTarget? = FloatingPttTarget("connection", 9)
    private val presses = FloatingPttPresses({ now }, { target })

    @Test fun idleListeningSurvivesFiveThirtyAndSixtyMinutesWithoutCapture() {
        assertTrue(presses.arm())
        for (elapsedMs in listOf(300_000L, 1_800_000L, 3_600_000L)) {
            now = elapsedMs
            assertTrue(presses.isArmed)
            assertTrue(presses.isValid)
            assertNull(presses.capture)
            assertFalse(presses.expireCaptureIfNeeded { error("idle must not stop capture") })
        }
        val press = checkNotNull(presses.begin())
        assertEquals(press, presses.capture?.token)
        var stops = 0
        presses.release(press) { stops++ }
        assertEquals(1, stops)
        assertNull(presses.capture)
        assertTrue(presses.isValid)
    }

    @Test fun hardPressDeadlineStopsCaptureAndReturnsToIdleWithoutClosingOverlay() {
        assertTrue(presses.arm())
        val first = checkNotNull(presses.begin())
        assertNull(presses.begin())
        now = 59_999L
        assertEquals(first, presses.capture?.token)
        assertFalse(presses.expireCaptureIfNeeded { error("must not expire before 60s") })

        now = 60_000L
        assertNull(presses.capture)
        assertTrue(presses.isValid)
        var stops = 0
        assertTrue(presses.expireCaptureIfNeeded { stops++ })
        assertEquals(1, stops)
        assertTrue(presses.isArmed)
        assertTrue(presses.isValid)
        assertEquals(MicrophoneMode.PUSH_TO_TALK, presses.mode)

        // Late release for the expired press must not interfere with a new press.
        val second = checkNotNull(presses.begin())
        assertNotEquals(first, second)
        presses.release(first) { error("stale expired token stopped new press") }
        assertEquals(second, presses.capture?.token)
    }

    @Test fun staleUpAndChannelOrConnectionChangesCannotAuthorizeCapture() {
        assertTrue(presses.arm())
        val first = checkNotNull(presses.begin())
        presses.release(first) { }
        val second = checkNotNull(presses.begin())
        assertNotEquals(first, second)
        presses.release(first) { error("old token stopped new press") }
        assertEquals(second, presses.capture?.token)
        target = FloatingPttTarget("connection", 10)
        assertNull(presses.capture)
        assertFalse(presses.isValid)
        assertTrue(presses.disarm())
        assertTrue(presses.arm())
        target = FloatingPttTarget("replacement", 10)
        assertFalse(presses.isValid)
        presses.disarm()
        target = null
        assertFalse(presses.arm())
    }

    @Test fun reopeningIsSilentAndContinuousOrGateSelectionExpiresBackToHold() {
        assertTrue(presses.arm(MicrophoneMode.CONTINUOUS))
        assertEquals(MicrophoneMode.PUSH_TO_TALK, presses.mode)
        assertNull(presses.capture)
        assertTrue(presses.select(MicrophoneMode.VOLUME_GATE) { error("no previous capture to revoke") })
        val capture = checkNotNull(presses.capture)
        assertEquals(MicrophoneMode.VOLUME_GATE, capture.mode)
        assertNull(presses.begin())
        presses.release(capture.token) { error("a hold release must not stop automatic capture") }
        now = 299_999L
        assertEquals(capture, presses.capture)
        now++
        assertNull(presses.capture)
        var stops = 0
        assertTrue(presses.expireCaptureIfNeeded { stops++ })
        assertEquals(1, stops)
        assertTrue(presses.isValid)
        assertEquals(MicrophoneMode.PUSH_TO_TALK, presses.mode)
        assertNull(presses.capture)
        assertTrue(presses.disarm().not())
    }

    @Test fun suspendCaptureStopsActiveOrContinuousMicWhileKeepingOverlayReady() {
        assertTrue(presses.arm())
        assertTrue(presses.select(MicrophoneMode.CONTINUOUS) { })
        assertEquals(MicrophoneMode.CONTINUOUS, presses.mode)
        var stops = 0
        assertTrue(presses.suspendCapture { stops++ })
        assertEquals(1, stops)
        assertTrue(presses.isValid)
        assertEquals(MicrophoneMode.PUSH_TO_TALK, presses.mode)
        assertNull(presses.capture)
        assertFalse(presses.suspendCapture { stops++ })
        assertEquals(1, stops)
    }

    @Test fun changingCaptureModesRevokesThePreviousTokenAndHoldStillRequiresAPress() {
        assertTrue(presses.arm())
        val hold = checkNotNull(presses.begin())
        var stops = 0
        assertTrue(presses.select(MicrophoneMode.CONTINUOUS) { stops++ })
        assertNotEquals(hold, presses.capture?.token)
        presses.release(hold) { error("stale hold release stopped continuous capture") }
        assertTrue(presses.select(MicrophoneMode.PUSH_TO_TALK) { stops++ })
        assertEquals(2, stops)
        assertNull(presses.capture)
    }
}
