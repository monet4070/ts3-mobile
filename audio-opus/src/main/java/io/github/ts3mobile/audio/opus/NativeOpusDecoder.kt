package io.github.ts3mobile.audio.opus

internal class NativeOpusDecoder : OpusPacketDecoder {
    private var handle = if (NativeOpusInfo.nativeAvailable) nativeCreate(SAMPLE_RATE, CHANNEL_COUNT) else FALLBACK_HANDLE

    override fun packetInfo(packet: ByteArray): OpusPacketInfo = NativeOpusInfo.inspect(packet)

    @Synchronized
    override fun decodeFec(
        packet: ByteArray,
        frameSize: Int,
    ): ShortArray {
        check(handle != 0L) { "Opus decoder is closed" }
        require(frameSize in setOf(480, 960))
        if (!NativeOpusInfo.nativeAvailable) return ShortArray(frameSize)
        return nativeDecodeFec(handle, packet, frameSize)
    }

    @Synchronized
    override fun decode(
        packet: ByteArray?,
        frameSize: Int,
    ): ShortArray {
        check(handle != 0L) { "Opus decoder is closed" }
        require(frameSize in 1..OpusPacketDecoder.MAX_FRAME_SIZE) { "Invalid Opus frame size: $frameSize" }
        if (!NativeOpusInfo.nativeAvailable) return ShortArray(frameSize)
        return nativeDecode(handle, packet, frameSize)
    }

    @Synchronized
    override fun reset() {
        check(handle != 0L) { "Opus decoder is closed" }
        if (NativeOpusInfo.nativeAvailable) {
            nativeReset(handle)
        }
    }

    @Synchronized
    override fun close() {
        val current = handle
        if (current == 0L) return
        handle = 0L
        if (NativeOpusInfo.nativeAvailable) {
            nativeDestroy(current)
        }
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNEL_COUNT = 1
        const val FALLBACK_HANDLE = -1L

        @JvmStatic
        private external fun nativeCreate(
            sampleRate: Int,
            channels: Int,
        ): Long

        @JvmStatic
        private external fun nativeDecode(
            handle: Long,
            packet: ByteArray?,
            frameSize: Int,
        ): ShortArray

        @JvmStatic
        private external fun nativeReset(handle: Long)

        @JvmStatic private external fun nativeDecodeFec(
            handle: Long,
            packet: ByteArray,
            frameSize: Int,
        ): ShortArray

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
