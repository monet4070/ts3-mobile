package io.github.ts3mobile.audio.opus

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Bounded RFC 7845 single-stream Ogg/Opus decoder backed by the bundled libopus JNI decoder.
 * Decodes short mono 48 kHz voice cue assets deterministically across Android 8–15 without OEM MediaCodec variance.
 */
object OggOpusDecoder {
    const val SAMPLE_RATE_HZ = 48_000
    internal const val MAX_SAMPLES = SAMPLE_RATE_HZ * 5

    private val OGG_MAGIC = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte())
    private val OPUS_HEAD = "OpusHead".encodeToByteArray()
    private val OPUS_TAGS = "OpusTags".encodeToByteArray()

    fun decode(bytes: ByteArray): ShortArray = decode(bytes) { NativeOpusDecoder() }

    internal fun decode(
        bytes: ByteArray,
        decoderFactory: () -> OpusPacketDecoder,
    ): ShortArray {
        val parsed = parseOggPackets(bytes)
        require(parsed.packets.size >= 3) { "Ogg/Opus stream missing header or audio packets" }

        val head = parsed.packets[0]
        require(head.size >= 19 && head.startsWith(OPUS_HEAD)) { "Invalid OpusHead packet" }
        val version = head[8].toInt() and 0xFF
        require(version in 1..15) { "Unsupported OpusHead version: $version" }
        val channels = head[9].toInt() and 0xFF
        require(channels == 1) { "Only mono Ogg/Opus cues are supported (channels=$channels)" }

        val headBuf = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val preSkip = headBuf.getShort(10).toInt() and 0xFFFF
        val outputGainQ78 = headBuf.getShort(16).toInt()

        val tags = parsed.packets[1]
        require(tags.size >= OPUS_TAGS.size && tags.startsWith(OPUS_TAGS)) { "Invalid OpusTags packet" }

        val chunks = ArrayList<ShortArray>(parsed.packets.size - 2)
        var totalDecoded = 0
        decoderFactory().use { decoder ->
            for (index in 2 until parsed.packets.size) {
                val frame = decoder.decode(parsed.packets[index], OpusPacketDecoder.MAX_FRAME_SIZE)
                if (frame.isEmpty()) continue
                totalDecoded += frame.size
                require(totalDecoded <= MAX_SAMPLES + preSkip) { "Ogg/Opus cue exceeds maximum supported duration" }
                chunks += frame
            }
        }

        val validTotal =
            if (parsed.lastGranule > preSkip.toLong()) {
                minOf(totalDecoded.toLong(), parsed.lastGranule).toInt()
            } else {
                totalDecoded
            }
        val netSamples = (validTotal - preSkip).coerceAtLeast(0)
        if (netSamples == 0) return ShortArray(0)

        val output = ShortArray(netSamples)
        var skipRemaining = preSkip
        var outIndex = 0
        for (chunk in chunks) {
            if (outIndex >= netSamples) break
            val start =
                if (skipRemaining >= chunk.size) {
                    skipRemaining -= chunk.size
                    continue
                } else {
                    val offset = skipRemaining
                    skipRemaining = 0
                    offset
                }
            val count = minOf(chunk.size - start, netSamples - outIndex)
            chunk.copyInto(output, destinationOffset = outIndex, startIndex = start, endIndex = start + count)
            outIndex += count
        }

        if (outputGainQ78 != 0) {
            val scale = 10.0.pow(outputGainQ78 / 5120.0)
            for (i in output.indices) {
                output[i] = (output[i] * scale).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return output
    }

    private data class ParsedOgg(
        val packets: List<ByteArray>,
        val lastGranule: Long,
    )

    private fun parseOggPackets(bytes: ByteArray): ParsedOgg {
        val packets = mutableListOf<ByteArray>()
        val currentPacket = ByteArrayOutputStream()
        var pos = 0
        var lastGranule = -1L

        while (pos < bytes.size) {
            require(pos + 27 <= bytes.size) { "Truncated Ogg page header" }
            for (i in 0 until 4) {
                require(bytes[pos + i] == OGG_MAGIC[i]) { "Invalid Ogg page sync at offset $pos" }
            }
            require(bytes[pos + 4].toInt() == 0) { "Unsupported Ogg stream version" }
            val granule = ByteBuffer.wrap(bytes, pos + 6, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (granule != -1L) lastGranule = granule

            val segmentCount = bytes[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            val bodyStart = tableStart + segmentCount
            require(bodyStart <= bytes.size) { "Truncated Ogg segment table" }

            var bodyLength = 0
            for (i in 0 until segmentCount) {
                bodyLength += bytes[tableStart + i].toInt() and 0xFF
            }
            require(bodyStart + bodyLength <= bytes.size) { "Truncated Ogg page body" }

            var bodyOffset = bodyStart
            for (i in 0 until segmentCount) {
                val segLen = bytes[tableStart + i].toInt() and 0xFF
                if (segLen > 0) {
                    currentPacket.write(bytes, bodyOffset, segLen)
                    bodyOffset += segLen
                }
                if (segLen < 255) {
                    packets += currentPacket.toByteArray()
                    currentPacket.reset()
                }
            }
            pos = bodyStart + bodyLength
        }
        require(currentPacket.size() == 0) { "Unterminated Ogg packet at end of stream" }
        return ParsedOgg(packets, lastGranule)
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i]) return false
        }
        return true
    }
}
