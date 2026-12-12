package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.protocol.ProtocolRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SessionCommandTurnTest {
    private val turn = SessionCommandTurn()
    private val command = SingleCommand("clientinfo", ProtocolRole.CLIENT)

    @Test fun aPreRegistrationFailureDoesNotBlockTheNextWorker() {
        assertThrows(IOException::class.java) {
            turn.submit(command) { throw IOException("fixture unavailable") }
        }
        assertTrue(turn.awaitIdle(System.nanoTime()))
    }

    @Test fun aFailedWriteStillOwnsTheTurnThroughTheEndOfReplyProcessing() {
        assertThrows(IOException::class.java) {
            turn.submit(command) {
                command.add(CommandSingleParameter("return_code", "1"))
                throw IOException("fixture write")
            }
        }
        assertFalse(turn.awaitIdle(System.nanoTime()))
        turn.processTerminalReply {
            assertFalse(turn.awaitIdle(System.nanoTime()))
        }
        assertTrue(turn.awaitIdle(System.nanoTime()))
    }

    @Test fun closingWakesWaitingWorkersAndPreventsFurtherSubmissions() {
        turn.submit(command) {}
        val waiterResult = java.util.concurrent.atomic.AtomicReference<Boolean?>()
        val waiterStarted = java.util.concurrent.CountDownLatch(1)
        val waiter =
            Thread {
                waiterStarted.countDown()
                waiterResult.set(turn.awaitIdle(System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)))
            }.apply { start() }
        assertTrue(waiterStarted.await(1, java.util.concurrent.TimeUnit.SECONDS))
        turn.close()
        waiter.join(1_000)
        assertFalse(waiter.isAlive)
        assertFalse(waiterResult.get()!!)
        assertFalse(turn.awaitIdle(System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(1)))
        assertThrows(IllegalStateException::class.java) {
            turn.submit(command) {}
        }
    }
}
