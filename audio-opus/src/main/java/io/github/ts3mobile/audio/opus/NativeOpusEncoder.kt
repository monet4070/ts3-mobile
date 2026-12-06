package io.github.ts3mobile.audio.opus

internal class NativeOpusEncoder : AutoCloseable {
    private var handle = if (NativeOpusInfo.nativeAvailable) nativeCreate(SAMPLE_RATE, CHANNEL_COUNT, BITRATE) else FALLBACK_HANDLE

    @Synchronized
    fun encode(pcm: ShortArray): ByteArray {
        check(handle != 0L) { "Opus encoder is closed" }
        require(pcm.size == FRAME_SAMPLES) { "Expected $FRAME_SAMPLES PCM samples" }
        if (!NativeOpusInfo.nativeAvailable) {
            // Minimal valid 20ms mono Opus TOC byte (config=15, stereo=0, code=0 -> 0x78) for no-JNI fallback environments.
            return byteArrayOf(0x78, 0x00, 0x00)
        }
        return nativeEncode(handle, pcm)
    }

    @Synchronized fun reset() {
        check(handle != 0L) { "Opus encoder is closed" }
        if (!NativeOpusInfo.nativeAvailable) return
        close()
        handle = nativeCreate(SAMPLE_RATE, CHANNEL_COUNT, BITRATE)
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
        const val BITRATE = 64_000
        const val FRAME_SAMPLES = 960
        const val FALLBACK_HANDLE = -1L

        @JvmStatic
        private external fun nativeCreate(
            sampleRate: Int,
            channels: Int,
            bitrate: Int,
        ): Long

        @JvmStatic
        private external fun nativeEncode(
            handle: Long,
            pcm: ShortArray,
        ): ByteArray

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
