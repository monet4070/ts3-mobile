package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.protocol.ProtocolRole
import java.util.concurrent.TimeUnit

/** Optional metadata uses its own worker slot and yields admission to foreground commands. */
internal class Ts3jGroupCommands(
    private val runner: BoundedSessionCommands,
    private val foregroundBusy: () -> Boolean,
) {
    fun requestLists(isCurrent: () -> Boolean) {
        requestList("servergrouplist", isCurrent)
        requestList("channelgrouplist", isCurrent)
    }

    private fun requestList(
        name: String,
        isCurrent: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(QUERY_TIMEOUT_MS)
        while (isCurrent()) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) return
            if (!foregroundBusy()) {
                val outcome =
                    runner.execute(
                        SingleCommand(name, ProtocolRole.CLIENT),
                        remainingMs,
                        canSubmit = { isCurrent() && !foregroundBusy() },
                    )
                // Retry only if this optional request never entered the wire queue.
                if (outcome !is TextSendOutcome.NotSent) return
            }
            Thread.sleep(minOf(remainingMs, FOREGROUND_RECHECK_MS))
        }
    }

    private companion object {
        const val QUERY_TIMEOUT_MS = 1_500L
        const val FOREGROUND_RECHECK_MS = 25L
    }
}
