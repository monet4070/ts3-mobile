package io.github.ts3mobile.app.ui

import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelDragMoveTest {
    @Test
    fun resolveDropChannelIdMatchesContainingBand() {
        val bands =
            listOf(
                ChannelDropBand(channelId = 1, topY = 100f, bottomY = 200f),
                ChannelDropBand(channelId = 2, topY = 201f, bottomY = 340f),
            )
        assertNull(resolveDropChannelId(50f, bands))
        assertEquals(1, resolveDropChannelId(100f, bands))
        assertEquals(1, resolveDropChannelId(150f, bands))
        assertEquals(2, resolveDropChannelId(280f, bands))
        assertNull(resolveDropChannelId(400f, bands))
    }

    @Test
    fun computeDragAutoScrollDeltaScalesNearViewportEdges() {
        assertEquals(0f, computeDragAutoScrollDelta(200f, viewportHeight = 600f, edgeZonePx = 60f, maxStepPx = 12f), 0.001f)
        val topScroll = computeDragAutoScrollDelta(30f, viewportHeight = 600f, edgeZonePx = 60f, maxStepPx = 12f)
        assertEquals(-6f, topScroll, 0.001f)
        val bottomScroll = computeDragAutoScrollDelta(570f, viewportHeight = 600f, edgeZonePx = 60f, maxStepPx = 12f)
        assertEquals(6f, bottomScroll, 0.001f)
        assertTrue(computeDragAutoScrollDelta(-10f, viewportHeight = 600f, edgeZonePx = 60f, maxStepPx = 12f) == -12f)
        assertEquals(0f, computeDragAutoScrollDelta(10f, viewportHeight = 0f, edgeZonePx = 60f, maxStepPx = 12f), 0.001f)
    }

    @Test
    fun dragStateTracksHoverTargetAndResetsOnFinishOrCancel() {
        val participant = Ts3Participant(2, 2, "monet", false, false, false, "uid-monet")
        val state = ChannelDragMoveState()
        state.recordChannelBand(1, 100f, 180f)
        state.recordChannelBand(2, 181f, 320f)
        state.recordParticipantBand(participant, 240f, 284f)

        assertEquals(participant, state.hitParticipantAt(260f))
        assertNull(state.hitParticipantAt(150f))

        state.beginPeek(participant, 260f)
        assertEquals(ChannelMemberPressPhase.PEEKING, state.phase)
        assertEquals(participant, state.peekingParticipant)
        assertNull(state.draggingParticipant)
        assertEquals(participant, state.finishPeek())
        assertEquals(ChannelMemberPressPhase.IDLE, state.phase)

        state.beginPeek(participant, 260f)
        state.promoteToDrag(240f)
        assertEquals(ChannelMemberPressPhase.DRAGGING, state.phase)
        assertNull(state.peekingParticipant)
        assertEquals(2, state.hoveredChannelId)

        state.updatePointer(140f)
        assertEquals(1, state.hoveredChannelId)
        assertEquals(1, state.finishDrag())
        assertNull(state.draggingParticipant)
        assertNull(state.hoveredChannelId)

        state.beginDrag(participant, 140f)
        state.cancelDrag()
        assertEquals(ChannelMemberPressPhase.IDLE, state.phase)
        assertNull(state.draggingParticipant)
        assertNull(state.hoveredChannelId)
    }
}
