package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.protocol.NetworkPacket
import com.github.manevolent.ts3j.protocol.Packet
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.header.HeaderFlag
import com.github.manevolent.ts3j.protocol.header.PacketHeader
import com.github.manevolent.ts3j.protocol.header.ServerPacketHeader
import com.github.manevolent.ts3j.protocol.packet.PacketBody
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType
import com.github.manevolent.ts3j.protocol.packet.handler.client.LocalClientHandlerConnected
import com.github.manevolent.ts3j.protocol.packet.transformation.PacketTransformation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/** Exercise the resolved ts3j artifact. Only UDP I/O and server login are substituted. */
class VoiceDatagramTest {
    private val marker = ByteArray(8) { (it + 1).toByte() }
    private val sender = PacketTransformation(ByteArray(64), marker)
    private val attempts = mutableListOf<Int>()
    private val failures = mutableListOf<Throwable>()
    private val incoming = ArrayDeque<ByteArray>()
    private val payload = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())

    private val socket =
        object : StateAwareTeamspeakClientSocket() {
            override fun isReading() = true

            override fun readDatagram(timeout: Int): NetworkPacket {
                val wire = incoming.removeFirst()
                val buffer = ByteBuffer.wrap(wire)
                val header = ServerPacketHeader().apply { read(buffer) }
                return NetworkPacket(DatagramPacket(wire, wire.size), header, buffer)
            }
        }.apply {
            setExceptionHandler { failures += it }
            transformation =
                object : PacketTransformation(ByteArray(64), marker) {
                    override fun decrypt(
                        header: PacketHeader,
                        buffer: ByteBuffer,
                        dataLen: Int,
                    ): ByteArray {
                        attempts += header.generation
                        return super.decrypt(header, buffer, dataLen)
                    }
                }
        }

    @Test fun authenticatesOriginalFlagsAndSeparatesWhisperFromVoice() {
        for (whisper in listOf(false, true)) {
            val generation = if (whisper) 0 else 1
            for (plain in listOf(false, true)) {
                incoming += wire(3, generation, plain, whisper, flagged = true, audio = payload + 5.toByte())
                incoming += wire(4, generation, plain, whisper, flagged = true, audio = byteArrayOf())
                assertArrayEquals(payload, readPayload(whisper))
                assertArrayEquals(byteArrayOf(), readPayload(whisper))
            }
        }
        assertEquals(listOf(0, 1, 1, 0, 0), attempts)
        assertTrue(failures.isEmpty())
    }

    @Test fun authenticatedNextGenerationPersistsAcrossLatePacketsAndAnotherWrap() {
        incoming += wire(65534)
        incoming += wire(0, 1)
        incoming += wire(65535, 0)
        incoming += wire(1, 1)
        incoming += wire(2, 2)
        incoming += wire(3, 2)
        val generations = List(6) { socket.readPacket().header.generation }
        assertEquals(listOf(0, 1, 0, 1, 2, 2), generations)
        assertEquals(listOf(0, 0, 1, 1, 0, 1, 1, 2, 2), attempts)
        assertTrue(failures.isEmpty())
    }

    @Test fun reorderedPlaintextAndLateSameGenerationPacketsCannotPoisonEncryptedAudio() {
        incoming += wire(200, plain = true)
        incoming += wire(100, plain = true)
        incoming += wire(202)
        incoming += wire(99)
        repeat(18) { incoming += wire(203 + it) }
        repeat(22) { assertArrayEquals(payload, readPayload()) }
        assertEquals(List(20) { 0 }, attempts)
        assertTrue(failures.isEmpty())
    }

    @Test fun longPlaintextSessionSuppliesOnlyAnAuthenticatedRolloverHint() {
        val ids = listOf(65535, 0, 20000, 40000, 60000, 1)
        ids.forEach { incoming += wire(it, plain = true) }
        repeat(ids.size) { readPayload() }
        incoming += wire(2, 2).apply { this[0] = (this[0].toInt() xor 1).toByte() }
        incoming += wire(3, 2)
        incoming += wire(4, 2)
        assertEquals(3, socket.readPacket().header.packetId)
        assertEquals(4, socket.readPacket().header.packetId)
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 2), attempts)
        assertEquals(VoicePacketReadFailureReason.DECRYPT_FAILED, failures.single().classifyNonFatalVoiceReadFailure()?.reason)
    }

    @Test fun invalidMacAndAuthenticatedMalformedBodyDoNotAdvanceTheCounter() {
        incoming += wire(1, 1).apply { this[0] = (this[0].toInt() xor 1).toByte() }
        incoming += wire(2, 1, codec = 99)
        incoming += wire(3, 0)
        assertArrayEquals(payload, readPayload())
        assertEquals(listOf(0, 1, 2, 0, 1, 0), attempts)
        assertEquals(
            listOf(VoicePacketReadFailureReason.DECRYPT_FAILED, VoicePacketReadFailureReason.UNSUPPORTED_CODEC),
            failures.map { it.classifyNonFatalVoiceReadFailure()?.reason },
        )
    }

    @Test fun longPlaintextGapsRecoverEveryEncryptedFrameAroundTheHalfRangeBoundary() {
        for ((jump, wraps) in listOf(1 to 2, 32767 to 2, 32768 to 2, 40000 to 2, 32768 to 1)) {
            val stream = VoiceDatagramTest()
            stream.incoming += stream.wire(10)
            stream.readPayload()
            // Sample each stretch with forward steps below half the sequence space.
            var sequence = 10 + jump
            val last = wraps * 65536 + 10
            while (true) {
                stream.incoming += stream.wire(sequence and 65535, plain = true)
                stream.readPayload()
                if (sequence == last) break
                sequence = minOf(sequence + 16000, last)
            }
            repeat(20) { stream.incoming += stream.wire(11 + it, wraps) }
            repeat(20) { assertEquals(11 + it, stream.socket.readPacket().header.packetId) }
            assertTrue(stream.failures.isEmpty())
        }
    }

    @Test fun encryptedResyncIsBoundedAndReturnsToOneAttemptPerPacket() {
        incoming += wire(1, 2)
        assertEquals(2, socket.readPacket().header.generation)
        repeat(20) { incoming += wire(2 + it, 6) }
        assertEquals(6, socket.readPacket().header.generation)
        assertTrue(failures.size in 1..18)
        attempts.clear()
        assertArrayEquals(payload, readPayload())
        assertEquals(listOf(6), attempts)
    }

    @Test fun badMacBurstHasABoundedProbeBudgetAndCannotAdvanceState() {
        repeat(128) { incoming += wire(it, 2).apply { this[0] = (this[0].toInt() xor 1).toByte() } }
        incoming += wire(129)
        assertEquals(129, socket.readPacket().header.packetId)
        assertEquals(128, failures.size)
        assertTrue(attempts.size <= 128 * 2 + 28 + 1)
        assertTrue(attempts.all { it in 0..8 })
        assertEquals(0, attempts.last())
    }

    @Test fun bothNeighborsOfAPlaintextHintAuthenticateWithoutTrustingTheHint() {
        for (actual in listOf(4, 6)) {
            val stream = VoiceDatagramTest()
            stream.incoming += stream.wire(65535, plain = true)
            repeat(4) {
                for (id in listOf(0, 20000, 40000, 60000)) stream.incoming += stream.wire(id, plain = true)
            }
            stream.incoming += stream.wire(0, plain = true)
            repeat(18) { stream.readPayload() }
            stream.incoming += stream.wire(1, actual)
            stream.incoming += stream.wire(2, actual)
            assertEquals(actual, stream.socket.readPacket().header.generation)
            assertEquals(actual, stream.socket.readPacket().header.generation)
            assertTrue(stream.failures.isEmpty())
            assertTrue(stream.attempts.size <= 6)
        }
    }

    @Test fun mismatchedPlainSessionMarkerCannotReachAudioOrInfluenceTheCounter() {
        for (whisper in listOf(false, true)) {
            for (id in listOf(65535, 0, 20000, 40000, 60000, 0)) {
                incoming += wire(id, plain = true, whisper = whisper, flagged = true).apply { this[0] = 0 }
            }
            incoming += wire(1, whisper = whisper)
            assertEquals(1, socket.readPacket().header.packetId)
            incoming += wire(2, plain = true, whisper = whisper)
            assertArrayEquals(payload, readPayload(whisper))
        }
        assertEquals(12, failures.size)
        assertTrue(failures.all { it.classifyNonFatalVoiceReadFailure()?.reason == VoicePacketReadFailureReason.SESSION_MARKER_MISMATCH })
        assertEquals(listOf(0, 0), attempts)
    }

    @Test fun previousGenerationOutsideWrapWindowIsRejected() {
        incoming += wire(200, 1)
        incoming += wire(65535, 0)
        incoming += wire(201, 1)
        assertEquals(200, socket.readPacket().header.packetId)
        assertEquals(201, socket.readPacket().header.packetId)
        assertEquals(VoicePacketReadFailureReason.DECRYPT_FAILED, failures.single().classifyNonFatalVoiceReadFailure()?.reason)
    }

    @Test fun malformedBurstReachesSessionDiagnosticsWithoutInterruptingFollowingVoice() {
        val adapter =
            object : Ts3jClientSocket by LocalTeamspeakClientSocketAdapter(socket) {
                override val isConnected = true
                override val clientId = 1

                override fun connect(
                    address: InetSocketAddress,
                    password: String?,
                    timeoutMs: Long,
                ) = Unit

                override fun subscribeAll(canSubmit: () -> Boolean) = Unit

                override fun requestGroupLists(canSubmit: () -> Boolean) = Unit
            }
        val phases = mutableListOf<ConnectionPhase>()
        val drops = mutableListOf<VoicePacketReadFailureReason>()
        val received = mutableListOf<VoiceFrame>()
        var notices = 0
        val listener =
            object : Ts3SessionListener {
                override fun onStatusChanged(status: ConnectionStatus) {
                    phases += status.phase
                }

                override fun onSnapshotChanged(snapshot: SessionSnapshot) = Unit

                override fun onVoicePacketReadFailure(
                    reason: VoicePacketReadFailureReason,
                    reportDiagnostic: Boolean,
                ) {
                    drops += reason
                    if (reportDiagnostic) notices++
                }

                override fun onVoiceFrame(frame: VoiceFrame) {
                    received += frame
                }
            }
        Ts3jSessionClient(Ts3jClientSocketFactory { adapter }, clockNanos = { 1L }).use { session ->
            session.connect(ServerConfig("localhost", nickname = "Fixture"), Ts3IdentityCodec.generate(), listener)
            repeat(20) { index ->
                incoming += wire(index, plain = true, whisper = index % 2 == 0).copyOf(11 + index % 5)
            }
            incoming += wire(20, codec = 99)
            // The legacy prefix precedes the Opus payload, independently of the 0x40 trailer.
            incoming += wire(21, flagged = true, audio = byteArrayOf(2) + payload + 1.toByte())
            LocalClientHandlerConnected(socket).handlePacket(socket.readPacket())
            assertEquals(listOf(ConnectionPhase.CONNECTING, ConnectionPhase.CONNECTED), phases)
            assertEquals(20, drops.count { it == VoicePacketReadFailureReason.INVALID_LENGTH })
            assertEquals(VoicePacketReadFailureReason.UNSUPPORTED_CODEC, drops.last())
            assertEquals(4, notices)
            assertEquals(21, received.single().packetId)
            assertArrayEquals(payload, received.single().encodedData)
        }
    }

    private fun readPayload(whisper: Boolean = false): ByteArray {
        val body = socket.readPacket().body
        return if (whisper) (body as PacketBody1VoiceWhisper).codecData else (body as PacketBody0Voice).codecData
    }

    private fun wire(
        sequence: Int,
        generation: Int = 0,
        plain: Boolean = false,
        whisper: Boolean = false,
        flagged: Boolean = false,
        codec: Int = 4,
        audio: ByteArray = payload,
    ): ByteArray {
        val header =
            ServerPacketHeader().apply {
                type = if (whisper) PacketBodyType.VOICE_WHISPER else PacketBodyType.VOICE
                packetId = sequence
                this.generation = generation
                if (plain) mac = marker.copyOf()
                setPacketFlag(HeaderFlag.UNENCRYPTED, plain)
                setPacketFlag(HeaderFlag.FRAGMENTED, flagged)
                setPacketFlag(HeaderFlag.COMPRESSED, flagged)
            }
        val packet = Packet(ProtocolRole.SERVER, header)
        packet.body =
            object : PacketBody(header.type, ProtocolRole.SERVER) {
                override fun getSize() = 5 + audio.size

                override fun write(buffer: ByteBuffer) {
                    buffer.putShort(sequence.toShort()).putShort(42).put(codec.toByte()).put(audio)
                }

                override fun read(buffer: ByteBuffer) = error("send only")
            }
        return if (plain) packet.toByteArray() else sender.encrypt(packet).array()
    }
}
