package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class LocalOnDemandVoiceProbeTest {
    @Test(timeout = 40_000)
    fun capturedFrameWakesIdleSenderAndReachesARealLocalPeer() {
        val port = System.getProperty("ts3.fileProbePort")?.toIntOrNull()
        assumeTrue("An isolated server on IPv4 loopback is required", port != null)
        assumeTrue(
            "An explicit on-demand TS3j candidate is required",
            LocalTeamspeakClientSocket::class.java.methods.any { it.name == "signalMicrophone" },
        )
        val source = FixtureVoice()
        val receiver = Receiver()
        val sender = Receiver()
        Ts3jSessionClient().use { peer ->
            Ts3jSessionClient().use { client ->
                connect(peer, checkNotNull(port), "Voice Fixture Receiver", receiver)
                client.setVoiceSource(source)
                connect(client, port, "Voice Fixture Sender", sender)
                assertTrue(source.idleChecked.await(1, SECONDS))

                val encoded = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())
                assertTrue(receiver.voice.poll(120, MILLISECONDS) == null)
                source.speak(encoded)
                val heard = checkNotNull(receiver.voice.poll(2, SECONDS))
                assertArrayEquals(encoded, heard.encodedData)
                assertTrue(receiver.voice.poll(100, MILLISECONDS) == null)

                source.stop()
                // The server may relay a single end marker. Positive payloads must stop.
                val ending = receiver.voice.poll(150, MILLISECONDS)
                if (ending != null) assertTrue(ending.encodedData.isEmpty())
                assertTrue(receiver.voice.poll(100, MILLISECONDS) == null)
            }
        }
    }

    private fun connect(
        client: Ts3SessionClient,
        port: Int,
        nickname: String,
        listener: Receiver,
    ) {
        client.connect(ServerConfig(fixtureIpv4Loopback.hostAddress, port, nickname), Ts3IdentityCodec.generate(), listener)
        assertTrue(listener.ready.await(3, SECONDS))
    }

    private class Receiver : Ts3SessionListener {
        val ready = CountDownLatch(1)
        val voice = LinkedBlockingQueue<VoiceFrame>()

        override fun onStatusChanged(status: ConnectionStatus) {
            if (status.phase == ConnectionPhase.CONNECTED) ready.countDown()
        }

        override fun onSnapshotChanged(snapshot: SessionSnapshot) = Unit

        override fun onVoiceFrame(frame: VoiceFrame) {
            voice.add(frame)
        }
    }

    private class FixtureVoice : SignaledEncodedVoiceSource {
        private val available = VoiceAvailabilitySignal()
        private val transmitting = AtomicBoolean(false)
        private val queued = AtomicReference<ByteArray?>()
        val idleChecked = CountDownLatch(1)

        override fun isReady(): Boolean {
            val active = transmitting.get()
            if (!active) idleChecked.countDown()
            return active
        }

        override fun pollEncodedFrame(): ByteArray? = queued.getAndSet(null)

        override fun observeVoiceAvailability(onChange: () -> Unit): AutoCloseable = available.observe(onChange)

        fun speak(encoded: ByteArray) {
            queued.set(encoded)
            transmitting.set(true)
            available.signal()
        }

        fun stop() {
            transmitting.set(false)
            available.signal()
        }
    }
}
