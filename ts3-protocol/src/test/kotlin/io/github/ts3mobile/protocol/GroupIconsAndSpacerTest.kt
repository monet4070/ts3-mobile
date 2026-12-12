package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupIconsAndSpacerTest {
    @Test
    fun distinguishesBuiltInFromCustomAndSignedNegativeGroupIcons() {
        assertNull(GroupIconRef.parse("0"))
        assertNull(GroupIconRef.parse(""))
        assertEquals(GroupIconRef.BuiltIn(300), GroupIconRef.parse("300"))
        assertEquals(GroupIconRef.BuiltIn(100), GroupIconRef.parse("100"))
        assertEquals(GroupIconRef.BuiltIn(600), GroupIconRef.parse("600"))

        val customPos = GroupIconRef.parse("123456789")
        assertTrue(customPos is GroupIconRef.Custom)
        assertEquals(123456789L, (customPos as GroupIconRef.Custom).icon.id)

        val customNeg = GroupIconRef.parse("-1")
        assertTrue(customNeg is GroupIconRef.Custom)
        assertEquals(0xffff_ffffL, (customNeg as GroupIconRef.Custom).icon.id)
    }

    @Test
    fun parsesParticipantGroupUpdatesCleanly() {
        val base = Ts3Participant(id = 1, channelId = 2, nickname = "Alice", isTalking = false, isInputMuted = false, isOutputMuted = false)
        val updated =
            base.withTeamSpeakUpdates(
                mapOf(
                    "client_servergroups" to "6, 9, 6, bad, 0, 12",
                    "client_channel_group_id" to "5",
                ),
            )
        assertEquals(listOf(6, 9, 12), updated.serverGroupIds)
        assertEquals(5, updated.channelGroupId)

        val cleared = updated.withTeamSpeakUpdates(mapOf("client_channel_group_id" to "0"))
        assertNull(cleared.channelGroupId)
        assertEquals(listOf(6, 9, 12), cleared.serverGroupIds)
    }

    @Test
    fun parsesClassicTeamSpeakRootSpacersOnly() {
        assertEquals(ChannelSpacer(ChannelSpacerStyle.CENTER, "Game Rooms"), ChannelSpacer.parse("[cspacer0]Game Rooms", parentId = 0))
        assertEquals(ChannelSpacer(ChannelSpacerStyle.REPEAT, "-="), ChannelSpacer.parse("[*spacer1]-=", parentId = 0))
        assertEquals(ChannelSpacer(ChannelSpacerStyle.RIGHT, "AFK Zone"), ChannelSpacer.parse("[rspacer] AFK Zone ", parentId = 0))
        assertEquals(ChannelSpacer(ChannelSpacerStyle.LEFT, ""), ChannelSpacer.parse("[spacer2]", parentId = 0))
        assertNull(ChannelSpacer.parse("[cspacer0]Sub", parentId = 4))
        assertNull(ChannelSpacer.parse("Regular Channel", parentId = 0))
    }

    @Test
    fun mapsClientInfoFieldsWithCountryAndDuration() {
        val details =
            mapOf(
                "client_nickname" to "monet",
                "client_version" to "3.6.2 [Build: 1695203293]",
                "client_platform" to "Windows",
                "client_country" to "cn",
                "connection_connected_time" to "3665000",
                "client_servergroups" to "6, 9",
                "client_channel_group_id" to "5",
                "client_talk_power" to "75",
            ).toClientDetails(42)

        assertEquals(42, details.clientId)
        assertEquals("monet", details.nickname)
        assertEquals("3.6.2 [Build: 1695203293]", details.version)
        assertEquals("Windows", details.platform)
        assertEquals("CN", details.country)
        assertEquals(3_665_000L, details.connectedTimeMs)
        assertEquals(listOf(6, 9), details.serverGroupIds)
        assertEquals(5, details.channelGroupId)
        assertEquals(75, details.talkPower)
    }
}
