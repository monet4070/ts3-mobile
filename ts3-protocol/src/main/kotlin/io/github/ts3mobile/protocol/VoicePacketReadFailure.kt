package io.github.ts3mobile.protocol

import org.bouncycastle.crypto.InvalidCipherTextException
import java.nio.BufferUnderflowException

/**
 * Closed classification of single-packet voice/whisper read failures reported
 * by ts3j's receive loop.
 *
 * Numeric codes are persisted in privacy-safe diagnostics; never include raw
 * exception messages, server endpoints, or packet bytes.
 */
enum class VoicePacketReadFailureReason(
    val diagnosticCode: Long,
) {
    OTHER(0L),
    DECRYPT_FAILED(1L),
    INVALID_FLAGS(2L),
    INVALID_LENGTH(3L),
    UNSUPPORTED_CODEC(4L),
    SESSION_MARKER_MISMATCH(5L),
}

internal data class NonFatalVoicePacketReadFailure(
    val isWhisper: Boolean,
    val reason: VoicePacketReadFailureReason,
)

/**
 * Recognizes the single-packet exception wrapper emitted by ts3j's
 * `AbstractTeamspeakClientSocket.readPacket()` when decrypting or parsing one
 * incoming `VOICE` or `VOICE_WHISPER` datagram fails before the loop continues.
 *
 * Control-packet errors, transport I/O failures, and JVM [Error]s never match
 * and continue to flow through the fatal connection-failure path.
 */
internal fun Throwable.classifyNonFatalVoiceReadFailure(): NonFatalVoicePacketReadFailure? {
    if (this::class.java != Exception::class.java) return null
    val isWhisper =
        when (message) {
            VOICE_READ_ERROR_MESSAGE -> false
            VOICE_WHISPER_READ_ERROR_MESSAGE -> true
            else -> return null
        }
    val inner = cause ?: return null
    if (inner is Error) return null
    return NonFatalVoicePacketReadFailure(
        isWhisper = isWhisper,
        reason = inner.classifyVoiceReadCause(),
    )
}

/** Per socket and reason. The finite budget also bounds journal writes over a long session. */
internal class VoiceReadFailureLogGate(
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private class Bucket {
        var count = 0L
        var emitted = 0
        var lastNanos = 0L
    }

    private val buckets = VoicePacketReadFailureReason.entries.associateWith { Bucket() }

    @Synchronized
    fun recordAndShouldReport(reason: VoicePacketReadFailureReason): Long? {
        val bucket = buckets.getValue(reason)
        bucket.count++
        val delay = DELAYS_NANOS.getOrNull(bucket.emitted) ?: return null
        val now = clockNanos()
        if (delay > 0 && now - bucket.lastNanos < delay) return null
        bucket.emitted++
        bucket.lastNanos = now
        return bucket.count
    }

    private companion object {
        val DELAYS_NANOS = longArrayOf(0, 0, 0, 5_000_000_000, 30_000_000_000, 300_000_000_000)
    }
}

private fun Throwable.classifyVoiceReadCause(): VoicePacketReadFailureReason {
    val visited = mutableSetOf<Throwable>()
    var cursor: Throwable? = this
    while (cursor != null && visited.add(cursor)) {
        if (cursor is InvalidCipherTextException) {
            return VoicePacketReadFailureReason.DECRYPT_FAILED
        }
        if (cursor is NegativeArraySizeException || cursor is BufferUnderflowException) {
            return VoicePacketReadFailureReason.INVALID_LENGTH
        }
        if (cursor is IllegalArgumentException) {
            val detail = cursor.message.orEmpty()
            return when {
                detail == "voice session marker mismatch" -> VoicePacketReadFailureReason.SESSION_MARKER_MISMATCH
                detail.contains("fragment", ignoreCase = true) -> VoicePacketReadFailureReason.INVALID_FLAGS
                detail.contains("invalid index", ignoreCase = true) -> VoicePacketReadFailureReason.UNSUPPORTED_CODEC
                detail.contains("too short", ignoreCase = true) -> VoicePacketReadFailureReason.INVALID_LENGTH
                else -> VoicePacketReadFailureReason.OTHER
            }
        }
        if (cursor.message?.contains("failed to decrypt", ignoreCase = true) == true) {
            return VoicePacketReadFailureReason.DECRYPT_FAILED
        }
        cursor = cursor.cause
    }
    return VoicePacketReadFailureReason.OTHER
}

private const val VOICE_READ_ERROR_MESSAGE = "Problem reading VOICE"
private const val VOICE_WHISPER_READ_ERROR_MESSAGE = "Problem reading VOICE_WHISPER"
