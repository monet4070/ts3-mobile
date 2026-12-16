package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.VoicePacketReadFailureReason

/** Accessed under the recorder lock. A channel change clears the warning but retains session totals. */
internal class VoiceReceptionDiagnostics {
    var readFailures = 0L
        private set
    var unsupported = 0L
        private set
    var warning: VoicePacketReadFailureReason? = null
        private set

    private var lastFailureMs = 0L
    private var consecutiveFailures = 0
    private var stallReported = false

    fun clearWarning() {
        consecutiveFailures = 0
        warning = null
    }

    fun record(
        reason: VoicePacketReadFailureReason,
        nowMs: Long,
    ): Boolean {
        if (nowMs - lastFailureMs !in 0..MAX_GAP_MS) clearWarning()
        lastFailureMs = nowMs
        if (reason == VoicePacketReadFailureReason.UNSUPPORTED_CODEC) {
            unsupported++
            warning = reason
        } else {
            readFailures++
        }
        if (consecutiveFailures < STALL_THRESHOLD) consecutiveFailures++
        if (consecutiveFailures < STALL_THRESHOLD) return false
        warning = reason
        if (stallReported) return false
        stallReported = true
        return true
    }

    private companion object {
        const val STALL_THRESHOLD = 20
        const val MAX_GAP_MS = 2_000L
    }
}
