package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.protocol.NetworkPacket
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.header.ClientPacketHeader
import com.github.manevolent.ts3j.protocol.header.HeaderFlag
import com.github.manevolent.ts3j.protocol.header.ServerPacketHeader
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.nio.ByteBuffer

class VoiceBodyBoundaryTest {
    @Test fun singleByteOpusPayloadSurvivesAFlaggedPacketWithItsTrailer() {
        val header =
            ServerPacketHeader().apply {
                type = PacketBodyType.VOICE
                setPacketFlag(HeaderFlag.COMPRESSED, true)
            }
        val body = PacketBody0Voice(ProtocolRole.SERVER)
        body.read(header, ByteBuffer.wrap(byteArrayOf(0, 1, 0, 42, 4, 0xf8.toByte(), 5)))
        assertArrayEquals(byteArrayOf(0xf8.toByte()), body.codecData)
        assertEquals(5.toByte(), body.serverFlag0)
    }

    @Test fun clientVoiceNeedsOnlyThreeBytesAfterItsHeader() {
        val lengths = ArrayDeque(listOf(2, 3))
        val failures = mutableListOf<Throwable>()
        val socket =
            object : StateAwareTeamspeakClientSocket() {
                override fun isReading() = true

                override fun readDatagram(timeout: Int): NetworkPacket {
                    val header =
                        ClientPacketHeader().apply {
                            type = PacketBodyType.VOICE
                            setPacketFlag(HeaderFlag.UNENCRYPTED, true)
                            setPacketFlag(HeaderFlag.COMPRESSED, true)
                        }
                    val buffer = ByteBuffer.wrap(byteArrayOf(0, 1, 4).copyOf(lengths.removeFirst()))
                    return NetworkPacket(DatagramPacket(buffer.array(), buffer.limit()), header, buffer)
                }
            }
        socket.setExceptionHandler { failures += it }
        val body = socket.readPacket().body as PacketBody0Voice
        assertEquals(1, body.packetId)
        assertTrue(body.codecData.isEmpty())
        assertEquals(VoicePacketReadFailureReason.INVALID_LENGTH, failures.single().classifyNonFatalVoiceReadFailure()?.reason)
    }
}
