package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionSpeakerActivityTest {
    @Test
    fun recordsActiveSpeakersOncePerSetChangeAndExpiresAfterHold() =
        runTest {
            val published = mutableListOf<Set<Int>>()
            val activity =
                SessionSpeakerActivity(
                    scope = backgroundScope,
                    clockMs = { testScheduler.currentTime },
                    holdMillis = 600L,
                ) { published += it }

            activity.record(frame(clientId = 7, packetId = 1, bytes = byteArrayOf(1, 2)))
            activity.record(frame(clientId = 7, packetId = 2, bytes = byteArrayOf(3, 4)))
            activity.record(frame(clientId = 8, packetId = 3, bytes = byteArrayOf()))
            activity.record(frame(clientId = 9, packetId = 4, bytes = byteArrayOf(5), isWhisper = true))
            runCurrent()
            assertEquals(listOf(setOf(7)), published)

            advanceTimeBy(300L)
            runCurrent()
            activity.record(frame(clientId = 7, packetId = 5, bytes = byteArrayOf(6)))
            assertEquals(listOf(setOf(7)), published)

            advanceTimeBy(599L)
            runCurrent()
            assertEquals(listOf(setOf(7)), published)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(setOf(7), emptySet()), published)
        }

    @Test
    fun retainOnlyAndClearDropInactiveSpeakersImmediately() =
        runTest {
            val published = mutableListOf<Set<Int>>()
            val activity =
                SessionSpeakerActivity(
                    scope = backgroundScope,
                    clockMs = { testScheduler.currentTime },
                    holdMillis = 600L,
                ) { published += it }

            activity.record(frame(clientId = 1, packetId = 1, bytes = byteArrayOf(1)))
            activity.record(frame(clientId = 2, packetId = 2, bytes = byteArrayOf(2)))
            runCurrent()
            assertEquals(listOf(setOf(1), setOf(1, 2)), published)

            activity.retainOnly(setOf(2))
            assertEquals(setOf(2), published.last())

            activity.clear()
            assertEquals(emptySet<Int>(), published.last())
        }

    @Test
    fun isParticipantSpeakingCombinesProtocolFlagLiveVoiceAndOwnTransmission() {
        val self = participant(id = 1, nickname = "Me", isTalking = false)
        val peer = participant(id = 2, nickname = "Peer", isTalking = false)
        val flagged = participant(id = 3, nickname = "Flagged", isTalking = true)
        val base =
            TeamSpeakServiceState(
                snapshot = SessionSnapshot(ownClientId = 1, participants = listOf(self, peer, flagged)),
            )

        assertFalse(base.isParticipantSpeaking(self))
        assertFalse(base.isParticipantSpeaking(peer))
        assertTrue(base.isParticipantSpeaking(flagged))

        val speaking = base.copy(activeSpeakerIds = setOf(2), isTransmitting = true)
        assertTrue(speaking.isParticipantSpeaking(self))
        assertTrue(speaking.isParticipantSpeaking(peer))
        assertTrue(speaking.isParticipantSpeaking(flagged))
    }

    private fun frame(
        clientId: Int,
        packetId: Int,
        bytes: ByteArray,
        isWhisper: Boolean = false,
    ): VoiceFrame =
        VoiceFrame(
            clientId = clientId,
            packetId = packetId,
            codec = VoiceCodec.OPUS_VOICE,
            encodedData = bytes,
            isWhisper = isWhisper,
        )

    private fun participant(
        id: Int,
        nickname: String,
        isTalking: Boolean,
    ): Ts3Participant =
        Ts3Participant(
            id = id,
            channelId = 10,
            nickname = nickname,
            isTalking = isTalking,
            isInputMuted = false,
            isOutputMuted = false,
        )
}
