package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.identity.LocalIdentity
import com.github.manevolent.ts3j.protocol.NetworkPacket
import com.github.manevolent.ts3j.protocol.Packet
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState
import com.github.manevolent.ts3j.protocol.header.HeaderFlag
import com.github.manevolent.ts3j.protocol.header.PacketHeader
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.HexFormat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS

/** Opt in with ts3LocalFileProbePort on a private, empty Opus Voice fixture. Observe TS3j before app normalization. */
class LocalVoiceRelayProbeTest {
    // Distinct, consecutive 20 ms mono synthetic tones, libopus 1.6.1 at 12 kbps CBR.
    private val first = HexFormat.of().parseHex("4b0182e25d6b8eade5c006e9e07442e7c395874878d44152320363a8f380")
    private val second = HexFormat.of().parseHex("48a99d55fc0d6d7634e43b0665ad69c8a1b69bd06778bff34bc56301f140")
    private val third = HexFormat.of().parseHex("48a353f7abb4a554eece308fdc8e5bd0d42d71b2760f1b54dd2cf436c740")

    @Test(timeout = 40_000)
    fun checksSequenceGapsAndCountedPayloadsOnLocalRelay() {
        val configured = System.getProperty("ts3.fileProbePort")
        assumeTrue("An isolated server on IPv4 loopback is required", configured != null)
        val port = checkNotNull(configured).toInt().also { require(it in 1024..65_535) }
        val destination = InetSocketAddress(fixtureIpv4Loopback, port)
        Peer().use { receiver ->
            Peer().use { sender ->
                receiver.join(destination, "Relay listener")
                sender.join(destination, "Relay speaker")
                val sent = cases()
                for (sample in sent) {
                    sender.sendVoice(sample)
                    Thread.sleep(sample.intervalMs)
                }
                val expected = sent.filter { it.forwarded }
                expected.forEach { sample -> receiver.checkNext(sample) }
                assertNull("Unexpected additional voice packet", receiver.received.poll(300, MILLISECONDS))
                checkContinuous(sender.outgoing, sent.size)
                assertEquals(sent.map { it.count != null }, sender.countedFlags.toList())
                checkContinuous(receiver.incoming, expected.size)
                assertEquals(emptyList<String>(), sender.failures + receiver.failures)
            }
        }
    }

    private fun cases(): List<Sample> =
        buildList {
            // Only the inner ID skips 1, 2 and 3 positions. Repeat with time gaps.
            var id = 65_525
            add(Sample(id, first))
            for (wait in listOf(false, true)) {
                for (skip in 1..3) {
                    add(Sample(++id, first, intervalMs = if (wait) 20L * (skip + 1) else 20L))
                    id += skip + 1
                    add(Sample(id, second))
                }
            }
            // Changing the anchor from the first to the last frame changes the step on each side of a bundle.
            for (last in listOf(false, true)) {
                for (count in listOf(1, 2, 3, 4, 1)) {
                    val payload = (first + second + third + first).copyOf(count * first.size)
                    val anchor = if (last) id + count else id + 1
                    add(Sample(anchor, payload, count, trailer = 5, intervalMs = 20L * count))
                    id += count
                }
            }
            // A single valid Opus packet is not evidence of a bundle. Check both sides of the length rule.
            val eight = HexFormat.of().parseHex("480be4c136ecc580")
            val nine = HexFormat.of().parseHex("4807c97227e144ea50")
            for (spacing in listOf(20L, 60L)) {
                add(Sample(++id, eight, 2, intervalMs = spacing))
                add(Sample(++id, nine, 2, forwarded = false, intervalMs = spacing))
                add(Sample(++id, eight, 3, forwarded = false, intervalMs = spacing))
                add(Sample(++id, nine, 3, intervalMs = spacing))
                add(Sample(++id, first, 4, forwarded = false, intervalMs = spacing))
                add(Sample(++id, first))
            }
        }

    private fun checkContinuous(
        ids: Collection<Int>,
        expected: Int,
    ) {
        assertEquals(expected, ids.size)
        ids.zipWithNext { a, b -> assertEquals(1, (b - a) and 0xffff) }
    }

    private class Sample(
        id: Int,
        val audio: ByteArray,
        val count: Int? = null,
        val trailer: Byte? = null,
        val forwarded: Boolean = true,
        val intervalMs: Long = 20,
    ) {
        val sequence = id and 0xffff
        val payload = if (count == null) audio else byteArrayOf(count.toByte()) + audio
    }

    private class Peer : LocalTeamspeakClientSocket() {
        val outgoing = ConcurrentLinkedQueue<Int>()
        val countedFlags = ConcurrentLinkedQueue<Boolean>()
        val incoming = ConcurrentLinkedQueue<Int>()
        val received = LinkedBlockingQueue<Packet>()
        val failures = ConcurrentLinkedQueue<String>()

        fun join(
            destination: InetSocketAddress,
            name: String,
        ) {
            setExceptionHandler { failures.add(it.javaClass.simpleName) }
            setIdentity(LocalIdentity.generateNew(8))
            setNickname(name)
            setVoiceHandler {}
            connect(destination, null, 10_000)
            waitForState(ClientConnectionState.CONNECTED, 10_000)
        }

        fun sendVoice(sample: Sample) {
            val body =
                object : PacketBody0Voice(ProtocolRole.CLIENT) {
                    // TS3j normally copies the outer ID into this separate field.
                    override fun setPacketId(assigned: Int) = super.setPacketId(sample.sequence)

                    override fun setHeaderValues(header: PacketHeader) {
                        super.setHeaderValues(header)
                        header.setPacketFlag(HeaderFlag.FRAGMENTED, sample.count != null)
                    }
                }
            body.codecType = CodecType.OPUS_VOICE
            body.codecData = sample.payload
            body.serverFlag0 = sample.trailer
            writePacket(body)
            assertEquals(sample.sequence, body.packetId)
        }

        override fun writeNetworkPacket(packet: NetworkPacket) {
            if (packet.header.type == PacketBodyType.VOICE) {
                outgoing.add(packet.header.packetId)
                countedFlags.add(packet.header.getPacketFlag(HeaderFlag.FRAGMENTED))
            }
            super.writeNetworkPacket(packet)
        }

        override fun readNetworkPacket(timeout: Int): NetworkPacket? =
            super.readNetworkPacket(timeout).also {
                if (it?.header?.type == PacketBodyType.VOICE) incoming.add(it.header.packetId)
            }

        override fun readPacket(): Packet =
            super.readPacket().also {
                if (it.body is PacketBody0Voice) received.add(it)
            }

        fun checkNext(sample: Sample) {
            val packet = checkNotNull(received.poll(2_000, MILLISECONDS)) { "Missing relayed voice" }
            val body = packet.body as PacketBody0Voice
            val counted = (sample.count ?: 1) > 1
            assertEquals(sample.sequence, body.packetId)
            assertEquals(CodecType.OPUS_VOICE, body.codecType)
            assertEquals(counted, packet.header.getPacketFlag(HeaderFlag.FRAGMENTED))
            assertEquals(sample.trailer, body.serverFlag0)
            assertTrue(body.codecData.contentEquals(if (counted) sample.payload else sample.audio))
        }
    }
}
