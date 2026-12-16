package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.VoicePacketReadFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReceptionDiagnosticsTest {
    @Test fun isolatedFailuresDoNotTriggerAStallAndRecoveryPreservesSessionCounters() {
        var now = 0L
        val recorder = DiagnosticsRecorder { now }
        val decrypt = VoicePacketReadFailureReason.DECRYPT_FAILED
        repeat(100) {
            assertFalse(recorder.recordVoicePacketReadFailure(decrypt))
            now += 2_001L
        }
        repeat(19) { assertFalse(recorder.recordVoicePacketReadFailure(decrypt)) }
        assertNull(recorder.snapshot().voiceReceiveWarning)
        assertTrue(recorder.recordVoicePacketReadFailure(decrypt))
        assertEquals(decrypt, recorder.snapshot().voiceReceiveWarning)
        assertTrue(recorder.snapshot().toRedactedJson().contains("\"voiceReceiveWarning\":1"))
        recorder.recordVoiceFrameReceived()
        assertNull(recorder.snapshot().voiceReceiveWarning)
        repeat(1_000) {
            repeat(20) { assertFalse(recorder.recordVoicePacketReadFailure(decrypt)) }
            recorder.recordVoiceFrameReceived()
        }
        assertEquals(20_120L, recorder.snapshot().voicePacketReadFailures)
        assertEquals(20_120L, recorder.snapshot().voiceFramesDropped)
        assertEquals(0L, recorder.snapshot().failedConnections)
        recorder.resetSession()
        assertEquals(0L, recorder.snapshot().voicePacketReadFailures)
        repeat(19) { recorder.recordVoicePacketReadFailure(decrypt) }
        assertTrue(recorder.recordVoicePacketReadFailure(decrypt))
    }

    @Test fun unsupportedCodecHasItsOwnCounterAndAnImmediateWarning() {
        val recorder = DiagnosticsRecorder { 0L }
        val unsupported = VoicePacketReadFailureReason.UNSUPPORTED_CODEC
        recorder.recordVoiceFrameDropped()
        recorder.recordVoicePacketReadFailure(unsupported)
        assertEquals(unsupported, recorder.snapshot().voiceReceiveWarning)
        assertEquals(0L, recorder.snapshot().voicePacketReadFailures)
        assertEquals(2L, recorder.snapshot().voiceFramesDropped)
        recorder.recordConnectionSuccess()
        assertNull(recorder.snapshot().voiceReceiveWarning)
        assertEquals(1L, recorder.snapshot().unsupportedVoiceFrames)
        assertTrue(recorder.snapshot().toRedactedJson().contains("\"unsupportedVoiceFrames\":1"))
        recorder.resetSession()
        assertEquals(0L, recorder.snapshot().unsupportedVoiceFrames)
    }
}
