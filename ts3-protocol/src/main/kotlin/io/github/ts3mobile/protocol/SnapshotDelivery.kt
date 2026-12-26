package io.github.ts3mobile.protocol

/**
 * One consumer calls the listener outside both locks. Publishers enqueue under
 * the session gate, so a newer snapshot can replace the entire pending state.
 * A detached socket cannot enqueue again, including after its terminal event.
 */
internal class SnapshotDelivery {
    private var epoch = 0L
    private var delivering = false
    private var pending: (() -> Unit)? = null

    @Synchronized
    fun invalidate() {
        epoch++
        pending = null
    }

    /** The caller that acquires delivery must drain after leaving the session gate. */
    @Synchronized
    fun enqueue(callback: () -> Unit): Boolean {
        val owner = epoch
        pending = { if (isCurrent(owner)) callback() }
        if (delivering) return false
        delivering = true
        return true
    }

    @Synchronized
    private fun isCurrent(owner: Long) = epoch == owner

    @Synchronized
    private fun take(): (() -> Unit)? {
        val next = pending
        pending = null
        if (next == null) delivering = false
        return next
    }

    fun drain() {
        while (true) {
            val next = take() ?: return
            next()
        }
    }
}
