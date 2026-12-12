package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ts3jModerationModelsTest {
    @Test
    fun moveClientRequestValidatesIdsAndRedactsPassword() {
        val valid = MoveClientRequest(clientId = 7, targetChannelId = 3, channelPassword = "secret")
        assertTrue(valid.valid())
        assertFalse(valid.toString().contains("secret"))
        assertFalse(MoveClientRequest(clientId = 0, targetChannelId = 3).valid())
        assertFalse(MoveClientRequest(clientId = 7, targetChannelId = 0).valid())
    }

    @Test
    fun talkerGrantRequestValidatesClientId() {
        assertTrue(TalkerGrantRequest(clientId = 5, grant = true).valid())
        assertFalse(TalkerGrantRequest(clientId = -1, grant = false).valid())
    }

    @Test
    fun kickClientRequestValidatesReasonLengthAndRedactsReason() {
        val channelKick = KickClientRequest(clientId = 9, scope = KickScope.CHANNEL, reason = "AFK")
        assertEquals(4, channelKick.scope.wireReasonId)
        assertEquals(5, KickScope.SERVER.wireReasonId)
        assertTrue(channelKick.valid())
        assertFalse(channelKick.toString().contains("AFK"))
        assertFalse(
            KickClientRequest(
                clientId = 9,
                scope = KickScope.SERVER,
                reason = "x".repeat(KickClientRequest.MAX_REASON_BYTES + 1),
            ).valid(),
        )
    }

    @Test
    fun createChannelRequestNormalizesAndEnforcesBounds() {
        val req =
            CreateChannelRequest(
                name = "  Raid Room  ",
                parentChannelId = 12,
                password = "pw",
                topic = "  boss run  ",
                neededTalkPower = 50,
            )
        assertTrue(req.valid())
        assertEquals("Raid Room", req.normalized().name)
        assertEquals("boss run", req.normalized().topic)
        assertFalse(req.toString().contains("pw"))
        assertFalse(CreateChannelRequest(name = "   ").valid())
        assertFalse(CreateChannelRequest(name = "a".repeat(CreateChannelRequest.MAX_NAME_CHARS + 1)).valid())
        assertFalse(CreateChannelRequest(name = "Room", parentChannelId = -1).valid())
        assertFalse(CreateChannelRequest(name = "Room", neededTalkPower = -5).valid())
    }
}
