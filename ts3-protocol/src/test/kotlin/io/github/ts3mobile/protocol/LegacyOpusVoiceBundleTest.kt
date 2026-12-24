package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.NetworkPacket
import com.github.manevolent.ts3j.protocol.Packet
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.header.HeaderFlag
import com.github.manevolent.ts3j.protocol.header.ServerPacketHeader
import com.github.manevolent.ts3j.protocol.packet.PacketBody
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType
import com.github.manevolent.ts3j.protocol.packet.handler.client.LocalClientHandlerConnected
import com.github.manevolent.ts3j.protocol.packet.transformation.PacketTransformation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.HexFormat

class LegacyOpusVoiceBundleTest {
    private val marker = ByteArray(8) { (it + 1).toByte() }
    private val sender = PacketTransformation(ByteArray(64), marker)

    @Test fun unpacksFixtureSequence9ThenBundled10And12ToExactReferenceFrames() {
        val wire = loadWire("sdk3044-f2-q4-m0")
        val reference = loadReference("sdk3044-f2-q4-m0")
        for (plain in listOf(false, true)) {
            val adjusted = wire.map { it.copy(flags = (it.flags and 0x7f) or if (plain) 0x80 else 0) }
            val delivered = dispatchThroughRealTs3j(adjusted)
            assertEquals(listOf(9, 10, 11, 12), delivered.map { it.packetId })
            assertEquals(reference.size, delivered.size)
            for ((expected, actual) in reference.zip(delivered)) {
                assertEquals(expected.sequence, actual.packetId)
                assertArrayEquals(expected.frame, actual.codecData)
            }
        }
    }

    @Test fun unpacksThreeAndFourSegmentFixturesIncludingCountFourBeforeLowBitCheck() {
        for (caseName in listOf("sdk3044-f3-q0-m0", "sdk3044-f4-q4-m8")) {
            val wire = loadWire(caseName)
            val reference = loadReference(caseName)
            for (plain in listOf(false, true)) {
                val adjusted = wire.map { it.copy(flags = (it.flags and 0x7f) or if (plain) 0x80 else 0) }
                val delivered = dispatchThroughRealTs3j(adjusted)
                assertEquals(reference.map { it.sequence }, delivered.map { it.packetId })
                for ((expected, actual) in reference.zip(delivered)) {
                    assertArrayEquals(expected.frame, actual.codecData)
                }
            }
        }
    }

    @Test fun handlesMixedWidthsWrapTrailersEndMarkerReadAheadAndTwoInterleavedTalkers() {
        val a0 = byteArrayOf(0x48, 1, 2, 3, 4)
        val a1 = byteArrayOf(0x48, 5, 6, 7, 8)
        val a2 = byteArrayOf(0x48, 9, 10, 11, 12)
        val b0 = byteArrayOf(0x78, 21, 22, 23)
        val b1 = byteArrayOf(0x78, 24, 25, 26)
        val b2 = byteArrayOf(0x78, 27, 28, 29)
        val b3 = byteArrayOf(0x78, 30, 31, 32)
        val a3 = byteArrayOf(0x98.toByte(), 41, 42, 43, 44, 45)
        val a4 = byteArrayOf(0x98.toByte(), 46, 47, 48, 49, 50)

        val rows =
            listOf(
                // Talker 42 wraps 65535 -> 0 -> 1 with 0x40 trailer, encrypted.
                WireRow(65535, 0x50, byteArrayOf(3) + a0 + a1 + a2 + byteArrayOf(9), clientId = 42),
                // Talker 99 interleaved with N = 4 across wrap 65534 -> 65535 -> 0 -> 1, plaintext without trailer.
                WireRow(65534, 0x90, byteArrayOf(4) + b0 + b1 + b2 + b3, clientId = 99),
                // Talker 42 switches segment width (6 bytes) and finishes with an empty end marker.
                WireRow(2, 0x10, byteArrayOf(2) + a3 + a4, clientId = 42),
                WireRow(4, 0x00, byteArrayOf(), clientId = 42),
            )
        // Read all packets before dispatching any to exercise TS3j read-ahead queueing.
        val delivered = dispatchThroughRealTs3j(rows, readAhead = true)

        assertEquals(
            listOf(
                42 to 65535,
                42 to 0,
                42 to 1,
                99 to 65534,
                99 to 65535,
                99 to 0,
                99 to 1,
                42 to 2,
                42 to 3,
                42 to 4,
            ),
            delivered.map { it.clientId to it.packetId },
        )
        val expectedPayloads = listOf(a0, a1, a2, b0, b1, b2, b3, a3, a4, byteArrayOf())
        for ((expected, actual) in expectedPayloads.zip(delivered)) {
            assertArrayEquals(expected, actual.codecData)
        }
        // Each segment owns an independent byte array; mutating one cannot corrupt another.
        assertNotSame(delivered[0].codecData, delivered[1].codecData)
        delivered[0].codecData[1] = 0x7f
        assertEquals(5.toByte(), delivered[1].codecData[1])
    }

