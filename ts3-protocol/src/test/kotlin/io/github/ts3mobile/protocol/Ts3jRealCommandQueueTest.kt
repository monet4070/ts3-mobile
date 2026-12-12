package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState
import com.github.manevolent.ts3j.protocol.packet.PacketBody
import com.github.manevolent.ts3j.protocol.packet.PacketBody2Command
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Exercises [LocalTeamspeakClientSocketAdapter] against the real `LocalTeamspeakClientSocket`
 * FIFO `awaitingCommands` queue without overriding `executeCommand`.
 */
class Ts3jRealCommandQueueTest {
    private val socket =
        RealQueueSocket().apply {
            clientId = 7
            setState(ClientConnectionState.CONNECTED)
        }
    private val adapter = LocalTeamspeakClientSocketAdapter(socket, channelCommandTimeoutMs = 1_500)

    @After
    fun close() {
        socket.closeTransport()
        assertTrue(socket.awaitOperationsStopped(1_000))
    }

    @Test(timeout = 5_000)
    fun slowGroupQueryInRealTs3jQueueDrainsImmediateChatAndMoveBeforeSecondGroupQuery() {
        val groupThread = Thread { adapter.requestGroupLists() }.apply { isDaemon = true }
        groupThread.start()
        try {
            assertEquals("servergrouplist", socket.awaitWireCommand())

            val chatOutcome = AtomicReference<TextSendOutcome>()
            val chatThread =
                Thread {
                    chatOutcome.set(adapter.sendTextMessage(TextTarget.Channel(17), "hello", 1_500) { true })
                }.apply { isDaemon = true }
            chatThread.start()

            // While servergrouplist occupies ts3j's real FIFO head, sendtextmessage stays queued locally.
            assertEquals(null, socket.pollWireCommand(100))

            socket.replyOk()
            assertEquals("sendtextmessage", socket.awaitWireCommand())
            socket.replyOk()
            chatThread.join(1_000)
            assertEquals(TextSendOutcome.Accepted, chatOutcome.get())

            assertEquals("channelgrouplist", socket.awaitWireCommand())
            val moveError = AtomicReference<Throwable?>()
            val moveThread =
                Thread {
                    runCatching { adapter.joinChannel(21, "") }.onFailure(moveError::set)
                }.apply { isDaemon = true }
            moveThread.start()
            assertEquals(null, socket.pollWireCommand(100))

            socket.replyOk()
            assertEquals("clientmove", socket.awaitWireCommand())
            socket.replyOk()
            moveThread.join(1_000)
            assertEquals(null, moveError.get())

            groupThread.join(1_000)
            // The receiver handling replyOk must never inherit the next command's ACK wait.
            assertTrue(socket.writers.none { it === Thread.currentThread() })
            assertEquals(
                listOf("servergrouplist", "sendtextmessage", "channelgrouplist", "clientmove"),
                socket.wireHistory,
            )
        } finally {
            socket.closeTransport()
            groupThread.join(1_000)
        }
    }

    @Test(timeout = 5_000)
    fun blockedChatReportsBusyBeforeTheUiDeadlineAndNeverDrainsLater() {
        socket.executeCommand(SingleCommand("servergrouplist", ProtocolRole.CLIENT))
        assertEquals("servergrouplist", socket.awaitWireCommand())
        val outcome = adapter.sendTextMessage(TextTarget.Channel(17), "expired", 5_000) { true }
        assertEquals(TextSendOutcome.NotSent(TextNotSentReason.BUSY), outcome)
        socket.replyOk()
        assertTrue(socket.awaitOperationsStopped(1_000))
        assertEquals(listOf("servergrouplist"), socket.wireHistory)
    }

    @Test(timeout = 5_000)
    fun aTimedOutWriteRetainsItsTurnUntilLateRejectionAndExpiredMovesAreNeverReplayed() {
        assertEquals(TextSendOutcome.Unknown, adapter.sendTextMessage(TextTarget.Channel(17), "first", 150) { true })
        assertEquals("sendtextmessage", socket.awaitWireCommand())
        assertTrue(socket.awaitOperationsStopped(1_000))
        assertEquals(ControlStatus.NOT_SENT, adapter.moveClient(MoveClientRequest(4, 19), 100) { true }.status)
        socket.process(socket, SingleCommand.parse(ProtocolRole.SERVER, "error id=2568 msg=denied"))
        assertEquals(null, socket.pollWireCommand(80))
        val result = AtomicReference<LivenessProbeResult>()
        val probe = Thread { result.set(adapter.probeLivenessResult(1_000)) }.apply { start() }
        assertEquals("clientinfo", socket.awaitWireCommand())
        socket.replyOk()
        probe.join(1_000)
        assertEquals(LivenessProbeResult.SERVER_REPLIED, result.get())
        assertEquals(listOf("sendtextmessage", "clientinfo"), socket.wireHistory)
    }

    @Test(timeout = 5_000)
    fun aWaitingMoveRechecksTheTargetAfterThePreviousReply() {
        socket.executeCommand(SingleCommand("clientinfo", ProtocolRole.CLIENT))
        assertEquals("clientinfo", socket.awaitWireCommand())
        val valid = AtomicBoolean(true)
        val checked = CountDownLatch(1)
        val result = AtomicReference<ControlStatus>()
        val move =
            Thread {
                val outcome =
                    adapter.moveClient(MoveClientRequest(4, 19), 2_000) {
                        valid.get().also { checked.countDown() }
                    }
                result.set(outcome.status)
            }.apply { start() }
        assertTrue(checked.await(1, SECONDS))
        assertEquals(null, socket.pollWireCommand(80))
        valid.set(false)
        socket.replyOk()
        move.join(1_000)
        assertEquals(ControlStatus.NOT_SENT, result.get())
        assertEquals(listOf("clientinfo"), socket.wireHistory)
    }

