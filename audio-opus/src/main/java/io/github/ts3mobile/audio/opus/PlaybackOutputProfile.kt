package io.github.ts3mobile.audio.opus

import android.media.AudioTrack

internal enum class PlaybackOutputProfile(val startFrames: Int) {
    LOW_LATENCY(0),
    BLUETOOTH(4 * TalkerJitterPipeline.MIX_TICK_SAMPLES),
    ;

    val performanceMode: Int
        get() = if (this == BLUETOOTH) AudioTrack.PERFORMANCE_MODE_NONE else AudioTrack.PERFORMANCE_MODE_LOW_LATENCY

    fun bufferBytes(minimumBytes: Int): Int =
        when (this) {
            LOW_LATENCY -> maxOf(minimumBytes, 4 * MIX_FRAMES * BYTES_PER_FRAME)
            BLUETOOTH -> maxOf(minimumBytes, (4L * minimumBytes).coerceIn(MIN_BLUETOOTH_BYTES, MAX_BLUETOOTH_BYTES).toInt())
        }

    companion object {
        private const val MIX_FRAMES = TalkerJitterPipeline.MIX_TICK_SAMPLES
        private const val BYTES_PER_FRAME = 2
        private const val MIN_BLUETOOTH_BYTES = 16L * MIX_FRAMES * BYTES_PER_FRAME
        private const val MAX_BLUETOOTH_BYTES = 24L * MIX_FRAMES * BYTES_PER_FRAME

        fun select(
            bluetoothExpected: Boolean,
            standardBluetoothEnabled: Boolean,
        ): PlaybackOutputProfile = if (bluetoothExpected && standardBluetoothEnabled) BLUETOOTH else LOW_LATENCY
    }
}

internal fun resolveStartThresholdFrames(
    requestedFrames: Int,
    capacityFrames: Int,
    applyStartThreshold: (Int) -> Int,
    readActualThreshold: () -> Int,
    readEffectiveBufferFrames: () -> Int,
    onApplyFailure: (RuntimeException?) -> Unit = {},
): Int {
    if (requestedFrames <= 0) return 0
    check(capacityFrames > 0) { "Unable to determine audio buffer capacity: $capacityFrames" }
    val target = minOf(requestedFrames, capacityFrames)
    val applied =
        try {
            applyStartThreshold(target).also { result ->
                if (result !in 1..capacityFrames) onApplyFailure(null)
            }
        } catch (error: RuntimeException) {
            onApplyFailure(error)
            0
        }
    val actual =
        applied.takeIf { it in 1..capacityFrames }
            ?: runCatching(readActualThreshold).getOrNull()?.takeIf { it in 1..capacityFrames }
    val effectiveBuffer = runCatching(readEffectiveBufferFrames).getOrNull()?.takeIf { it in 1..capacityFrames }
    // Android starts at the smaller of the configured threshold and the writable buffer.
    if (actual != null) return minOf(actual, effectiveBuffer ?: actual)
    if (effectiveBuffer != null) return effectiveBuffer
    error("Unable to determine audio start threshold")
}
