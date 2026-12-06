package io.github.ts3mobile.audio.opus

internal class NativeRnNoiseProcessor : AutoCloseable {
    private var handle = if (NativeOpusInfo.nativeAvailable) nativeCreate() else FALLBACK_HANDLE

    @Synchronized
    fun processInPlace(pcm: ShortArray): Float {
        check(handle != 0L) { "RNNoise processor is closed" }
        require(pcm.isNotEmpty() && pcm.size % FRAME_SAMPLES == 0) {
            "PCM must contain complete $FRAME_SAMPLES-sample RNNoise frames"
        }
        if (!NativeOpusInfo.nativeAvailable) return 0.5f
        return nativeProcessInPlace(handle, pcm)
    }

    @Synchronized fun reset() {
        check(handle != 0L) { "RNNoise processor is closed" }
        if (!NativeOpusInfo.nativeAvailable) return
        close()
        handle = nativeCreate()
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
        const val FRAME_SAMPLES = 480
        const val FALLBACK_HANDLE = -1L

        @JvmStatic
        private external fun nativeCreate(): Long

        @JvmStatic
        private external fun nativeProcessInPlace(
            handle: Long,
            pcm: ShortArray,
        ): Float

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
