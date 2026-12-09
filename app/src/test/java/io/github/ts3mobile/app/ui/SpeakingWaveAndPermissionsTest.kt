package io.github.ts3mobile.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakingWaveAndPermissionsTest {
    @Test fun speakingWaveHeightsStayBoundedAndAnimateOverTime() {
        val staticBars = speakingWaveBarHeights(elapsedMs = 0L, animated = false)
        assertEquals(4, staticBars.size)
        assertTrue(staticBars.all { it in 0.2f..1.0f })

        val frameA = speakingWaveBarHeights(elapsedMs = 120L, animated = true)
        val frameB = speakingWaveBarHeights(elapsedMs = 420L, animated = true)
        assertEquals(4, frameA.size)
        assertEquals(4, frameB.size)
        assertTrue(frameA.all { it in 0.14f..0.98f })
        assertTrue(frameB.all { it in 0.14f..0.98f })
        assertTrue(frameA.indices.any { kotlin.math.abs(frameA[it] - frameB[it]) > 0.05f })
    }

    @Test fun firstConnectPermissionProgressionFollowsMicBackgroundOverlayOrder() {
        val none = FirstConnectPermissionStatus(microphoneGranted = false, backgroundExempt = false, overlayGranted = false)
        assertFalse(none.allGranted)
        assertEquals(SetupPermissionStep.MICROPHONE, none.nextPending)
        assertTrue(FirstConnectPermissionPrefs.shouldShow(completed = false, status = none))
        assertFalse(FirstConnectPermissionPrefs.shouldShow(completed = true, status = none))

        val micOnly = none.copy(microphoneGranted = true)
        assertEquals(SetupPermissionStep.BACKGROUND, micOnly.nextPending)

        val micAndBg = micOnly.copy(backgroundExempt = true)
        assertEquals(SetupPermissionStep.OVERLAY, micAndBg.nextPending)

        val all = micAndBg.copy(overlayGranted = true)
        assertTrue(all.allGranted)
        assertNull(all.nextPending)
        assertFalse(FirstConnectPermissionPrefs.shouldShow(completed = false, status = all))
    }
}
