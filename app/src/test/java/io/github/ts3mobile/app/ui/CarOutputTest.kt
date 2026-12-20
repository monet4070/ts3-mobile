package io.github.ts3mobile.app.ui

import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingError
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.audio.opus.AudioRoutingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarOutputTest {
    private val bluetooth = AudioRouteOption(1, AudioRouteKind.BLUETOOTH)
    private val speaker = AudioRouteOption(2, AudioRouteKind.SPEAKER)
    private val wired = AudioRouteOption(3, AudioRouteKind.WIRED)
    private val earpiece = AudioRouteOption(4, AudioRouteKind.EARPIECE)
    private val routing = AudioRoutingState(listOf(bluetooth, speaker, wired, earpiece), speaker.id, safetyMuted = true)

    @Test fun outputPickerSkipsEarpieceAndKeepsDistinctUsableRoutes() {
        assertEquals(listOf(bluetooth, speaker, wired), routing.carOutputs())
        assertEquals(listOf(AudioRoutingState.SystemRoute), AudioRoutingState.Default.carOutputs())
    }

    @Test fun safetyConfirmationOnlyAppliesToTheSelectedSuccessfulRoute() {
        assertTrue(routing.canResumeOn(speaker))
        assertFalse(routing.canResumeOn(bluetooth))
        assertFalse(routing.copy(routes = listOf(wired)).canResumeOn(speaker))
        assertFalse(routing.copy(switching = true).canResumeOn(speaker))
        assertFalse(routing.copy(safetyMuted = false).canResumeOn(speaker))
        assertFalse(routing.copy(error = AudioRoutingError(AudioRoutingErrorKind.SWITCH_DENIED)).canResumeOn(speaker))
    }
}