    @Test(timeout = 5_000)
    fun anExpiredProbeNeverDrainsOrContaminatesTheNextProbe() {
        val moveError = AtomicReference<Throwable?>()
        val moveThread =
            Thread {
                runCatching { adapter.joinChannel(17, "") }.onFailure(moveError::set)
            }.apply { isDaemon = true }
        moveThread.start()
        try {
            assertEquals("clientmove", socket.awaitWireCommand())

            // Both attempts stay outside TS3j while the previous command owns the turn.
            assertEquals(LivenessProbeResult.NOT_SUBMITTED, adapter.probeLivenessResult(250L))
            assertEquals(listOf("clientmove"), socket.wireHistory)

            assertEquals(LivenessProbeResult.NOT_SUBMITTED, adapter.probeLivenessResult(1_500L))
            socket.replyOk()
            moveThread.join(1_000)
            assertEquals(null, moveError.get())
            assertEquals(null, socket.pollWireCommand(80))

            // When the queue is empty and clientinfo actually hits writePacket without a reply, it reports UNCONFIRMED.
            assertEquals(LivenessProbeResult.UNCONFIRMED, adapter.probeLivenessResult(250L))
            assertEquals("clientinfo", socket.awaitWireCommand())
        } finally {
            socket.closeTransport()
            moveThread.join(1_000)
        }
    }

    @Test(timeout = 5_000)
    fun livenessProbeDrainsAndConfirmsWhenBriefInFlightCommandClearsInTime() {
        val moveError = AtomicReference<Throwable?>()
        val moveThread =
            Thread {
                runCatching { adapter.joinChannel(17, "") }.onFailure(moveError::set)
            }.apply { isDaemon = true }
        moveThread.start()
        val probeOutcome = AtomicReference<LivenessProbeResult>()
        val probeThread = Thread { probeOutcome.set(adapter.probeLivenessResult(1_500L)) }.apply { isDaemon = true }
        try {
            assertEquals("clientmove", socket.awaitWireCommand())
            probeThread.start()
            Thread.sleep(80L)
            socket.replyOk()
            moveThread.join(1_000)
            assertEquals(null, moveError.get())

            assertEquals("clientinfo", socket.awaitWireCommand())
            socket.replyOk()
            probeThread.join(1_000)
            assertEquals(LivenessProbeResult.SERVER_REPLIED, probeOutcome.get())
            assertEquals(listOf("clientmove", "clientinfo"), socket.wireHistory)
        } finally {
            socket.closeTransport()
            moveThread.join(1_000)
            probeThread.join(1_000)
        }
    }

    @Test(timeout = 5_000)
    fun closingSocketImmediatelyUnblocksWaitingCommandAsContextChanged() {
        socket.executeCommand(SingleCommand("servergrouplist", ProtocolRole.CLIENT))
        assertEquals("servergrouplist", socket.awaitWireCommand())
        val outcome = AtomicReference<TextSendOutcome>()
        val started = CountDownLatch(1)
        val waiter =
            Thread {
                started.countDown()
                outcome.set(adapter.sendTextMessage(TextTarget.Channel(17), "hello", 4_000) { adapter.isConnected })
            }.apply { isDaemon = true }
        waiter.start()
        assertTrue(started.await(1, SECONDS))
        Thread.sleep(50L)
        val closeStart = System.nanoTime()
        socket.closeTransport()
        waiter.join(1_000)
        val elapsedMs = MILLISECONDS.convert(System.nanoTime() - closeStart, java.util.concurrent.TimeUnit.NANOSECONDS)
        assertTrue("Expected waiting command to return promptly on close, took ${elapsedMs}ms", elapsedMs < 500L)
        assertEquals(TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED), outcome.get())
        assertEquals(listOf("servergrouplist"), socket.wireHistory)
    }

    private class RealQueueSocket : StateAwareTeamspeakClientSocket() {
        val wireHistory = CopyOnWriteArrayList<String>()
        val writers = CopyOnWriteArrayList<Thread>()
        private val wireCommands = LinkedBlockingQueue<String>()

        override fun start() = Unit

        override fun close() {
            setState(ClientConnectionState.DISCONNECTED)
        }

        override fun writePacket(body: PacketBody) {
            if (body is PacketBody2Command) {
                val name = body.text.trim().substringBefore(' ')
                writers += Thread.currentThread()
                wireHistory += name
                wireCommands.add(name)
            }
        }

        fun awaitWireCommand(): String = checkNotNull(wireCommands.poll(2, SECONDS)) { "Expected wire command" }

        fun pollWireCommand(timeoutMs: Long): String? = wireCommands.poll(timeoutMs, MILLISECONDS)

        fun replyOk() {
            val reply =
                SingleCommand(
                    "error",
                    ProtocolRole.SERVER,
                    CommandSingleParameter("id", "0"),
                    CommandSingleParameter("msg", "ok"),
                )
            process(this, reply)
        }
    }
}
