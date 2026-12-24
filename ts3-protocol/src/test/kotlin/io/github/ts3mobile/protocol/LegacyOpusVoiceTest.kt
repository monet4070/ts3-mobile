package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.Packet
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.header.ServerPacketHeader
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType
import com.github.manevolent.ts3j.protocol.packet.handler.client.LocalClientHandlerConnected
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.ByteBuffer
import java.util.HexFormat

class LegacyOpusVoiceTest {
    // The first two 20 ms frames of digital silence from libopus 1.6.1, mono VoIP, wideband, 20 kbps VBR.
    private val first = bytes(0x48, 0x0b, 0xe4, 0xc1, 0x36, 0xec, 0xc5, 0x80)
    private val second = bytes(0x48, 0x07, 0xc9, 0x72, 0x27, 0xe1, 0x44, 0xea, 0x50)

    @Test fun repairsBothRejectedAndPlausibleMultiFramePacketsBeforeOpusInspection() {
        // Unadjusted libopus results are invalid, two frames (20 ms) and eight frames (80 ms).
        for ((prefix, frame) in listOf(2 to first, 1 to first, 3 to second)) {
            val packet = read(bytes(prefix) + frame)
            val voice = dispatch(packet).single()
            assertArrayEquals(frame, voice.codecData)
            assertEquals(0x10, packet.header.packetFlags)
            assertEquals(42, voice.clientId)
            assertEquals(65535, voice.packetId)
        }
    }

    @Test fun trailerAndPrefixAreIndependentAndSingleByteDtxSurvives() {
        for (frame in listOf(bytes(0xf8), bytes(0x78, 0x01), bytes(0x4b, 0x41, 0x01, 0x55, 0))) {
            val packet = read(bytes(2) + frame + bytes(5), flags = 0xd0)
            val voice = dispatch(packet).single()
            assertArrayEquals(frame, voice.codecData)
            assertEquals(5.toByte(), voice.serverFlag0)
            assertEquals(0xd0, packet.header.packetFlags)
        }
    }

    @Test fun preservesCeltVbrPairsWhenTheFirstLengthLooksLikeASingleFrameHeader() {
        // libopus repacketized two 10 ms CELT frames with 72 and 73 payload bytes.
        // The 0x48 length at offset one also looks like a mono SILK 20 ms TOC.
        val pairs =
            listOf(
                bytes(0xf2, 0x48) + ByteArray(72 + 73),
                // Zero-length second frame.
                bytes(0x92, 0x48) + ByteArray(72),
                // Unsigned length and explicit frame count at offset one.
                bytes(0xf2, 0xfb, 1) + ByteArray(250),
            )
        for (payload in pairs) {
            val packet = read(payload + bytes(5), flags = 0xd0)
            val voice = dispatch(packet).single()
            assertArrayEquals(payload, voice.codecData)
            assertEquals(5.toByte(), voice.serverFlag0)
        }
    }

    @Test fun stillRepairsCeltLookingPrefixWhenTheAdvertisedFrameCannotFit() {
        val packet = read(bytes(0xf2) + first)
        assertArrayEquals(first, dispatch(packet).single().codecData)
    }

    @Test fun recognizesEqualWidthBundlesForCountsTwoThreeAndFourAcrossValidWidthsAndTocs() {
        val validTocs = listOf(0x08, 0x28, 0x48, 0x68, 0x78, 0x98, 0xb8, 0xd8, 0xf8)
        for (count in 2..4) {
            for (width in listOf(3, 17, 1276)) {
                val toc = validTocs[(count + width) % validTocs.size]
                val body =
                    ByteArray(1 + count * width).also { data ->
                        data[0] = count.toByte()
                        for (segment in 0 until count) {
                            data[1 + segment * width] = toc.toByte()
                            data[1 + segment * width + 1] = (segment + 1).toByte()
                            data[1 + segment * width + width - 1] = (0x50 + segment).toByte()
                        }
                    }
                for (flags in listOf(0x10, 0x50, 0x90, 0xd0)) {
                    val wirePayload = if (flags and 0x40 != 0) body + bytes(7) else body
                    val packet = read(wirePayload, flags = flags)
                    val voice = packet.body as PacketBody0Voice
                    val original = voice.codecData
                    assertEquals(count, dispatch(packet).size)
                    assertSame(original, voice.codecData)
                }
            }
        }
    }

