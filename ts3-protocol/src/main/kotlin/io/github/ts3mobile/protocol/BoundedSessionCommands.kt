package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/** Shared bounded claim, FIFO submission and interruption rules for session commands. */
internal class BoundedSessionCommands(
    private val socket: LocalTeamspeakClientSocket,
    private val operation: (() -> Unit) -> Unit,
    private val submissionLock: ReentrantLock,
) {
    private val workerSlot = Semaphore(1)

    val isBusy: Boolean get() = workerSlot.availablePermits() == 0

    fun execute(
        command: SingleCommand,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
        waitForWorker: Boolean = false,
        submitWithinMs: Long = timeoutMs,
        onResponse: (Iterable<SingleCommand>) -> Unit = {},
    ): TextSendOutcome {
        val started = System.nanoTime()
        if (timeoutMs <= 0 || !canSubmit()) return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
        val submissionBudgetMs = minOf(timeoutMs, submitWithinMs)
        val submissionDeadline = started + TimeUnit.MILLISECONDS.toNanos(submissionBudgetMs)
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        // Only a shorter, explicit queue allowance can report contention before the
        // overall deadline. Expired control operations must not trigger busy retries.
        val queueTimeout =
            TextSendOutcome.NotSent(if (submissionBudgetMs < timeoutMs) TextNotSentReason.BUSY else TextNotSentReason.CONTEXT_CHANGED)
        val acquired =
            if (waitForWorker) {
                workerSlot.tryAcquire(submissionDeadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            } else {
                workerSlot.tryAcquire()
            }
        if (!acquired) return TextSendOutcome.NotSent(TextNotSentReason.BUSY)
        val completed = CountDownLatch(1)
        val submission = AtomicReference(Submission.READY)
        val result = AtomicReference<TextSendOutcome>(TextSendOutcome.Unknown)
        val worker =
            Thread({
                try {
                    operation {
                        val remaining = submissionDeadline - System.nanoTime()
                        if (remaining <= 0 || !submissionLock.tryLock(remaining, TimeUnit.NANOSECONDS)) {
                            result.set(queueTimeout)
                            return@operation
                        }
                        val response =
                            try {
                                val ready = (socket as? StateAwareTeamspeakClientSocket)?.awaitCommandTurn(submissionDeadline) != false
                                if (!ready) {
                                    result.set(
                                        if (canSubmit()) queueTimeout else TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED),
                                    )
                                    return@operation
                                }
                                if (!canSubmit() || Thread.currentThread().isInterrupted || System.nanoTime() >= submissionDeadline) {
                                    result.set(TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED))
                                    return@operation
                                }
                                // The previous command has left TS3j. Only this worker can initiate the next write.
                                if (!submission.compareAndSet(Submission.READY, Submission.CLAIMED)) {
                                    result.set(TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED))
                                    return@operation
                                }
                                socket.executeCommand(command)
                            } finally {
                                submissionLock.unlock()
                            }
                        val waitMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                        if (waitMs > 0) {
                            onResponse(response.get(waitMs))
                            result.set(TextSendOutcome.Accepted)
                        }
                    }
                } catch (error: CommandException) {
                    result.set(TextSendOutcome.Rejected(classifyTextRejection(error.errorId), error.errorId))
                } catch (_: Exception) {
                    result.set(
                        if (submission.get() == Submission.CLAIMED) {
                            TextSendOutcome.Unknown
                        } else {
                            TextSendOutcome.NotSent(
                                TextNotSentReason.CONTEXT_CHANGED,
                            )
                        },
                    )
                } finally {
                    workerSlot.release()
                    completed.countDown()
                }
            }, "TS3J/TextCommand").apply { isDaemon = true }
        try {
            try {
                worker.start()
            } catch (error: Throwable) {
                workerSlot.release()
                throw error
            }
            if (!completed.await(submissionDeadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                if (submission.compareAndSet(Submission.READY, Submission.ABANDONED)) return queueTimeout
                if (!completed.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) return TextSendOutcome.Unknown
            }
            return result.get()
        } finally {
            // An expired/cancelled caller must prevent an unclaimed submission.
            submission.compareAndSet(Submission.READY, Submission.ABANDONED)
            // Interrupting a response wait must not release the socket's command turn.
            if (worker.isAlive) worker.interrupt()
        }
    }

    private enum class Submission { READY, CLAIMED, ABANDONED }
}
