package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.command.CommandProcessException
import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.event.ChannelListEvent
import com.github.manevolent.ts3j.event.ClientJoinEvent
import com.github.manevolent.ts3j.event.DisconnectedEvent
import com.github.manevolent.ts3j.event.TS3Event
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.identity.LocalIdentity
import com.github.manevolent.ts3j.protocol.PacketKind
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.statistics.PacketStatistics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class Ts3jSessionClientTest {
    @Test fun serverDisconnectSupersedesQueuedSnapshotsBehindASlowCallback() {
        val socket = FakeSocket()
        val recorder = RecordingListener()
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val listener =
            object : Ts3SessionListener by recorder {
                override fun onStatusChanged(status: ConnectionStatus) {
                    order += "status:" + status.phase
                }

                override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                    order += "snapshot:" + snapshot.currentChannelId
                    if (snapshot.currentChannelId == 10) {
                        entered.countDown()
                        release.await(3, SECONDS)
                    }
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        order.clear()
        val thread = Thread { socket.fireClientJoin(clientId = 7, channelId = 10, nickname = "Fixture") }
        thread.start()
        assertTrue(entered.await(2, SECONDS))
        socket.fireClientJoin(clientId = 7, channelId = 30, nickname = "Fixture")
        socket.fireDisconnected(reasonId = 3)
        release.countDown()
        thread.join(3000)
        client.close()
        assertEquals(listOf("snapshot:10", "status:DISCONNECTED", "snapshot:null"), order.toList())
    }

    @Test
    fun serverDisconnectPublishesStatusBeforeTheEmptySnapshot() {
        val socket = FakeSocket()
        val recorder = RecordingListener()
        val order = mutableListOf<String>()
        val listener =
            object : Ts3SessionListener by recorder {
                override fun onStatusChanged(status: ConnectionStatus) {
                    order += "status:${status.phase}"
                    recorder.onStatusChanged(status)
                }

                override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                    order += "snapshot:${snapshot.currentChannelId}"
                    recorder.onSnapshotChanged(snapshot)
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        order.clear()

        socket.fireDisconnected(reasonId = 3)

        assertEquals(listOf("status:DISCONNECTED", "snapshot:null"), order)
        client.close()
    }

    @Test
    fun invalidIdentityMaterialEmitsErrorInsteadOfLeavingConnecting() {
        val created = AtomicInteger()
        val listener = RecordingListener()
        val client =
            Ts3jSessionClient(
                Ts3jClientSocketFactory {
                    created.incrementAndGet()
                    FakeSocket()
                },
            )

        assertThrows(InvalidIdentityMaterial::class.java) {
            client.connect(testConfig(), "not-a-valid-identity", listener)
        }

        assertEquals(0, created.get())
        assertEquals(
            listOf(ConnectionPhase.CONNECTING, ConnectionPhase.ERROR),
            listener.statuses.map(ConnectionStatus::phase),
        )
        assertFalse(listener.statuses.last().retryable)
        client.close()
    }

    @Test
    fun preparationFailureClosesSocketAndReportsError() {
        val socket =
            FakeSocket().apply {
                beforeMicrophoneUpdate = { throw IllegalStateException("fixture microphone binding") }
            }
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        assertThrows(IllegalStateException::class.java) {
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        }

        assertEquals(1, socket.closeCalls)
        assertEquals(
            listOf(ConnectionPhase.CONNECTING, ConnectionPhase.ERROR),
            listener.statuses.map(ConnectionStatus::phase),
        )
        client.close()
    }

    @Test
    fun closeIsStickyAndRejectsNewConnectionsBeforeCreatingASocket() {
        val created = AtomicInteger()
        val client =
            Ts3jSessionClient(
                Ts3jClientSocketFactory {
                    created.incrementAndGet()
                    FakeSocket()
                },
            )
        client.close()
        val listener = RecordingListener()

        assertThrows(IllegalStateException::class.java) {
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        }

        assertEquals(0, created.get())
        assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
    }

    @Test
    fun throwingSnapshotCallbackDoesNotFailConnectOrStopSubsequentSnapshots() {
        val socket = FakeSocket()
        val recorder = RecordingListener()
        var snapshotCalls = 0
        val listener =
            object : Ts3SessionListener by recorder {
                override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                    snapshotCalls++
                    if (snapshotCalls == 1) throw IllegalStateException("fixture callback")
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        assertEquals(ConnectionPhase.CONNECTED, recorder.statuses.last().phase)
        assertEquals(0, socket.closeCalls)

        socket.fireClientJoin(clientId = 7, channelId = 10, nickname = "Fixture")
        assertEquals(2, snapshotCalls)
        assertTrue(client.transportConnected == true)
        client.close()
    }

    @Test
    fun throwingConnectedStatusCallbackDoesNotTearDownTheSession() {
        val socket = FakeSocket()
        val recorder = RecordingListener()
        var failedConnected = false
        val listener =
            object : Ts3SessionListener by recorder {
                override fun onStatusChanged(status: ConnectionStatus) {
                    recorder.onStatusChanged(status)
                    if (status.phase == ConnectionPhase.CONNECTED && !failedConnected) {
                        failedConnected = true
                        throw IllegalStateException("fixture status callback")
                    }
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        assertEquals(ConnectionPhase.CONNECTED, recorder.statuses.last().phase)
        assertEquals(0, socket.closeCalls)
        assertTrue(client.transportConnected == true)
        client.close()
    }

    @Test
    fun voiceSourceCannotReattachAfterConcurrentBoundedDisconnect() =
        runBlocking {
            val socket = FakeSocket()
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
            client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            socket.beforeMicrophoneUpdate = {
                entered.countDown()
                assertTrue(release.await(3, SECONDS))
            }
            val source =
                object : EncodedVoiceSource {
                    override val isTransmitting = false

                    override fun isReady() = false

                    override fun pollEncodedFrame(): ByteArray? = null
                }
            val setter = Thread { client.setVoiceSource(source) }.apply { start() }
            assertTrue(entered.await(3, SECONDS))
            val disconnect = async(Dispatchers.IO) { client.disconnectBounded(BUDGET_MS, REASON) {} }
            release.countDown()
            setter.join(3_000)

            assertEquals(DisconnectOutcome.SERVER_CONFIRMED, disconnect.await())
            assertNull(socket.lastMicrophone)
            client.close()
        }

    @Test fun readinessTimeoutClosesTheSocketWithoutPublishingConnected() {
        val socket = FakeSocket().apply { beforeSubscription = { throw SocketTimeoutException("fixture readiness deadline") } }
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        assertThrows(SocketTimeoutException::class.java) { client.connect(testConfig(), Ts3IdentityCodec.generate(), listener) }

        assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
        assertEquals(ConnectionPhase.ERROR, listener.statuses.last().phase)
        assertTrue(listener.statuses.last().retryable)
        assertEquals(1, socket.closeCalls)
        client.close()
    }

    @Test(timeout = 8_000)
    fun connectedAndIncomingEventsDoNotWaitForGroupLists() {
        val queryStarted = CountDownLatch(1)
        val releaseQuery = CountDownLatch(1)
        val groupsPublished = CountDownLatch(1)
        val recorder = RecordingListener()
        val group = Ts3GroupInfo(12, "Fixture member", null)
        val channelGroup = Ts3GroupInfo(5, "Channel Admin", null)
        val socket = FakeSocket()
        socket.beforeGroupLists = { isCurrent ->
            queryStarted.countDown()
            check(releaseQuery.await(3, SECONDS))
            if (isCurrent()) {
                socket.serverGroups = mapOf(group.id to group)
                socket.channelGroups = mapOf(channelGroup.id to channelGroup)
            }
        }
        val listener =
            object : Ts3SessionListener by recorder {
                override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                    if (snapshot.serverGroups[group.id] == group && snapshot.channelGroups[channelGroup.id] == channelGroup) {
                        groupsPublished.countDown()
                    }
                }
            }
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }).use { client ->
            try {
                client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
                assertTrue("Group requests should start asynchronously", queryStarted.await(2, SECONDS))
                assertEquals(ConnectionPhase.CONNECTED, recorder.statuses.last().phase)

                socket.fireVoice(8, 42)
                socket.fireText("hello")
                socket.firePoke("ready")
                assertEquals(42, recorder.voiceFrames.single().packetId)
                assertEquals("hello", recorder.texts.single().body)
                assertEquals("ready", recorder.pokes.single().body)

                releaseQuery.countDown()
                assertTrue("Group data must publish without any member events", groupsPublished.await(2, SECONDS))
            } finally {
                releaseQuery.countDown()
            }
        }
    }

    @Test(timeout = 8_000)
    fun replacingSessionCancelsItsGroupQueryAndDiscardsItsResults() {
        val queryStarted = CountDownLatch(1)
        val cancellationObserved = CountDownLatch(1)
        val releaseOldQuery = CountDownLatch(1)
        val oldSocket = FakeSocket()
        val newSocket = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(oldSocket, newSocket))
        val newListener = RecordingListener()
        val oldListener = RecordingListener()
        oldSocket.beforeGroupLists = { isCurrent ->
            queryStarted.countDown()
            try {
                releaseOldQuery.await(6, SECONDS)
            } catch (_: InterruptedException) {
                assertFalse(isCurrent())
                oldSocket.serverGroups = mapOf(12 to Ts3GroupInfo(12, "Late group", null))
                cancellationObserved.countDown()
            }
        }
        Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() }).use { client ->
            try {
                val identity = Ts3IdentityCodec.generate()
                client.connect(testConfig(), identity, oldListener)
                assertTrue(queryStarted.await(2, SECONDS))
                client.connect(testConfig(), identity, newListener)

                assertTrue(cancellationObserved.await(2, SECONDS))
                assertTrue(newListener.snapshots.all { it.serverGroups.isEmpty() })
                assertTrue(oldListener.snapshots.all { it.serverGroups.isEmpty() })
            } finally {
                releaseOldQuery.countDown()
            }
        }
    }

    @Test(timeout = 8_000)
    fun bulkChannelAndMemberEventsPublishFewerSnapshotsAndRetainEveryEntry() {
        val socket = FakeSocket()
        val publications = AtomicInteger()
        val fullRoom = CountDownLatch(1)
        val listener =
            object : Ts3SessionListener by RecordingListener() {
                override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                    publications.incrementAndGet()
                    if (snapshot.channels.size == 100 && snapshot.participants.size == 200) {
                        assertEquals(1, snapshot.currentChannelId)
                        assertEquals(199, snapshot.channels.single { it.id == 2 }.clientCount)
                        assertEquals(1, snapshot.channels.single { it.id == 1 }.clientCount)
                        fullRoom.countDown()
                    }
                }
            }
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }).use { session ->
            session.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
            socket.fireClientJoin(socket.clientId, 1, "Local fixture")
            repeat(100) { socket.fireChannelList(it + 1) }
            repeat(199) { socket.fireClientJoin(it + 20, 2, "Peer ${it + 20}") }

            assertTrue(fullRoom.await(3, SECONDS))
            val published = publications.get()
            println("Snapshot publications for a 300-event burst: $published")
            assertTrue("Publications for a 300-event burst: $published", published < 100)
        }
    }

    @Test
    fun anActiveTalkspurtRemainsReadyWhileItsQueueIsTemporarilyEmpty() {
        var active = true
        val frames = ArrayDeque(listOf(byteArrayOf(1, 2, 3, 4)))
        val source =
            object : EncodedVoiceSource {
                override val isTransmitting get() = active

                override fun isReady() = frames.isNotEmpty()

                override fun pollEncodedFrame() = frames.removeFirstOrNull()
            }
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        try {
            client.setVoiceSource(source)
            client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
            val microphone = checkNotNull(socket.lastMicrophone)
            assertEquals(4, microphone.provide().size)
            assertTrue("a transient queue gap ended the talkspurt", microphone.isReady)
            assertEquals(0, microphone.provide().size)
            active = false
            assertFalse(microphone.isReady)
        } finally {
            client.close()
        }
    }

    @Test
    fun theFacadeCarriesTheObservedCloneCategoryAndReleasesTheFailedSocket() {
        val failure = IllegalStateException("fixture wrapper", CommandProcessException("TOO MANY CLONES ALREADY CONNECTED"))
        val socket = FakeSocket(failureOnConnect = failure)
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        val thrown = runCatching { client.connect(testConfig(), Ts3IdentityCodec.generate(), listener) }.exceptionOrNull()
        assertEquals(failure, thrown)
        val status = listener.statuses.single { it.phase == ConnectionPhase.ERROR }
        assertEquals(ConnectionFailureCategory.CLONES_LIMIT, status.category)
        assertFalse(status.retryable)
        assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun aSuccessfulMoveDoesNotInventTheClientsLocation() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        socket.fireClientJoin(clientId = 7, channelId = 10, nickname = "Fixture")
        client.joinChannel(20)
        assertEquals(20, socket.joinedChannel)
        assertEquals(10, listener.snapshots.last().currentChannelId)
        socket.fireClientJoin(clientId = 7, channelId = 30, nickname = "Fixture")
        assertEquals(30, listener.snapshots.last().currentChannelId)
        client.close()
    }

    @Test
    fun aStaleJoinCannotMutateTheReplacementSessionSnapshot() {
        val joinEntered = CountDownLatch(1)
        val releaseJoin = CountDownLatch(1)
        val firstSocket = FakeSocket(joinEntered = joinEntered, releaseJoin = releaseJoin)
        val secondSocket = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(firstSocket, secondSocket))
        val firstListener = RecordingListener()
        val secondListener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })
        val identity = Ts3IdentityCodec.generate()

        client.connect(testConfig(), identity, firstListener)
        firstSocket.fireClientJoin(clientId = 7, channelId = 10, nickname = "Alice")

        val joinFailure = AtomicReference<Throwable?>()
        val joinThread =
            Thread {
                try {
                    client.joinChannel(20)
                } catch (error: Throwable) {
                    joinFailure.set(error)
                }
            }
        joinThread.start()
        assertTrue(joinEntered.await(1, SECONDS))

        client.connect(testConfig(), identity, secondListener)
        secondSocket.fireClientJoin(clientId = 7, channelId = 30, nickname = "Bob")
        releaseJoin.countDown()
        joinThread.join(1_000)

        assertFalse(joinThread.isAlive)
        assertNull(joinFailure.get())
        assertEquals(20, firstSocket.joinedChannel)
        assertTrue(secondListener.snapshots.isNotEmpty())
        assertEquals(30, secondListener.snapshots.last().participants.single().channelId)
        assertTrue(secondListener.snapshots.last().channels.isEmpty())
    }

    @Test
    fun aStaleDisconnectCallbackCannotClearTheReplacementSession() {
        val firstSocket = FakeSocket()
        val secondSocket = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(firstSocket, secondSocket))
        val firstListener = RecordingListener()
        val secondListener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })
        val identity = Ts3IdentityCodec.generate()

        client.connect(testConfig(), identity, firstListener)
        client.connect(testConfig(), identity, secondListener)
        firstSocket.fireDisconnected(reasonId = 4)

        assertTrue(secondSocket.isConnected)
        assertTrue(secondListener.statuses.none { it.phase == ConnectionPhase.DISCONNECTED })
        assertTrue(secondListener.snapshots.last().participants.isEmpty())
    }

    @Test
    fun failureDuringConnectedDeliveryIsReportedAfterConnected() {
        val socket = FakeSocket()
        val listener =
            RecordingListener { status ->
                if (status.phase == ConnectionPhase.CONNECTED) {
                    socket.emitException(IllegalStateException("background failure"))
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        assertEquals(
            listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED, ConnectionPhase.ERROR),
            listener.statuses.map(ConnectionStatus::phase),
        )
    }

    @Test
    fun failureBeforeConnectedDeliveryDoesNotPublishConnected() {
        val failure = IllegalStateException("handshake failed")
        val socket = FakeSocket(failureOnConnect = failure)
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        var thrown: Throwable? = null
        try {
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        } catch (error: Throwable) {
            thrown = error
        }

        assertNotNull(thrown)
        assertEquals(failure, thrown)
        assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
        assertEquals(1, listener.statuses.count { it.phase == ConnectionPhase.ERROR })
    }

    @Test
    fun verifyLivenessReportsAliveWhenTheReadOnlyRoundTripAnswers() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        assertTrue(runBlocking { client.verifyLiveness(100L) })
        assertEquals(1, socket.livenessProbes)
    }

    @Test
    fun verifyLivenessReportsDeadWhenTheRoundTripTimesOut() {
        val socket = FakeSocket()
        socket.livenessResult = false
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        assertFalse(runBlocking { client.verifyLiveness(100L) })
    }

    @Test
    fun verifyLivenessAfterCloseDoesNotProbeAStaleSocket() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
        client.close()

        assertFalse(runBlocking { client.verifyLiveness(100L) })
        assertEquals(0, socket.livenessProbes)
    }

    @Test(timeout = 5_000)
    fun cancellingAProbeInterruptsTheUnderlyingIoWait() =
        runBlocking {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val interrupted = CountDownLatch(1)
            val socket =
                FakeSocket().apply {
                    beforeLiveness = {
                        entered.countDown()
                        try {
                            release.await()
                        } catch (error: InterruptedException) {
                            interrupted.countDown()
                            throw error
                        }
                    }
                }
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
            try {
                client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
                val attempt =
                    async(kotlinx.coroutines.Dispatchers.Default) {
                        withTimeoutOrNull(1_000) { client.verifyLiveness(30_000) }
                    }
                try {
                    assertTrue(entered.await(2, SECONDS))
                    assertTrue(interrupted.await(2, SECONDS))
                    assertNull(attempt.await())
                } finally {
                    release.countDown()
                }
            } finally {
                client.close()
            }
        }

    @Test
    fun transportConnectedTracksTheLiveSocketWithoutProbing() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        assertEquals(true, client.transportConnected)
        assertEquals(0, socket.livenessProbes)
    }

    @Test
    fun transportConnectedReportsASilentSocketLossWithoutCallbacksOrProbes() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        // ts3j's idle watchdog clears its own connection state without emitting a
        // listener callback or an exception, so only this read-only property can
        // observe the silent loss.
        socket.markTransportDown()

        assertEquals(false, client.transportConnected)
        assertEquals(
            listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED),
            listener.statuses.map(ConnectionStatus::phase),
        )
        assertEquals(0, socket.livenessProbes)
    }

    @Test
    fun transportConnectedIsFalseWithoutASocketOrAfterClose() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        assertEquals(false, client.transportConnected)

        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
        assertEquals(true, client.transportConnected)

        client.close()
        assertEquals(false, client.transportConnected)
    }

    @Test
    fun transportConnectedIsNullForImplementationsThatDoNotExposeIt() {
        assertNull(MinimalSessionClient().transportConnected)
    }

    @Test
    fun transportConnectedIsNullWhileAServerDisconnectNotificationIsPending() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        // The transport already accepted the server's disconnect command while the
        // matching listener notification is still being dispatched.
        socket.pendingDisconnectNotification = true

        assertNull(client.transportConnected)
    }

    @Test
    fun transportConnectedIsNullAfterAReportedServerDisconnect() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        socket.fireDisconnected(reasonId = 4)

        assertTrue(listener.statuses.any { it.phase == ConnectionPhase.DISCONNECTED })
        assertNull(client.transportConnected)
    }

    @Test
    fun transportConnectedIsNullAfterAReportedProtocolFailure() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        socket.emitException(IllegalStateException("background failure"))

        assertEquals(ConnectionPhase.ERROR, listener.statuses.last().phase)
        assertNull(client.transportConnected)
    }

    @Test
    fun aNewConnectionAttemptClearsTheReportedFailure() {
        val firstSocket = FakeSocket()
        val secondSocket = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(firstSocket, secondSocket))
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })
        val identity = Ts3IdentityCodec.generate()

        client.connect(testConfig(), identity, RecordingListener())
        firstSocket.fireDisconnected(reasonId = 4)
        assertNull(client.transportConnected)

        client.connect(testConfig(), identity, RecordingListener())

        assertEquals(true, client.transportConnected)
    }

    @Test
    fun boundedDisconnectWithoutASessionCreatesNoSocket() {
        val created = AtomicInteger()
        val client =
            Ts3jSessionClient(
                Ts3jClientSocketFactory {
                    created.incrementAndGet()
                    FakeSocket()
                },
            )

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS) }

        assertEquals(DisconnectOutcome.NO_ACTIVE_SESSION, outcome)
        assertEquals(0, created.get())
    }

    @Test
    fun boundedDisconnectUsesTheCapturedSocketAndReportsItsOutcome() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket }, clockNanos = { 0L })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
        socket.boundedDisconnectOutcome = DisconnectOutcome.SERVER_CONFIRMED

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS, REASON) }

        assertEquals(DisconnectOutcome.SERVER_CONFIRMED, outcome)
        assertEquals(1, socket.boundedDisconnectCalls)
        assertEquals(BUDGET_MS, socket.boundedDisconnectBudget)
        assertEquals(REASON, socket.boundedDisconnectReason)
        // The old socket's microphone stops before the exit, so no further voice
        // frame can be sent while the server is still being asked to release us.
        assertNull(socket.lastMicrophone)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun boundedDisconnectDeductsPreparationTimeFromTheSocketBudget() {
        val socket = FakeSocket()
        val now = java.util.concurrent.atomic.AtomicLong(5_000_000L)
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket }, now::get)
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
        socket.beforeMicrophoneUpdate = { now.addAndGet(2_000_000L) }

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS, REASON) }

        assertEquals(DisconnectOutcome.SERVER_CONFIRMED, outcome)
        assertEquals(BUDGET_MS - 2, socket.boundedDisconnectBudget)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun boundedDisconnectDoesNotSubmitAfterPreparationExhaustsTheBudget() {
        val socket = FakeSocket()
        val now = java.util.concurrent.atomic.AtomicLong()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket }, now::get)
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
        socket.beforeMicrophoneUpdate = { now.addAndGet(BUDGET_MS * 1_000_000L) }

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS, REASON) }

        assertEquals(DisconnectOutcome.TIMED_OUT, outcome)
        assertEquals(0, socket.boundedDisconnectCalls)
        assertNull(socket.lastMicrophone)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun boundedDisconnectReportsFailedWhenTheSocketFails() {
        val socket = FakeSocket(boundedDisconnectFailure = IllegalStateException("transport is gone"))
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS) }

        assertEquals(DisconnectOutcome.FAILED, outcome)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun boundedDisconnectDropsTheOldListenerAndGeneration() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        socket.fireClientJoin(clientId = 7, channelId = 10, nickname = "Alice")
        val statusesBefore = listener.statuses.size
        val snapshotsBefore = listener.snapshots.size

        runBlocking { client.disconnectBounded(BUDGET_MS) }

        // Events from the replaced session must not reach the listener, and the
        // old failure handler must not report a second time.
        socket.fireClientJoin(clientId = 7, channelId = 99, nickname = "Late")
        socket.fireDisconnected(reasonId = 4)
        socket.emitException(IllegalStateException("late failure"))

        assertEquals(statusesBefore, listener.statuses.size)
        assertEquals(snapshotsBefore, listener.snapshots.size)
        assertEquals(false, client.transportConnected)
    }

    @Test
    fun repeatedBoundedDisconnectOnlyLeavesOnce() {
        val socket = FakeSocket()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        val first = runBlocking { client.disconnectBounded(BUDGET_MS) }
        val second = runBlocking { client.disconnectBounded(BUDGET_MS) }

        assertEquals(DisconnectOutcome.SERVER_CONFIRMED, first)
        assertEquals(DisconnectOutcome.NO_ACTIVE_SESSION, second)
        assertEquals(1, socket.boundedDisconnectCalls)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun boundedDisconnectDoesNotCloseTheReplacementSession() {
        val exitEntered = CountDownLatch(1)
        val releaseExit = CountDownLatch(1)
        val firstSocket =
            FakeSocket(
                onBoundedDisconnect = {
                    exitEntered.countDown()
                    releaseExit.await(2, SECONDS)
                },
            )
        val secondSocket = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(firstSocket, secondSocket))
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })
        val identity = Ts3IdentityCodec.generate()
        client.connect(testConfig(), identity, RecordingListener())

        val exitOutcome = AtomicReference<DisconnectOutcome?>()
        val exitThread =
            Thread {
                exitOutcome.set(runBlocking { client.disconnectBounded(BUDGET_MS) })
            }
        exitThread.start()
        assertTrue(exitEntered.await(1, SECONDS))

        client.connect(testConfig(), identity, RecordingListener())
        releaseExit.countDown()
        exitThread.join(1_000)

        assertFalse(exitThread.isAlive)
        assertEquals(DisconnectOutcome.SERVER_CONFIRMED, exitOutcome.get())
        assertEquals(1, firstSocket.closeCalls)
        assertEquals(0, secondSocket.closeCalls)
        assertEquals(true, secondSocket.isConnected)
    }

    @Test
    fun aSocketWithoutBoundedSupportIsReportedAsUnsupported() {
        val socket = FakeSocket(boundedDisconnectSupported = false)
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
        client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())

        val outcome = runBlocking { client.disconnectBounded(BUDGET_MS) }

        assertEquals(DisconnectOutcome.UNSUPPORTED, outcome)
        assertEquals(1, socket.closeCalls)
    }

    @Test
    fun theDefaultBoundedDisconnectIsUnsupported() {
        val outcome = runBlocking { MinimalSessionClient().disconnectBounded(BUDGET_MS) }

        assertEquals(DisconnectOutcome.UNSUPPORTED, outcome)
    }

    private fun testConfig() =
        ServerConfig(
            host = "localhost",
            nickname = "Test User",
        )

    @Test
    fun staleTextAdapterCannotDeliverIntoReplacementListener() {
        val first = FakeSocket()
        val second = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(first, second))
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })
        val oldListener = RecordingListener()
        val currentListener = RecordingListener()
        val identity = Ts3IdentityCodec.generate()
        client.connect(testConfig(), identity, oldListener)
        client.connect(testConfig(), identity, currentListener)
        first.fireText("stale")
        second.fireText("current")
        assertTrue(oldListener.texts.isEmpty())
        assertEquals(listOf("current"), currentListener.texts.map { it.body })
        client.close()
    }

    @Test
    fun unsupportedFacadeAndDisconnectedSendNeverClaimSuccess() =
        runBlocking {
            assertEquals(
                TextSendOutcome.Unsupported,
                MinimalSessionClient().sendTextMessage(TextTarget.Channel(1), "hello", 100),
            )
            assertEquals(
                TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED),
                Ts3jSessionClient().sendTextMessage(TextTarget.Channel(1), "hello", 100),
            )
        }

    @Test
    fun channelTextCannotCrossAVisitEvenWhenTheUserReturnsToTheSameChannel() =
        runBlocking {
            val socket = FakeSocket()
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
            client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
            socket.fireClientJoin(7, 10, "Fixture")
            val target = TextTarget.Channel(10)
            assertEquals(TextSendOutcome.Accepted, client.sendTextMessage(target, "now", 1_000))
            socket.beforeTextSubmit = {
                socket.fireClientJoin(7, 11, "Fixture")
                socket.fireClientJoin(7, 10, "Fixture")
            }
            assertEquals(
                TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED),
                client.sendTextMessage(target, "old", 1_000),
            )
            assertEquals(1, socket.textCalls)
            client.close()
        }

    @Test
    fun privateSendChecksExpectedIdentityBeforeAndAtQueueOwnership() =
        runBlocking {
            val socket = FakeSocket()
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })
            client.connect(testConfig(), Ts3IdentityCodec.generate(), RecordingListener())
            socket.fireClientJoin(8, 10, "Fixture", "first-uid")
            assertEquals(TextSendOutcome.Accepted, client.sendTextMessage(TextTarget.Private(8, "first-uid"), "private", 1_000))
            assertEquals(1, socket.textCalls)
            socket.beforeTextSubmit = { socket.fireClientJoin(8, 10, "Fixture", "replacement-uid") }
            assertEquals(
                TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED),
                client.sendTextMessage(TextTarget.Private(8, "first-uid"), "must not send", 1_000),
            )
            assertEquals(1, socket.textCalls)
            client.close()
        }

    @Test fun pokeUsesDistinctPortRechecksIdentityAndRejectsStaleIncomingAdapter() =
        runBlocking {
            val sockets = listOf(FakeSocket(), FakeSocket())
            var next = 0
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets[next++] })
            val old = RecordingListener()
            client.connect(testConfig(), Ts3IdentityCodec.generate(), old)
            sockets[0].fireClientJoin(8, 10, "Fixture", "first-uid")
            assertEquals(TextSendOutcome.Accepted, client.pokeClient(TextTarget.Private(8, "first-uid"), "", 1_000))
            assertEquals(1, sockets[0].pokeCalls)
            assertEquals(0, sockets[0].textCalls)
            sockets[0].beforeTextSubmit = { sockets[0].fireClientJoin(8, 10, "Fixture", "replacement") }
            assertEquals(
                TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED),
                client.pokeClient(TextTarget.Private(8, "first-uid"), "", 1_000),
            )
            sockets[0].firePoke("current")
            assertEquals(1, old.pokes.size)
            val replacement = RecordingListener()
            client.connect(testConfig(), Ts3IdentityCodec.generate(), replacement)
            sockets[0].firePoke("stale")
            sockets[1].firePoke("replacement")
            assertEquals(1, old.pokes.size)
            assertEquals(listOf("replacement"), replacement.pokes.map { it.body })
            client.close()
        }

    @Test fun serverDisconnectDuringSubscribeRejectsAttemptWithoutPublishingConnected() {
        for (reasonId in listOf(3, 4)) {
            val socket = FakeSocket()
            socket.beforeSubscription = { socket.fireDisconnected(reasonId) }
            val listener = RecordingListener()
            val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

            val thrown =
                assertThrows(ServerDisconnectedDuringConnectException::class.java) {
                    client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
                }

            assertEquals(reasonId != 4, thrown.isRetryableConnectionFailure())
            assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
            assertTrue(listener.statuses.none { it.phase == ConnectionPhase.ERROR })
            val disconnected = listener.statuses.last()
            assertEquals(ConnectionPhase.DISCONNECTED, disconnected.phase)
            assertEquals(reasonId != 4, disconnected.retryable)
            assertEquals(1, socket.closeCalls)
            assertNull(client.transportConnected)
            client.close()
        }
    }

    @Test fun serverDisconnectDuringConnectedDeliveryIsReportedAfterConnected() {
        val socket = FakeSocket()
        val listener =
            RecordingListener { status ->
                if (status.phase == ConnectionPhase.CONNECTED) {
                    socket.fireDisconnected(reasonId = 3)
                }
            }
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { socket })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        assertEquals(
            listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED, ConnectionPhase.DISCONNECTED),
            listener.statuses.map(ConnectionStatus::phase),
        )
        assertEquals(1, socket.closeCalls)
        assertNull(client.transportConnected)
        client.close()
    }

    @Test fun transientTs3jHandshakeWidthFailuresRetryUpToThreeAttemptsAndEventuallySucceed() {
        val first = FakeSocket(failureOnConnect = ts3jHandshakeWidthError())
        val second = FakeSocket(failureOnConnect = ts3jHandshakeWidthError())
        val third = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(first, second, third))
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

        assertTrue(sockets.isEmpty())
        assertEquals(1, first.closeCalls)
        assertEquals(1, second.closeCalls)
        assertEquals(0, third.closeCalls)
        assertEquals(listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED), listener.statuses.map(ConnectionStatus::phase))
        assertEquals(true, client.transportConnected)
        client.close()
    }

    @Test fun exhaustedTs3jHandshakeWidthRetriesCloseAllSocketsAndEmitSingleRetryableError() {
        val created = mutableListOf<FakeSocket>()
        val listener = RecordingListener()
        val client =
            Ts3jSessionClient(
                Ts3jClientSocketFactory {
                    FakeSocket(failureOnConnect = ts3jHandshakeWidthError()).also { created += it }
                },
            )

        val thrown =
            assertThrows(ArrayIndexOutOfBoundsException::class.java) {
                client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
            }

        assertTrue(thrown.isTs3jHandshakeWidthFailure())
        assertEquals(3, created.size)
        assertTrue(created.all { it.closeCalls == 1 })
        assertTrue(listener.statuses.none { it.phase == ConnectionPhase.CONNECTED })
        assertEquals(1, listener.statuses.count { it.phase == ConnectionPhase.ERROR })
        assertTrue(listener.statuses.last().retryable)
        client.close()
    }

    @Test fun lateEventsVoiceAndDisconnectFromRetriedSocketCannotPolluteReplacementAttempt() {
        val first = FakeSocket(failureOnConnect = ts3jHandshakeWidthError())
        val second = FakeSocket()
        val sockets = ConcurrentLinkedQueue(listOf(first, second))
        val listener = RecordingListener()
        val client = Ts3jSessionClient(Ts3jClientSocketFactory { sockets.remove() })

        client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
        second.fireClientJoin(clientId = 20, channelId = 1, nickname = "Active")

        // Retried first socket emits late snapshot/text/poke/voice/disconnect/exception events.
        first.fireClientJoin(clientId = 99, channelId = 2, nickname = "Ghost")
        first.fireText("stale text")
        first.firePoke("stale poke")
        first.fireVoice(clientId = 99, packetId = 1)
        first.fireWhisper(clientId = 99, packetId = 2)
        first.fireDisconnected(reasonId = 4)
        first.emitException(IllegalStateException("stale exception"))

        second.fireClientJoin(clientId = 21, channelId = 1, nickname = "Active2")
        second.fireVoice(clientId = 20, packetId = 3)
        second.fireWhisper(clientId = 20, packetId = 4)

        assertEquals(listOf(20, 21), listener.snapshots.last().participants.map(Ts3Participant::id))
        assertTrue(listener.texts.isEmpty())
        assertTrue(listener.pokes.isEmpty())
        assertEquals(listOf(3 to false, 4 to true), listener.voiceFrames.map { it.packetId to it.isWhisper })
        assertEquals(listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED), listener.statuses.map(ConnectionStatus::phase))
        assertEquals(true, client.transportConnected)
        client.close()
    }

    @Test fun prioritySpeakerFromInitialClientViewAndDynamicUpdateReachesSnapshots() {
        val socket = FakeSocket()
        socket.beforeSubscription = {
            socket.fireCommand(
                "notifycliententerview clid=20 ctid=1 client_type=0 client_nickname=Priority " +
                    "client_unique_identifier=fixture-priority client_input_muted=0 client_output_muted=0 " +
                    "client_flag_talking=0 client_is_priority_speaker=1",
            )
        }
        val listener = RecordingListener()
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }).use { client ->
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
            assertTrue(listener.snapshots.last().participants.single { it.id == 20 }.isPrioritySpeaker)
            socket.fireCommand("notifyclientupdated clid=20 client_is_priority_speaker=0")
            assertFalse(listener.snapshots.last().participants.single { it.id == 20 }.isPrioritySpeaker)
        }
    }

    @Test fun nonFatalVoiceAndWhisperReadFailuresKeepSessionOpenAndThrottleDiagnostics() {
        var now = 10_000_000_000L
        val socket = FakeSocket()
        val listener = RecordingListener()
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }, clockNanos = { now }).use { client ->
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

            socket.emitException(Exception("Problem reading VOICE", NegativeArraySizeException("-1")))
            socket.emitException(
                Exception("Problem reading VOICE", IllegalArgumentException("VOICEpacket is fragment, but not splittable")),
            )
            socket.emitException(Exception("Problem reading VOICE_WHISPER", IllegalArgumentException("invalid index: 99")))
            repeat(17) { socket.emitException(Exception("Problem reading VOICE", NegativeArraySizeException("-1"))) }
            assertEquals(20, listener.droppedVoicePackets)
            assertEquals(5, listener.voiceReadFailures.size)
            now += 5_000_000_000L
            socket.emitException(
                Exception(
                    "Problem reading VOICE",
                    java.io.IOException("failed to decrypt VOICE", org.bouncycastle.crypto.InvalidCipherTextException("mac")),
                ),
            )

            assertTrue(listener.statuses.none { it.phase == ConnectionPhase.ERROR })
            assertEquals(ConnectionPhase.CONNECTED, listener.statuses.last().phase)
            assertEquals(0, socket.closeCalls)
            assertEquals(
                listOf(
                    VoicePacketReadFailureReason.INVALID_LENGTH,
                    VoicePacketReadFailureReason.INVALID_FLAGS,
                    VoicePacketReadFailureReason.UNSUPPORTED_CODEC,
                    VoicePacketReadFailureReason.INVALID_LENGTH,
                    VoicePacketReadFailureReason.INVALID_LENGTH,
                    VoicePacketReadFailureReason.DECRYPT_FAILED,
                ),
                listener.voiceReadFailures,
            )

            socket.fireVoice(7, 99)
            assertEquals(99, listener.voiceFrames.single().packetId)
        }
    }

    @Test fun aRejectedDropDiagnosticCannotTerminateTheReceiveLoop() {
        val socket = FakeSocket()
        val recording = RecordingListener()
        val listener =
            object : Ts3SessionListener by recording {
                override fun onVoicePacketReadFailure(
                    reason: VoicePacketReadFailureReason,
                    reportDiagnostic: Boolean,
                ) = error("diagnostic unavailable")
            }
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }).use { client ->
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)
            socket.emitException(Exception("Problem reading VOICE", java.nio.BufferUnderflowException()))
            socket.fireVoice(7, 100)
            assertEquals(ConnectionPhase.CONNECTED, recording.statuses.last().phase)
            assertEquals(100, recording.voiceFrames.single().packetId)
        }
    }

    @Test fun commandPacketReadFailureStillEmitsFatalConnectionError() {
        val socket = FakeSocket()
        val listener = RecordingListener()
        Ts3jSessionClient(Ts3jClientSocketFactory { socket }).use { client ->
            client.connect(testConfig(), Ts3IdentityCodec.generate(), listener)

            socket.emitException(Exception("Problem reading COMMAND", java.io.IOException("failed to decrypt COMMAND")))

            assertEquals(ConnectionPhase.ERROR, listener.statuses.last().phase)
            assertTrue(listener.statuses.last().retryable)
            assertTrue(listener.voiceReadFailures.isEmpty())
        }
    }

    private fun ts3jHandshakeWidthError(): ArrayIndexOutOfBoundsException =
        ArrayIndexOutOfBoundsException("Index 128 out of bounds for length 128").apply {
            stackTrace =
                arrayOf(
                    StackTraceElement(
                        "com.github.manevolent.ts3j.protocol.packet.handler.client.LocalClientHandlerConnecting",
                        "handlePacket",
                        "LocalClientHandlerConnecting.java",
                        184,
                    ),
                )
        }

    private class RecordingListener(
        private val onStatus: ((ConnectionStatus) -> Unit)? = null,
    ) : Ts3SessionListener {
        val statuses = mutableListOf<ConnectionStatus>()
        val snapshots = mutableListOf<SessionSnapshot>()
        val texts = mutableListOf<Ts3TextEvent>()
        val pokes = mutableListOf<Ts3PokeEvent>()
        val voiceFrames = mutableListOf<VoiceFrame>()
        val voiceReadFailures = mutableListOf<VoicePacketReadFailureReason>()
        var droppedVoicePackets = 0

        override fun onPoke(event: Ts3PokeEvent) {
            pokes += event
        }

        override fun onTextMessage(event: Ts3TextEvent) {
            texts += event
        }

        override fun onStatusChanged(status: ConnectionStatus) {
            statuses += status
            onStatus?.invoke(status)
        }

        override fun onSnapshotChanged(snapshot: SessionSnapshot) {
            snapshots += snapshot
        }

        override fun onVoiceFrame(frame: VoiceFrame) {
            voiceFrames += frame
        }

        override fun onVoicePacketReadFailure(
            reason: VoicePacketReadFailureReason,
            reportDiagnostic: Boolean,
        ) {
            droppedVoicePackets++
            if (reportDiagnostic) voiceReadFailures += reason
        }
    }

    private class MinimalSessionClient : Ts3SessionClient {
        override fun connect(
            config: ServerConfig,
            identityMaterial: String,
            listener: Ts3SessionListener,
        ) = Unit

        override fun setVoiceSource(source: EncodedVoiceSource?) = Unit

        override fun joinChannel(
            channelId: Int,
            password: String,
        ) = Unit

        override fun disconnect(reason: String) = Unit

        override fun close() = Unit
    }

    private class FakeSocket(
        private val joinEntered: CountDownLatch? = null,
        private val releaseJoin: CountDownLatch? = null,
        private val failureOnConnect: Throwable? = null,
        private val boundedDisconnectSupported: Boolean = true,
        private val boundedDisconnectFailure: Throwable? = null,
        private val onBoundedDisconnect: (() -> Unit)? = null,
    ) : Ts3jClientSocket {
        private var exceptionHandler: ((Throwable) -> Unit)? = null
        private var voiceHandler: ((PacketBody0Voice) -> Unit)? = null
        private var whisperHandler: ((PacketBody1VoiceWhisper) -> Unit)? = null
        private var connected = false
        private var eventListener: TS3Listener? = null
        var textCalls = 0
        var pokeCalls = 0
        var beforeTextSubmit: () -> Unit = {}
        var beforeMicrophoneUpdate: () -> Unit = {}
        var beforeSubscription: () -> Unit = {}
        var beforeGroupLists: (() -> Boolean) -> Unit = {}
        override var serverGroups: Map<Int, Ts3GroupInfo> = emptyMap()
        override var channelGroups: Map<Int, Ts3GroupInfo> = emptyMap()

        override fun requestGroupLists(canSubmit: () -> Boolean) = beforeGroupLists(canSubmit)

        override fun pokeClient(
            target: TextTarget.Private,
            reason: String,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): TextSendOutcome {
            beforeTextSubmit()
            if (!canSubmit()) return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            pokeCalls++
            return TextSendOutcome.Accepted
        }

        override fun sendTextMessage(
            target: TextTarget,
            body: String,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): TextSendOutcome {
            beforeTextSubmit()
            if (!canSubmit()) return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            textCalls++
            return TextSendOutcome.Accepted
        }

        override val clientId: Int = 7
        var joinedChannel: Int? = null
            private set
        var closeCalls = 0
            private set
        var boundedDisconnectCalls = 0
            private set
        var boundedDisconnectBudget = 0L
            private set
        var boundedDisconnectReason: String? = null
            private set
        var boundedDisconnectOutcome: DisconnectOutcome = DisconnectOutcome.SERVER_CONFIRMED
        var lastMicrophone: Microphone? = null
            private set

        override fun setIdentity(identity: LocalIdentity) = Unit

        override fun setNickname(nickname: String) = Unit

        override fun setHWID(hwid: String) = Unit

        override fun setMicrophone(microphone: Microphone?) {
            beforeMicrophoneUpdate()
            lastMicrophone = microphone
        }

        override fun setExceptionHandler(handler: (Throwable) -> Unit) {
            exceptionHandler = handler
        }

        override fun setVoiceHandler(handler: (PacketBody0Voice) -> Unit) {
            voiceHandler = handler
        }

        override fun setWhisperHandler(handler: (PacketBody1VoiceWhisper) -> Unit) {
            whisperHandler = handler
        }

        override fun addListener(listener: TS3Listener) {
            eventListener = listener
        }

        override fun connect(
            address: InetSocketAddress,
            password: String?,
            timeout: Long,
        ) {
            connected = true
            failureOnConnect?.let { exceptionHandler?.invoke(it) }
        }

        override fun subscribeAll(canSubmit: () -> Boolean) = beforeSubscription()

        override val isConnected: Boolean
            get() = connected

        override fun joinChannel(
            channelId: Int,
            password: String,
            canSubmit: () -> Boolean,
        ) {
            if (!canSubmit()) throw ChannelMoveNotSubmittedException()
            joinEntered?.countDown()
            releaseJoin?.await(2, SECONDS)
            joinedChannel = channelId
        }

        override fun disconnect(reason: String) {
            connected = false
        }

        override fun disconnectBounded(
            timeoutMs: Long,
            reason: String,
            onRequestSent: () -> Unit,
        ): DisconnectOutcome {
            if (!boundedDisconnectSupported) return super.disconnectBounded(timeoutMs, reason, onRequestSent)
            boundedDisconnectCalls++
            boundedDisconnectBudget = timeoutMs
            boundedDisconnectReason = reason
            onBoundedDisconnect?.invoke()
            boundedDisconnectFailure?.let { throw it }
            return boundedDisconnectOutcome
        }

        override fun close() {
            closeCalls++
            connected = false
        }

        var livenessResult = true
        var livenessProbes = 0
        var beforeLiveness: () -> Unit = {}

        override fun probeLiveness(timeoutMs: Long): Boolean {
            livenessProbes++
            beforeLiveness()
            return livenessResult
        }

        override fun getStatistics(packetKind: PacketKind): PacketStatistics = PacketStatistics()

        var pendingDisconnectNotification = false

        override val disconnectNotificationPending: Boolean
            get() = pendingDisconnectNotification

        fun markTransportDown() {
            connected = false
        }

        fun emitException(error: Throwable) {
            exceptionHandler?.invoke(error)
        }

        fun fireCommand(text: String) {
            val command = SingleCommand.parse(ProtocolRole.SERVER, text)
            TS3Event.createEvent(command).fire(checkNotNull(eventListener))
        }

        fun fireChannelList(channelId: Int) {
            eventListener?.onChannelList(ChannelListEvent(mapOf("cid" to channelId.toString(), "channel_name" to "Room $channelId")))
        }

        fun fireClientJoin(
            clientId: Int,
            channelId: Int,
            nickname: String,
            uid: String = "test-user",
        ) {
            eventListener?.onClientJoin(
                ClientJoinEvent(
                    mapOf(
                        "clid" to clientId.toString(),
                        "ctid" to channelId.toString(),
                        "client_type" to "0",
                        "client_nickname" to nickname,
                        "client_unique_identifier" to uid,
                        "client_input_muted" to "0",
                        "client_output_muted" to "0",
                        "client_flag_talking" to "0",
                    ),
                ),
            )
        }

        fun fireText(body: String) {
            eventListener?.onTextMessage(
                com.github.manevolent.ts3j.event.TextMessageEvent(
                    mapOf("targetmode" to "2", "msg" to body, "invokerid" to "8"),
                ),
            )
        }

        fun firePoke(body: String) {
            eventListener?.onClientPoke(
                com.github.manevolent.ts3j.event.ClientPokeEvent(
                    mapOf("msg" to body, "invokerid" to "8", "invokeruid" to "fixture-uid", "invokername" to "Fixture"),
                ),
            )
        }

        fun fireDisconnected(reasonId: Int) {
            eventListener?.onDisconnected(
                DisconnectedEvent(mapOf("reasonid" to reasonId.toString())),
            )
        }

        fun fireVoice(
            clientId: Int,
            packetId: Int,
        ) {
            voiceHandler?.invoke(
                PacketBody0Voice(com.github.manevolent.ts3j.protocol.ProtocolRole.SERVER).apply {
                    this.clientId = clientId
                    this.packetId = packetId
                    codecType = com.github.manevolent.ts3j.enums.CodecType.OPUS_VOICE
                    codecData = byteArrayOf(1, 2, 3)
                },
            )
        }

        fun fireWhisper(
            clientId: Int,
            packetId: Int,
        ) {
            whisperHandler?.invoke(
                PacketBody1VoiceWhisper(com.github.manevolent.ts3j.protocol.ProtocolRole.SERVER).apply {
                    this.clientId = clientId
                    this.packetId = packetId
                    codecType = com.github.manevolent.ts3j.enums.CodecType.OPUS_VOICE
                    codecData = byteArrayOf(4, 5, 6)
                },
            )
        }
    }

    private companion object {
        const val BUDGET_MS = 1_000L
        const val REASON = "task-removed"
    }
}