    @Test fun rejectsInvalidBundleCountsWidthsHeadersAndFallsBackWithoutPartialSplit() {
        val seg = bytes(0x48, 0x11, 0x22, 0x33)
        val nonBundleShapes =
            listOf(
                // Count outside 2..4.
                bytes(0) + seg + seg,
                bytes(1) + seg,
                bytes(5) + seg + seg + seg + seg + seg,
                bytes(255) + seg + seg,
                // Length not divisible / truncated.
                bytes(2) + seg + bytes(0x48, 0x11, 0x22),
                bytes(3) + seg + seg + bytes(0x48, 0x11),
                // Width below 3 or above 1276.
                bytes(2, 0x48, 0x01, 0x48, 0x02),
                bytes(2) + (bytes(0x48) + ByteArray(1276)) + (bytes(0x48) + ByteArray(1276)),
                // Middle or trailing segment TOC mismatch (including another valid mono 20 ms TOC).
                bytes(3) + seg + bytes(0x78, 0x11, 0x22, 0x33) + seg,
                bytes(3) + seg + seg + bytes(0x00, 0x11, 0x22, 0x33),
                bytes(2) + seg + bytes(0x49, 0x11, 0x22, 0x33),
                // Non-code-0, stereo, or 10 ms TOCs.
                bytes(2, 0x4c, 0x01, 0x02, 0x4c, 0x03, 0x04),
                bytes(2, 0x40, 0x01, 0x02, 0x40, 0x03, 0x04),
                bytes(2, 0x4b, 0x01, 0x02, 0x4b, 0x01, 0x03),
            )
        for (payload in nonBundleShapes) {
            val packet = read(payload)
            assertEquals(1, dispatch(packet).size)
        }

        // Count 4 with bad trailing segment must not strip byte 0 either (4 & 3 == 0 in QA-v4.1 fallback).
        val badFour = bytes(4) + seg + seg + seg + bytes(0x78, 0x11, 0x22, 0x33)
        val badFourPacket = read(badFour)
        val badFourVoice = badFourPacket.body as PacketBody0Voice
        val originalBadFour = badFourVoice.codecData
        assertSame(originalBadFour, dispatch(badFourPacket).single().codecData)

        // Count 2 with mismatched second segment falls back cleanly to QA-v4.1 single-frame prefix removal.
        val fallbackTwo = bytes(2) + seg + bytes(0x99, 0x11, 0x22, 0x33)
        val fallbackPacket = read(fallbackTwo)
        assertArrayEquals(seg + bytes(0x99, 0x11, 0x22, 0x33), dispatch(fallbackPacket).single().codecData)
    }

    @Test fun documentsSyntheticAmbiguousPayloadsThatMatchSinglePacketBundleShape() {
        // Section 3.2 counterexamples: ordinary single Opus frames that happen to repeat their TOC at
        // the midpoint when artificially prefixed with 0x02 under flag 0x10.
        val ambiguous =
            listOf(
                HexFormat.of().parseHex(
                    "689a4388d13b709c622ddd0b566ebd7c161489a33c455117aabf64b80b31c0169d9a" +
                        "686dd432640e21c9e231cd1f29e0205bbd86f74eff07663e35360eb233f7a05721bb",
                ),
                HexFormat.of().parseHex(
                    "48a45b5b15ab7a4a58b1d3c578d2f6f92e39" +
                        "48904ea228f760402203565b19893f511260",
                ),
            )
        for (singleFrame in ambiguous) {
            // Unprefixed ordinary packets are never split even with 0x10.
            val clean = read(singleFrame, flags = 0x10)
            assertArrayEquals(singleFrame, dispatch(clean).single().codecData)

            // With an artificial count byte 2, single-packet inspection matches N = 2;
            // downstream duplicate/overlap diagnostics catch the following S + 1 packet.
            val synthetic = read(bytes(2) + singleFrame, flags = 0x10)
            assertEquals(2, dispatch(synthetic).size)
        }
    }

