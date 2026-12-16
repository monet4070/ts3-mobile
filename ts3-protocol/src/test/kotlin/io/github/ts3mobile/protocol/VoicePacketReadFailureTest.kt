package io.github.ts3mobile.protocol

import org.bouncycastle.crypto.InvalidCipherTextException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.BufferUnderflowException

class VoicePacketReadFailureTest {
    @Test fun classifiesAllNonFatalVoiceAndWhisperReadCauses() {
        val cases =
            listOf(
                Exception("Problem reading VOICE", IOException("failed to decrypt VOICE", InvalidCipherTextException("mac"))) to
                    NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.DECRYPT_FAILED),
                Exception("Problem reading VOICE", IllegalArgumentException("VOICEpacket is fragment, but not splittable")) to
                    NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.INVALID_FLAGS),
                Exception("Problem reading VOICE", NegativeArraySizeException("-1")) to
                    NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.INVALID_LENGTH),
                Exception("Problem reading VOICE_WHISPER", BufferUnderflowException()) to
                    NonFatalVoicePacketReadFailure(true, VoicePacketReadFailureReason.INVALID_LENGTH),
                Exception("Problem reading VOICE", IllegalArgumentException("invalid index: 99")) to
                    NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.UNSUPPORTED_CODEC),
                Exception("Problem reading VOICE_WHISPER", IllegalStateException("unexpected state")) to
                    NonFatalVoicePacketReadFailure(true, VoicePacketReadFailureReason.OTHER),
            )

        cases.forEach { (error, expected) ->
            assertEquals(expected, error.classifyNonFatalVoiceReadFailure())
        }
    }

    @Test fun doesNotClassifyControlTransportOrJvmErrorsAsNonFatalVoiceFailures() {
        assertNull(Exception("Problem reading COMMAND", IOException("failed to decrypt COMMAND")).classifyNonFatalVoiceReadFailure())
        assertNull(Exception("Problem reading COMMAND_LOW", IllegalArgumentException("bad fragment")).classifyNonFatalVoiceReadFailure())
        assertNull(IOException("Problem reading VOICE", NegativeArraySizeException("-1")).classifyNonFatalVoiceReadFailure())
        assertNull(Exception("Problem reading VOICE").classifyNonFatalVoiceReadFailure())
        assertNull(Exception("Problem reading VOICE", AssertionError("fatal jvm error")).classifyNonFatalVoiceReadFailure())
        assertNull(IOException("socket closed").classifyNonFatalVoiceReadFailure())
    }

    @Test fun throttlingIsIndependentByReasonAndCapsEachConnection() {
        var now = -1_000_000_000L
        val gate = VoiceReadFailureLogGate { now }
        val reason = VoicePacketReadFailureReason.INVALID_LENGTH
        repeat(3) { assertEquals(it + 1L, gate.recordAndShouldReport(reason)) }
        assertNull(gate.recordAndShouldReport(reason))
        assertEquals(1L, gate.recordAndShouldReport(VoicePacketReadFailureReason.DECRYPT_FAILED))
        for (seconds in listOf(5, 30, 300)) {
            now += seconds * 1_000_000_000L - 1
            assertNull(gate.recordAndShouldReport(reason))
            now++
            assertTrue(gate.recordAndShouldReport(reason) != null)
        }
        repeat(10_000) {
            now += 5_000_000_000L
            assertNull(gate.recordAndShouldReport(reason))
        }
        assertEquals(1L, VoiceReadFailureLogGate { now }.recordAndShouldReport(reason))
    }

    @Test fun failureReasonDiagnosticCodesAreUniqueAndStable() {
        val codes = VoicePacketReadFailureReason.entries.map { it.diagnosticCode }
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L, 5L), codes)
        assertTrue(codes.all { it >= 0L })
        assertFalse(codes.isEmpty())
    }
}
