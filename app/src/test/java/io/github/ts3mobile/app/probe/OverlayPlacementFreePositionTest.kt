package io.github.ts3mobile.app.probe

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayPlacementFreePositionTest {
    @Test
    fun capturesAndPlacesFreePositionWithinSafeBounds() {
        val limits =
            OverlayLimits(
                left = 10,
                top = 20,
                right = 1010,
                bottom = 2020,
                width = 200,
                height = 100,
                headerHeight = 100,
            )
        val captured = limits.captureFree(OverlayPosition(left = 410, top = 970))
        assertEquals(0.5f, captured.xFraction, 0.001f)
        assertEquals(0.5f, captured.yFraction, 0.001f)

        val placed = limits.placeFree(captured)
        assertEquals(OverlayPosition(left = 410, top = 970), placed)

        // Clamps out-of-range fractions cleanly.
        assertEquals(OverlayPosition(left = 10, top = 20), limits.placeFree(OverlayFreePosition(-1f, -2f)))
        assertEquals(OverlayPosition(left = 810, top = 1920), limits.placeFree(OverlayFreePosition(2f, 3f)))
    }

    @Test
    fun opacityOnlyAppliesWhenCollapsedAndIdle() {
        assertEquals(.35f, floatingPttOpacity(10, expanded = false, active = false), .0001f)
        assertEquals(.70f, floatingPttOpacity(70, expanded = false, active = false), .0001f)
        assertEquals(1f, floatingPttOpacity(101, expanded = false, active = false), .0001f)
        assertEquals(1f, floatingPttOpacity(55, expanded = true, active = false), .0001f)
        assertEquals(1f, floatingPttOpacity(55, expanded = false, active = true), .0001f)
    }
}