    @Test fun otherFlagsCodecsWhispersAndClientRoleKeepTheOriginalAudio() {
        val seg = bytes(0x78, 0x11, 0x22, 0x33)
        val bundled = bytes(2) + seg + seg
        for (flags in listOf(0, 0x80, 0x30, 0x40, 0x70, 0xb0, 0xf0, 0x18, 0x110)) {
            val audio = if (flags and 0x40 != 0) bundled + bytes(5) else bundled
            val packet = read(audio, flags)
            assertArrayEquals(bundled, dispatch(packet).single().codecData)
        }
        for (codec in listOf(CodecType.OPUS_MUSIC, CodecType.SPEEX_WIDEBAND)) {
            val packet = read(bundled, codec = codec)
            assertArrayEquals(bundled, dispatch(packet).single().codecData)
        }
        val whisper = read(bundled, type = PacketBodyType.VOICE_WHISPER)
        val whispers = mutableListOf<PacketBody1VoiceWhisper>()
        socket.setWhisperHandler { whispers += it }
        assertEquals(0, dispatch(whisper).size)
        assertArrayEquals(bundled, whispers.single().codecData)

        val clientHeader =
            ServerPacketHeader().also {
                it.type = PacketBodyType.VOICE
                it.packetFlags = 0x10
            }
        val clientBody =
            PacketBody0Voice(ProtocolRole.CLIENT).apply {
                codecType = CodecType.OPUS_VOICE
                codecData = bundled.copyOf()
            }
        val outbound = Packet(ProtocolRole.CLIENT, clientHeader).apply { body = clientBody }
        assertSame(clientBody, dispatch(outbound).single())
        assertArrayEquals(bundled, clientBody.codecData)
    }

    @Test fun leavesMarkersNormalFramesAndUnrecognizedShapesAlone() {
        val unchanged =
            listOf(
                bytes(),
                bytes(0xf8),
                bytes(0x03),
                bytes(0x04),
                first,
                // Code 0 at both offsets.
                bytes(0x48, 0x48, 0x55),
                // One padded frame at offset zero.
                bytes(0x4b, 0x41, 1, 0x55, 0),
                // 10 ms.
                bytes(2, 0x40, 1),
                // Stereo.
                bytes(2, 0x4c, 1),
                // Two frames.
                bytes(2, 0x49, 1, 2),
                // Missing explicit count.
                bytes(2, 0x4b),
                bytes(2, 0x4b, 2, 1, 2),
                bytes(2, 0x48) + ByteArray(1276),
            )
        for (payload in unchanged) {
            val packet = read(payload)
            val voice = packet.body as PacketBody0Voice
            val original = voice.codecData
            assertSame(original, dispatch(packet).single().codecData)
        }
    }

    private val socket = LocalTeamspeakClientSocket()
    private val handler = LocalClientHandlerConnected(socket)

    private fun dispatch(packet: Packet): List<PacketBody0Voice> {
        val delivered = mutableListOf<PacketBody0Voice>()
        socket.setVoiceHandler { delivered += it }
        handler.handlePacket(packet)
        return delivered
    }

    private fun read(
        payload: ByteArray,
        flags: Int = 0x10,
        codec: CodecType = CodecType.OPUS_VOICE,
        type: PacketBodyType = PacketBodyType.VOICE,
    ): Packet {
        val header =
            ServerPacketHeader().also {
                it.type = type
                it.packetFlags = flags
            }
        val buffer = ByteBuffer.wrap(bytes(0xff, 0xff, 0, 42, codec.index) + payload)
        return Packet(ProtocolRole.SERVER, header).apply { readBody(buffer) }
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
