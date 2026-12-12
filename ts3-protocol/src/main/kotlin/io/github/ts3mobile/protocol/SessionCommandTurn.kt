package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.Command
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * TS3j sends its next queued command on the thread completing the previous one.
 * Keep that queue one command deep, even after the original caller stops waiting.
 * The receiver never takes the adapter's submission lock.
 */
internal class SessionCommandTurn {
    private val active = AtomicReference<CountDownLatch?>()

    @Volatile
    private var closed = false

    fun awaitIdle(deadlineNanos: Long): Boolean {
        if (closed) return false
        val previous = active.get() ?: return !closed
        if (!previous.await(deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS)) return false
        return !closed
    }

    fun <T> submit(
        command: Command,
        execute: () -> T,
    ): T {
        if (closed) throw IllegalStateException("Session command turn is closed")
        val turn = CountDownLatch(1)
        check(active.compareAndSet(null, turn)) { "Previous session command is still pending" }
        if (closed) {
            release(turn)
            throw IllegalStateException("Session command turn is closed")
        }
        try {
            return execute()
        } catch (failure: Exception) {
            // The pinned library assigns return_code before taking ownership. A write
            // failure after that point can still be followed by a terminal reply.
            if (command.parameters.none { it.name == "return_code" }) release(turn)
            throw failure
        }
    }

    fun processTerminalReply(process: () -> Unit) {
        val turn = active.get()
        process()
        // The future may be signalled before TS3j removes the completed command.
        if (turn != null) release(turn)
    }

    fun close() {
        closed = true
        active.getAndSet(null)?.countDown()
    }

    private fun release(turn: CountDownLatch) {
        if (active.compareAndSet(turn, null)) turn.countDown()
    }
}
