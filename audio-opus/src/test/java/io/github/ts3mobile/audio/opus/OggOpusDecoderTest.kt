package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OggOpusDecoderTest {
    @Test
    fun decodesPacketsTrimsPreSkipAndTailUsingGranulePosition() {
        val opusHead = opusHead(channels = 1, preSkip = 2, outputGainQ78 = 0)
        val opusTags = "OpusTags\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000".encodeToByteArray()
        val packet1 = byteArrayOf(1, 2, 3)
        val packet2 = ByteArray(300) { (it % 127).toByte() } // Spans two lacing segments (255 + 45)
        val ogg =
            concat(
                oggPage(granule = 0L, packets = listOf(opusHead)),
                oggPage(granule = 0L, packets = listOf(opusTags)),
                // Decodes 4 + 4 = 8 samples; preSkip = 2, lastGranule = 7 -> net 5 samples [30, 40, 50, 60, 70]
                oggPage(granule = 7L, packets = listOf(packet1, packet2)),
            )

        val frames = ArrayDeque(listOf(shortArrayOf(10, 20, 30, 40), shortArrayOf(50, 60, 70, 80)))
        val receivedPackets = mutableListOf<ByteArray>()
        var closed = false
        val decoded =
            OggOpusDecoder.decode(ogg) {
                FakeDecoder(
                    onDecode = { packet ->
                        receivedPackets += packet
                        frames.removeFirst()
                    },
                    onClose = { closed = true },
                )
            }

        assertTrue(closed)
        assertEquals(2, receivedPackets.size)
        assertArrayEquals(packet1, receivedPackets[0])
        assertArrayEquals(packet2, receivedPackets[1])
        assertArrayEquals(shortArrayOf(30, 40, 50, 60, 70), decoded)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsStereoOggOpusStream() {
        val stereo =
            concat(
                oggPage(granule = 0L, packets = listOf(opusHead(channels = 2, preSkip = 0, outputGainQ78 = 0))),
                oggPage(granule = 0L, packets = listOf("OpusTags".encodeToByteArray())),
                oggPage(granule = 4L, packets = listOf(byteArrayOf(1))),
            )
        OggOpusDecoder.decode(stereo) { FakeDecoder({ shortArrayOf(1, 2, 3, 4) }) }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidOggSyncHeader() {
        OggOpusDecoder.decode("NOT_AN_OGG_FILE_AT_ALL_0123456789".encodeToByteArray()) {
            FakeDecoder({ shortArrayOf() })
        }
    }

    private fun opusHead(
        channels: Int,
        preSkip: Int,
        outputGainQ78: Int,
    ): ByteArray {
        val buf = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("OpusHead".encodeToByteArray())
        buf.put(1) // version
        buf.put(channels.toByte())
        buf.putShort(preSkip.toShort())
        buf.putInt(48_000)
        buf.putShort(outputGainQ78.toShort())
        buf.put(0) // channel mapping family
        return buf.array()
    }

    private fun oggPage(
        granule: Long,
        packets: List<ByteArray>,
    ): ByteArray {
        val segments = mutableListOf<Byte>()
        val body = ByteArrayOutputStream()
        for (packet in packets) {
            body.write(packet)
            var remaining = packet.size
            while (remaining >= 255) {
                segments += 255.toByte()
                remaining -= 255
            }
            segments += remaining.toByte()
        }
        val header = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN)
        header.put("OggS".encodeToByteArray())
        header.put(0) // version
        header.put(0) // header type
        header.putLong(granule)
        header.putInt(1) // serial
        header.putInt(0) // sequence
        header.putInt(0) // crc
        header.put(segments.size.toByte())
        return ByteArrayOutputStream().apply {
            write(header.array())
            write(segments.toByteArray())
            write(body.toByteArray())
        }.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            for (part in parts) write(part)
        }.toByteArray()

    private class FakeDecoder(
        private val onDecode: (ByteArray) -> ShortArray,
        private val onClose: () -> Unit = {},
    ) : OpusPacketDecoder {
        override fun packetInfo(packet: ByteArray): OpusPacketInfo = error("unused")

        override fun decodeFec(
            packet: ByteArray,
            frameSize: Int,
        ): ShortArray = error("unused")

        override fun decode(
            packet: ByteArray?,
            frameSize: Int,
        ): ShortArray = onDecode(requireNotNull(packet))

        override fun reset() = Unit

        override fun close() = onClose()
    }
}
