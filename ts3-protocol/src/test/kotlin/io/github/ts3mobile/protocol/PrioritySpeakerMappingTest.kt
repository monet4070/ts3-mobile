package io.github.ts3mobile.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrioritySpeakerMappingTest {
    @Test
    fun updatesPrioritySpeakerFlagFromTeamSpeakMap() {
        val base =
            Ts3Participant(
                id = 5,
                channelId = 1,
                nickname = "Leader",
                isTalking = false,
                isInputMuted = false,
                isOutputMuted = false,
            )
        assertFalse(base.isPrioritySpeaker)

        val elevated = base.withTeamSpeakUpdates(mapOf("client_is_priority_speaker" to "1"))
        assertTrue(elevated.isPrioritySpeaker)

        val unchanged = elevated.withTeamSpeakUpdates(mapOf("client_nickname" to "Leader2"))
        assertTrue(unchanged.isPrioritySpeaker)

        val cleared = unchanged.withTeamSpeakUpdates(mapOf("client_is_priority_speaker" to "0"))
        assertFalse(cleared.isPrioritySpeaker)
    }
}
