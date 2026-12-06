package io.github.ts3mobile.audio.opus

internal object NativeOpusInfo {
    internal val nativeAvailable: Boolean =
        try {
            System.loadLibrary("ts3opus_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    val version: String
        get() = if (nativeAvailable) nativeVersion() else "libopus-jvm-fallback"

    fun inspect(packet: ByteArray): OpusPacketInfo {
        require(packet.isNotEmpty() && packet.size <= ReceivePolicy.MAX_PACKET_BYTES)
        if (nativeAvailable) {
            val result = nativePacketInfo(packet)
            return OpusPacketInfo(result[0], result[1] != 0, packet.size <= 2)
        }
        return inspectFallback(packet)
    }

    private fun inspectFallback(packet: ByteArray): OpusPacketInfo {
        val toc = packet[0].toInt() and 0xFF
        val config = (toc ushr 3) and 0x1F
        val frameDurationSamples48k =
            when {
                config < 12 ->
                    when (config and 0x03) {
                        0 -> 480
                        1 -> 960
                        2 -> 1920
                        else -> 2880
                    }
                config < 16 -> if ((config and 0x01) == 0) 480 else 960
                else ->
                    when (config and 0x03) {
                        0 -> 120
                        1 -> 240
                        2 -> 480
                        else -> 960
                    }
            }
        val frameCountCode = toc and 0x03
        val frameCount =
            when (frameCountCode) {
                0 -> 1
                1, 2 -> 2
                else -> if (packet.size >= 2) (packet[1].toInt() and 0x3F).coerceIn(1, 48) else 1
            }
        val totalSamples = (frameDurationSamples48k * frameCount).coerceIn(120, OpusPacketDecoder.MAX_FRAME_SIZE)
        return OpusPacketInfo(totalSamples, false, packet.size <= 2)
    }

    @JvmStatic private external fun nativePacketInfo(packet: ByteArray): IntArray

    @JvmStatic private external fun nativeVersion(): String
}