    @Test fun recordsNetworkReceiveTimingOncePerBundledDatagramAndPreservesMusicAndWhisper() {
        val collector = VoiceTimingCollector()
        val seg0 = byteArrayOf(0x48, 1, 2, 3)
        val seg1 = byteArrayOf(0x48, 4, 5, 6)
        val seg2 = byteArrayOf(0x48, 7, 8, 9)
        val music = byteArrayOf(2) + seg0 + seg1
        val whisperAudio = byteArrayOf(2) + seg0 + seg1

        val harness = TestHarness(voiceTiming = collector)
        harness.incoming += harness.encodeVoice(1, 10, 0x10, byteArrayOf(3) + seg0 + seg1 + seg2)
        harness.incoming += harness.encodeVoice(2, 13, 0x10, music, codec = CodecType.OPUS_MUSIC.index)
        harness.incoming += harness.encodeVoice(3, 14, 0x10, whisperAudio, whisper = true)

        val voiceOut = mutableListOf<PacketBody0Voice>()
        val whisperOut = mutableListOf<PacketBody1VoiceWhisper>()
        harness.adapter.setVoiceHandler { voiceOut += it }
        harness.adapter.setWhisperHandler { whisperOut += it }

        val handler = LocalClientHandlerConnected(harness.socket)
        val packets = List(3) { harness.socket.readPacket() }
        val stampSetter =
            runCatching {
                PacketBody::class.java.getMethod("setUdpReceivedNanoTime", Long::class.javaObjectType)
            }.getOrNull()
        packets.forEach { packet ->
            stampSetter?.invoke(packet.body, System.nanoTime() - 1_000_000L)
            handler.handlePacket(packet)
        }

        // 3 unpacked voice segments + 1 untouched music packet, plus 1 untouched whisper packet.
        assertEquals(listOf(10, 11, 12, 13), voiceOut.map { it.packetId })
        assertArrayEquals(seg0, voiceOut[0].codecData)
        assertArrayEquals(seg1, voiceOut[1].codecData)
        assertArrayEquals(seg2, voiceOut[2].codecData)
        assertEquals(CodecType.OPUS_MUSIC, voiceOut[3].codecType)
        assertArrayEquals(music, voiceOut[3].codecData)
        assertEquals(1, whisperOut.size)
        assertArrayEquals(whisperAudio, whisperOut.single().codecData)

        val window = checkNotNull(collector.takeWindow())
        if (window.udpTimestampsAvailable) {
            // Exactly 3 raw datagrams (1 bundled voice + 1 music + 1 whisper), never 5.
            assertEquals(3L, window.udpReadToCallback.buckets.sum())
        }
    }

