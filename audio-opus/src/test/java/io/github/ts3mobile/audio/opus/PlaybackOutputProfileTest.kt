package io.github.ts3mobile.audio.opus

import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaybackOutputProfileTest {
    @Test fun bluetoothBufferIsClampedAndHonorsLargerPlatformMinimums() {
        val bluetooth = PlaybackOutputProfile.select(bluetoothExpected = true, standardBluetoothEnabled = true)
        assertEquals(AudioTrack.PERFORMANCE_MODE_NONE, bluetooth.performanceMode)
        assertEquals(1920, bluetooth.startFrames)
        assertEquals(15_360, bluetooth.bufferBytes(2_000))
        assertEquals(20_000, bluetooth.bufferBytes(5_000))
        assertEquals(23_040, bluetooth.bufferBytes(10_000))
        assertEquals(30_000, bluetooth.bufferBytes(30_000))
    }

    @Test fun ordinaryOutputsAndBluetoothOptOutKeepLowLatencyConfiguration() {
        val ordinary = PlaybackOutputProfile.select(bluetoothExpected = false, standardBluetoothEnabled = true)
        assertEquals(ordinary, PlaybackOutputProfile.select(bluetoothExpected = true, standardBluetoothEnabled = false))
        assertEquals(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, ordinary.performanceMode)
        assertEquals(0, ordinary.startFrames)
        assertEquals(3_840, ordinary.bufferBytes(2_000))
        assertEquals(8_000, ordinary.bufferBytes(8_000))
    }

    @Test fun startThresholdResolvesAppliedValueOrFallsBackToActualPlatformThreshold() {
        assertEquals(
            1920,
            resolveStartThresholdFrames(
                requestedFrames = 1920,
                capacityFrames = 7680,
                applyStartThreshold = { it },
                readActualThreshold = { error("unused") },
                readEffectiveBufferFrames = { 7680 },
            ),
        )

        var failureCallbacks = 0
        assertEquals(
            3840,
            resolveStartThresholdFrames(
                requestedFrames = 1920,
                capacityFrames = 7680,
                applyStartThreshold = { throw IllegalStateException("rejected") },
                readActualThreshold = { 3840 },
                readEffectiveBufferFrames = { 7680 },
                onApplyFailure = { failureCallbacks++ },
            ),
        )
        assertEquals(1, failureCallbacks)

        assertEquals(
            7680,
            resolveStartThresholdFrames(
                requestedFrames = 1920,
                capacityFrames = 7680,
                applyStartThreshold = { -3 },
                readActualThreshold = { 0 },
                readEffectiveBufferFrames = { 7680 },
                onApplyFailure = { failureCallbacks++ },
            ),
        )
        assertEquals(2, failureCallbacks)

        assertThrows(IllegalStateException::class.java) {
            resolveStartThresholdFrames(
                requestedFrames = 1920,
                capacityFrames = 7680,
                applyStartThreshold = { -3 },
                readActualThreshold = { -1 },
                readEffectiveBufferFrames = { 0 },
            )
        }
    }

    @Test fun platformThresholdCannotRequireMoreFramesThanTheEffectiveBuffer() {
        for (applied in listOf(-3, 7680)) {
            assertEquals(
                1920,
                resolveStartThresholdFrames(
                    requestedFrames = 1920,
                    capacityFrames = 7680,
                    applyStartThreshold = { applied },
                    readActualThreshold = { 7680 },
                    readEffectiveBufferFrames = { 1920 },
                ),
            )
        }
    }
}
