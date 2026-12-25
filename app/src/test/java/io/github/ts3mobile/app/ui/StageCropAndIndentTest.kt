package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.appearance.StageCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StageCropAndIndentTest {
    @Test fun portraitPanBeforeZoomDoesNotSnapHorizontalOriginToEdge() {
        val initial = StageCrop(zoom = 1f, x = 0.5f, y = 0.5f)
        // Portrait 900x1600 photo: at zoom 1.0x the 2:1 crop occupies full width (900x450), spanX == 0.
        val panned = initial.panBy(900, 1600, viewportWidth = 600, viewportHeight = 300, deltaX = 24f, deltaY = -60f)
        assertEquals(0.5f, panned.x, 0.0001f)
        assertTrue(panned.y > 0.5f)
    }

    @Test fun zoomedPhotoPansSmoothlyOnBothAxes() {
        val zoomed = StageCrop(zoom = 2f, x = 0.5f, y = 0.5f)
        val panned = zoomed.panBy(1600, 900, viewportWidth = 600, viewportHeight = 300, deltaX = -60f, deltaY = 30f)
        assertTrue(panned.x > 0.5f && panned.x < 1f)
        assertTrue(panned.y < 0.5f && panned.y > 0f)
    }

    @Test fun mirroredGuideCoordinatesFollowRtlLayoutDirection() {
        assertEquals(25f, mirroredGuideX(25f, 320f, rtl = false), 0f)
        assertEquals(295f, mirroredGuideX(25f, 320f, rtl = true), 0f)
        assertEquals(39f, guideBranchEndX(25f, 14f, 100f, 320f, rtl = false), 0f)
        assertEquals(281f, guideBranchEndX(25f, 14f, 100f, 320f, rtl = true), 0f)
        assertEquals(100f, guideBranchEndX(95f, 14f, 100f, 320f, rtl = false), 0f)
        assertEquals(220f, guideBranchEndX(95f, 14f, 100f, 320f, rtl = true), 0f)
    }

    @Test fun deepSubchannelIndentLeavesRoomForNicknamesOn320DpScreens() {
        val deepNarrow = channelParticipantIndent(depth = 6, screenWidthDp = 320)
        // 320dp - startPadding - 17dp status - 8dp gap - 48dp poke - 6dp end - 26dp 1 icon >= 115dp for nickname & badge.
        val remainingDp = 320 - deepNarrow.startPaddingDp - 17 - 8 - 48 - 6 - 26
        assertTrue("Expected positive room for nickname on 320dp, got $remainingDp dp", remainingDp >= 100)
        assertEquals(1, deepNarrow.maxVisibleGroupIcons)
    }
}
