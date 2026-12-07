package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneCaptureControlTest {
    @Test fun observedScoLossRevokesQueuedAndPartialAudioBeforeTheHeadsetReturns() {
        val control = MicrophoneCaptureControl(1L)
        val assembler = CaptureInputAssembler()
        val sco = AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        assertTrue(control.observeRoute(7, sco))
        val beforeLoss = control.frames.revision()
        val routeBeforeLoss = control.routeRevision.get()
        assembler.prepare(beforeLoss)
        assertNull(assembler.append(ShortArray(240) { 1 }, 240))
        control.frames.publish(beforeLoss, listOf(byteArrayOf(1)), true)

        assertTrue(control.observeRoute(null, null))
        assertFalse(control.isOnRoute(7, sco))
        assertNull(control.frames.pollTimed())
        assertFalse(control.frames.isTransmitting())
        assertEquals(routeBeforeLoss + 1, control.routeRevision.get())
        assertFalse(control.observeRoute(null, null))
        assertTrue(control.observeRoute(7, sco))
        assertTrue(control.isOnRoute(7, sco))
        control.frames.publish(beforeLoss, listOf(byteArrayOf(2)), true)
        assertNull(control.frames.pollTimed())

        assembler.prepare(control.frames.revision())
        assertEquals(480, assembler.remaining)
        assertArrayEquals(ShortArray(480) { 3 }, assembler.append(ShortArray(480) { 3 }, 480))
    }
}