    @Test fun isolatesCallbackExceptionsHandlesListenerSwapCloseAndRejectsUnauthenticatedPackets() {
        val seg0 = byteArrayOf(0x78, 1, 2, 3, 4)
        val seg1 = byteArrayOf(0x78, 5, 6, 7, 8)
        val seg2 = byteArrayOf(0x78, 9, 10, 11, 12)
        val bundlePayload = byteArrayOf(3) + seg0 + seg1 + seg2

        val harness = TestHarness()
        var connected = true
        val sessionSocket =
            object : Ts3jClientSocket by harness.adapter {
                override val isConnected: Boolean get() = connected
                override val clientId = 1

                override fun connect(
                    address: InetSocketAddress,
                    password: String?,
                    timeoutMs: Long,
                ) = Unit

                override fun subscribeAll(canSubmit: () -> Boolean) = Unit

                override fun requestGroupLists(canSubmit: () -> Boolean) = Unit
            }

        val delivered = mutableListOf<VoiceFrame>()
        val drops = mutableListOf<VoicePacketReadFailureReason>()
        val listener =
            object : Ts3SessionListener {
                override fun onStatusChanged(status: ConnectionStatus) = Unit

                override fun onSnapshotChanged(snapshot: SessionSnapshot) = Unit

                override fun onVoicePacketReadFailure(
                    reason: VoicePacketReadFailureReason,
                    reportDiagnostic: Boolean,
                ) {
                    drops += reason
                }

                override fun onVoiceFrame(frame: VoiceFrame) {
                    delivered += frame
                    if (frame.packetId == 50) throw IllegalStateException("listener boom on first segment")
                }
            }

        Ts3jSessionClient(Ts3jClientSocketFactory { sessionSocket }, clockNanos = { 1L }).use { session ->
            session.connect(ServerConfig("localhost", nickname = "BundleTest"), Ts3IdentityCodec.generate(), listener)

            // Unauthenticated bad-MAC bundle and mismatched plaintext marker must be rejected before bundle handling.
            harness.incoming += harness.encodeVoice(1, 48, 0x10, bundlePayload).apply { this[0] = (this[0].toInt() xor 1).toByte() }
            harness.incoming += harness.encodeVoice(2, 49, 0x90, bundlePayload).apply { this[0] = 0 }
            // Valid encrypted bundle: listener throws on segment 50, yet segments 51 and 52 must still arrive.
            harness.incoming += harness.encodeVoice(3, 50, 0x10, bundlePayload)
            // Another bundle read before close, then session closes before dispatch.
            harness.incoming += harness.encodeVoice(4, 60, 0x10, bundlePayload)

            val handler = LocalClientHandlerConnected(harness.socket)
            val validPacket = harness.socket.readPacket()
            val queuedBeforeClose = harness.socket.readPacket()
            handler.handlePacket(validPacket)

            assertEquals(
                listOf(VoicePacketReadFailureReason.DECRYPT_FAILED, VoicePacketReadFailureReason.SESSION_MARKER_MISMATCH),
                drops,
            )
            assertEquals(listOf(50, 51, 52), delivered.map { it.packetId })
            assertArrayEquals(seg0, delivered[0].encodedData)
            assertArrayEquals(seg1, delivered[1].encodedData)
            assertArrayEquals(seg2, delivered[2].encodedData)

            // A queued datagram must not reach a disconnected session.
            connected = false
            runCatching { harness.socket.close() }
            handler.handlePacket(queuedBeforeClose)
            assertEquals(3, delivered.size)
        }
    }

    @Test fun replacingVoiceHandlerDispatchesPendingBundlesToNewHandlerOnly() {
        val seg0 = byteArrayOf(0x48, 10, 11, 12)
        val seg1 = byteArrayOf(0x48, 13, 14, 15)
        val harness = TestHarness()
        harness.incoming += harness.encodeVoice(1, 20, 0x10, byteArrayOf(2) + seg0 + seg1)

        val firstHandlerPackets = mutableListOf<Int>()
        val secondHandlerPackets = mutableListOf<Int>()
        harness.adapter.setVoiceHandler { firstHandlerPackets += it.packetId }
        val read = harness.socket.readPacket()
        harness.adapter.setVoiceHandler { secondHandlerPackets += it.packetId }

        LocalClientHandlerConnected(harness.socket).handlePacket(read)
        assertTrue(firstHandlerPackets.isEmpty())
        assertEquals(listOf(20, 21), secondHandlerPackets)

        // Explicit replay is deterministic. Dispatch leaves the original datagram intact.
        assertArrayEquals(byteArrayOf(2) + seg0 + seg1, (read.body as PacketBody0Voice).codecData)
        val repeated = mutableListOf<Int>()
        harness.adapter.setVoiceHandler { repeated += it.packetId }
        LocalClientHandlerConnected(harness.socket).handlePacket(read)
        assertEquals(listOf(20, 21), repeated)
    }

