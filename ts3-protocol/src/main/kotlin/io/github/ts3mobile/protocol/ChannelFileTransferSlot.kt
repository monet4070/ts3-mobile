package io.github.ts3mobile.protocol

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One transfer at a time. One explicit request may reserve the slot after an automatic preview. */
internal class ChannelFileTransferSlot(private val waitMs: Long = 35_000L) {
    private val lock = ReentrantLock()
    private val released = lock.newCondition()
    private var active: Transfer? = null
    private var manualWaiting = false
    private var closed = false

    fun acquire(
        automatic: Boolean,
        canStart: () -> Boolean,
    ): ChannelFileFailure? {
        if (!canStart()) return ChannelFileFailure.SESSION_CHANGED
        lock.withLock {
            if (closed) return ChannelFileFailure.SESSION_CHANGED
            if (manualWaiting) return ChannelFileFailure.BUSY
            if (active == null) {
                active = if (automatic) Transfer.AUTOMATIC else Transfer.MANUAL
                return null
            }
            if (automatic || active == Transfer.MANUAL) return ChannelFileFailure.BUSY
            manualWaiting = true
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        try {
            // Evaluate the session and upload-cancellation gates outside our lock.
            while (canStart()) {
                lock.withLock {
                    if (closed) return ChannelFileFailure.SESSION_CHANGED
                    if (active == null) {
                        active = Transfer.MANUAL
                        return null
                    }
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0L) return ChannelFileFailure.TIMED_OUT
                    released.awaitNanos(minOf(remaining, CANCELLATION_CHECK_NANOS))
                }
            }
            return ChannelFileFailure.SESSION_CHANGED
        } finally {
            lock.withLock { manualWaiting = false }
        }
    }

    fun release() =
        lock.withLock {
            active = null
            released.signalAll()
        }

    fun close() =
        lock.withLock {
            closed = true
            released.signalAll()
        }

    private enum class Transfer { AUTOMATIC, MANUAL }

    private companion object {
        val CANCELLATION_CHECK_NANOS: Long = TimeUnit.MILLISECONDS.toNanos(100)
    }
}
