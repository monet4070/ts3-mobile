package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.SignaledEncodedVoiceSource
import io.github.ts3mobile.protocol.VoiceAvailabilitySignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneVoiceSourceTest {
    @Test fun wakeupFollowsAuthorizedCaptureAndRetiredObserversCannotRemoveTheirReplacements() {
        val captureSignal = VoiceAvailabilitySignal()
        val source =
            MicrophoneVoiceSource(
                object : SignaledEncodedVoiceSource {
                    override fun isReady() = true

                    override fun pollEncodedFrame() = byteArrayOf(1)

                    override fun observeVoiceAvailability(onChange: () -> Unit) = captureSignal.observe(onChange)
                },
            )
        var oldSignals = 0
        var signals = 0
        val old = checkNotNull(source.observeVoiceAvailability { oldSignals++ })
        val current = checkNotNull(source.observeVoiceAvailability { signals++ })
        old.close()

        captureSignal.signal()
        assertEquals(0, signals)
        assertTrue(source.tryEnable(source.currentRevision()))
        assertEquals(1, signals)
        captureSignal.signal()
        assertEquals(2, signals)
        source.disable()
        assertEquals(3, signals)
        captureSignal.signal()
        assertEquals(3, signals)

        current.close()
        assertTrue(source.tryEnable(source.currentRevision()))
        captureSignal.signal()
        assertEquals(3, signals)
        assertEquals(0, oldSignals)
    }

    @Test fun closingSendBoundaryImmediatelyHidesCaptureEvenBeforeResourcesStop() {
        var polls = 0
        val capture =
            object : EncodedVoiceSource {
                override val isTransmitting = true

                override fun isReady() = true

                override fun pollEncodedFrame(): ByteArray {
                    polls++
                    return byteArrayOf(1)
                }
            }
        val source = MicrophoneVoiceSource(capture)
        assertFalse(source.isReady())
        assertTrue(source.tryEnable(source.currentRevision()))
        assertTrue(source.isTransmitting)
        assertTrue(source.isReady())
        assertEquals(1, source.pollEncodedFrame()!!.single().toInt())
        source.disable()
        assertFalse(source.isTransmitting)
        assertFalse(source.isReady())
        assertNull(source.pollEncodedFrame())
        assertEquals(1, polls)
    }

    @Test fun offInvalidatesAnInFlightStartEvenWhenSendBoundaryWasAlreadyClosed() {
        val source =
            MicrophoneVoiceSource(
                object : EncodedVoiceSource {
                    override fun isReady() = true

                    override fun pollEncodedFrame() = byteArrayOf(1)
                },
            )
        val startingRevision = source.currentRevision()
        source.disable()
        assertFalse(source.tryEnable(startingRevision))
        assertNull(source.pollEncodedFrame())
        assertTrue(source.tryEnable(source.currentRevision()))
        assertTrue(source.isReady())
    }

    @Test fun authorizationIsRecheckedAfterPollingAndOnlyNonemptyFramesAreCounted() {
        var authorized = true
        var payload = byteArrayOf()
        var duringPoll: () -> Unit = {}
        var frames = 0
        val source =
            MicrophoneVoiceSource(
                object : EncodedVoiceSource {
                    override fun isReady() = true

                    override fun pollEncodedFrame() = payload.also { duringPoll() }
                },
            )
        assertTrue(source.tryEnable(source.currentRevision(), { authorized }, { frames++ }))
        assertEquals(0, source.pollEncodedFrame()?.size)
        assertEquals(0, frames)
        payload = byteArrayOf(1)
        assertEquals(1, source.pollEncodedFrame()?.size)
        duringPoll = { authorized = false }
        assertNull(source.pollEncodedFrame())
        assertEquals(1, frames)
    }
}
