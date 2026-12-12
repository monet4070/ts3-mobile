package io.github.ts3mobile.app.ui

import io.github.ts3mobile.protocol.GroupIconRef
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Test

class ParticipantGroupIconsTest {
    @Test
    fun resolvesChannelThenServerIconsDeduplicated() {
        val builtInAdmin = requireNotNull(GroupIconRef.parse("300"))
        val customIcon = requireNotNull(GroupIconRef.parse("987654"))
        val snapshot =
            SessionSnapshot(
                serverGroupIcons = mapOf(6 to builtInAdmin, 9 to customIcon),
                channelGroupIcons = mapOf(5 to builtInAdmin),
            )
        val participant =
            Ts3Participant(
                id = 1,
                channelId = 2,
                nickname = "Alice",
                isTalking = false,
                isInputMuted = false,
                isOutputMuted = false,
                serverGroupIds = listOf(6, 9, 10),
                channelGroupId = 5,
            )

        assertEquals(listOf(builtInAdmin, customIcon), resolveParticipantGroupIcons(participant, snapshot))
    }

    @Test
    fun mapsBuiltInGroupLettersAndCountryFlagAndDuration() {
        assertEquals("S", builtInGroupLetter(300))
        assertEquals("C", builtInGroupLetter(100))
        assertEquals("O", builtInGroupLetter(200))
        assertEquals("V", builtInGroupLetter(500))
        assertEquals("P", builtInGroupLetter(600))
        assertEquals(null, builtInGroupLetter(400))

        assertEquals("\uD83C\uDDE8\uD83C\uDDF3", countryCodeToFlagEmoji("cn"))
        assertEquals(null, countryCodeToFlagEmoji("123"))

        assertEquals(Triple(1L, 2L, 3L), formatConnectedDurationParts(((1L * 86_400) + (2L * 3_600) + (3L * 60)) * 1_000L))
    }
}
