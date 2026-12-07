package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.sanitizedFailureTypes

/** Coalesces pending snapshots while an observer is busy. The observer never owns the state monitor. */
internal class CaptureStateDelivery(private val deliver: (MicrophoneCaptureState) -> Unit) {
    private var next: MicrophoneCaptureState? = null
    private var delivering = false

    @Synchronized fun offer(state: MicrophoneCaptureState) {
        next = state
    }

    fun dispatch() {
        synchronized(this) {
            if (delivering || next == null) return
            delivering = true
        }
        var drained = false
        try {
            while (true) {
                val state =
                    synchronized(this) {
                        val pending = next
                        if (pending == null) {
                            drained = true
                            delivering = false
                            return
                        }
                        next = null
                        pending
                    }
                try {
                    deliver(state)
                } catch (error: Exception) {
                    System.err.println("TS3_AUDIO: capture observer failed: ${error.sanitizedFailureTypes()}")
                }
            }
        } finally {
            if (!drained) synchronized(this) { delivering = false }
        }
    }
}