    private fun dispatchThroughRealTs3j(
        wirePackets: List<WireRow>,
        readAhead: Boolean = false,
    ): List<PacketBody0Voice> {
        val harness = TestHarness()
        var outerSequence = 1
        for (row in wirePackets) {
            harness.incoming += harness.encodeVoice(outerSequence++, row.sequence, row.flags, row.payload, clientId = row.clientId)
        }
        val delivered = mutableListOf<PacketBody0Voice>()
        harness.adapter.setVoiceHandler { delivered += it }
        val handler = LocalClientHandlerConnected(harness.socket)
        if (readAhead) {
            val buffered = List(wirePackets.size) { harness.socket.readPacket() }
            buffered.forEach(handler::handlePacket)
        } else {
            repeat(wirePackets.size) {
                handler.handlePacket(harness.socket.readPacket())
            }
        }
        return delivered
    }

    private inner class TestHarness(voiceTiming: VoiceTimingCollector? = null) {
        val incoming = ArrayDeque<ByteArray>()
        val socket =
            object : StateAwareTeamspeakClientSocket() {
                override fun isReading() = true

                override fun readDatagram(timeout: Int): NetworkPacket {
                    val wire = incoming.removeFirst()
                    val buffer = ByteBuffer.wrap(wire)
                    val header = ServerPacketHeader().apply { read(buffer) }
                    return NetworkPacket(DatagramPacket(wire, wire.size), header, buffer)
                }
            }.apply {
                transformation = PacketTransformation(ByteArray(64), marker)
            }
        val adapter = LocalTeamspeakClientSocketAdapter(socket, voiceTiming = voiceTiming)

        fun encodeVoice(
            outerId: Int,
            voiceId: Int,
            flags: Int,
            audio: ByteArray,
            clientId: Int = 42,
            codec: Int = 4,
            whisper: Boolean = false,
        ): ByteArray {
            val plain = (flags and 0x80) != 0
            val header =
                ServerPacketHeader().apply {
                    type = if (whisper) PacketBodyType.VOICE_WHISPER else PacketBodyType.VOICE
                    packetId = outerId
                    if (plain) mac = marker.copyOf()
                    setPacketFlag(HeaderFlag.FRAGMENTED, (flags and 0x10) != 0)
                    setPacketFlag(HeaderFlag.NEW_PROTOCOL, (flags and 0x20) != 0)
                    setPacketFlag(HeaderFlag.COMPRESSED, (flags and 0x40) != 0)
                    setPacketFlag(HeaderFlag.UNENCRYPTED, plain)
                }
            val packet = Packet(ProtocolRole.SERVER, header)
            packet.body =
                object : PacketBody(header.type, ProtocolRole.SERVER) {
                    override fun getSize() = 5 + audio.size

                    override fun write(buffer: ByteBuffer) {
                        buffer.putShort(voiceId.toShort()).putShort(clientId.toShort()).put(codec.toByte()).put(audio)
                    }

                    override fun read(buffer: ByteBuffer) = error("send only")
                }
            return if (plain) packet.toByteArray() else sender.encrypt(packet).array()
        }
    }

    private data class WireRow(val sequence: Int, val flags: Int, val payload: ByteArray, val clientId: Int = 42)

    private data class RefRow(val sequence: Int, val frame: ByteArray)

    private fun loadWire(caseName: String): List<WireRow> =
        readTsv("/fixtures/legacy-opus-bundles-wire.tsv")
            .filter { it[0] == caseName }
            .map { WireRow(it[1].toInt(), it[2].toInt(16), HexFormat.of().parseHex(it[3])) }

    private fun loadReference(caseName: String): List<RefRow> =
        readTsv("/fixtures/legacy-opus-bundles-reference.tsv")
            .filter { it[0] == caseName }
            .map { RefRow(it[1].toInt(), HexFormat.of().parseHex(it[2])) }

    private fun readTsv(path: String): List<List<String>> =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing fixture $path" }
            .bufferedReader()
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }
}
