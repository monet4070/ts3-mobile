package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.service.MicrophoneMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarPressTest {
    private val sent = mutableListOf<Boolean>()
    private val modes = mutableListOf<MicrophoneMode>()
    private val press = CarPress(true, { sent += it }, { modes += it })

    @Test fun releaseWhileWaitingCannotStartALateTransmission() {
        press.begin(MicrophoneMode.OFF, true)
        assertEquals(listOf(MicrophoneMode.PUSH_TO_TALK), modes)
        press.release()
        press.observe(MicrophoneMode.PUSH_TO_TALK, false, false)
        assertEquals(listOf(false), sent)
        assertFalse(press.held)
    }

    @Test fun activationAndReleaseAreIdempotent() {
        press.begin(MicrophoneMode.OFF, false)
        repeat(2) { press.observe(MicrophoneMode.PUSH_TO_TALK, false, false) }
        press.observe(MicrophoneMode.PUSH_TO_TALK, true, false)
        press.observe(MicrophoneMode.PUSH_TO_TALK, false, false)
        press.release()
        assertEquals(listOf(true, false), sent)
        assertFalse(press.active)
    }

    @Test fun blockedInputDoesNotChangeModeOrSend() {
        val blocked = CarPress(false, { sent += it }, { modes += it })
        blocked.begin(MicrophoneMode.OFF, true)
        blocked.begin(MicrophoneMode.PUSH_TO_TALK, false)
        assertEquals(emptyList<Boolean>(), sent)
        assertEquals(emptyList<MicrophoneMode>(), modes)
    }

    @Test fun permissionFailureAndExternalModeChangeReleaseAnActivePress() {
        press.begin(MicrophoneMode.PUSH_TO_TALK, true)
        press.observe(MicrophoneMode.PUSH_TO_TALK, false, true)
        press.begin(MicrophoneMode.PUSH_TO_TALK, false)
        press.observe(MicrophoneMode.OFF, false, false)
        assertEquals(listOf(true, false, true, false), sent)
    }

    @Test fun stoppingContinuousCaptureNeverLatchesPtt() {
        press.stop(MicrophoneMode.CONTINUOUS)
        assertEquals(listOf(MicrophoneMode.PUSH_TO_TALK), modes)
        assertEquals(listOf(false), sent)
    }
}
