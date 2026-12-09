package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParticipantAudioControllerTest {
    @Test
    fun setVolumeAndMuteUpdateStateAndPushGainsForActiveSnapshot() {
        val snapshot =
            SessionSnapshot(
                participants =
                    listOf(
                        participant(id = 7, nickname = "Alice", uid = "uid-alice"),
                        participant(id = 8, nickname = "Bob", uid = ""),
                    ),
            )
        val state = MutableStateFlow(TeamSpeakServiceState(snapshot = snapshot))
        val pushed = mutableListOf<Map<Int, Float>>()
        val controller = ParticipantAudioController(state, pushed::add)

        assertTrue(controller.setVolume("uid-alice", 150))
        assertEquals(150, state.value.participantAudioSettings["uid-alice"]?.volumePercent)
        assertEquals(1.5f, pushed.last()[7]!!, 0.0001f)
        assertEquals(1f, pushed.last()[8]!!, 0.0001f)

        assertTrue(controller.setMuted("uid-alice", true))
        assertEquals(0f, pushed.last()[7]!!, 0.0001f)

        assertTrue(controller.setMuted("uid-alice", false))
        assertTrue(controller.setVolume("uid-alice", 100))
        assertFalse("uid-alice" in state.value.participantAudioSettings)
        assertEquals(1f, pushed.last()[7]!!, 0.0001f)
    }

    @Test
    fun blankKeysAndNoOpMutationsAreIgnored() {
        val state = MutableStateFlow(TeamSpeakServiceState())
        var calls = 0
        val controller = ParticipantAudioController(state, { calls++ })

        assertFalse(controller.setVolume("   ", 80))
        assertFalse(controller.setMuted("", true))
        assertFalse(controller.setVolume("uid-a", 100))
        assertEquals(0, calls)
    }

    @Test
    fun replaceAllAndResetAllNormalizeValuesAndPushUpdatedGains() {
        val snapshot = SessionSnapshot(participants = listOf(participant(id = 3, nickname = "Peer", uid = "uid-peer")))
        val state = MutableStateFlow(TeamSpeakServiceState(snapshot = snapshot))
        var latestGains: Map<Int, Float> = emptyMap()
        val controller = ParticipantAudioController(state, { latestGains = it })

        controller.replaceAll(
            mapOf(
                "uid-peer" to ParticipantAudioSettings(volumePercent = 250, muted = false),
                "uid-default" to ParticipantAudioSettings(volumePercent = 100, muted = false),
                "" to ParticipantAudioSettings(volumePercent = 50, muted = false),
            ),
        )
        assertEquals(
            mapOf("uid-peer" to ParticipantAudioSettings(volumePercent = 200, muted = false)),
            state.value.participantAudioSettings,
        )
        assertEquals(2f, latestGains[3]!!, 0.0001f)

        controller.resetAll()
        assertTrue(state.value.participantAudioSettings.isEmpty())
        assertEquals(1f, latestGains[3]!!, 0.0001f)
    }

    @Test
    fun mergeLoadedDoesNotOverwriteEarlierInSessionEdits() {
        val snapshot =
            SessionSnapshot(
                participants =
                    listOf(
                        participant(id = 1, nickname = "Edited", uid = "uid-edited"),
                        participant(id = 2, nickname = "Loaded", uid = "uid-loaded"),
                    ),
            )
        val state = MutableStateFlow(TeamSpeakServiceState(snapshot = snapshot))
        val persistedCalls = mutableListOf<Pair<String, ParticipantAudioSettings>>()
        val controller = ParticipantAudioController(state, {}, onPersistedChange = { k, v -> persistedCalls += k to v })

        controller.setVolume("uid-edited", 140)
        controller.mergeLoaded(
            mapOf(
                "uid-edited" to ParticipantAudioSettings(volumePercent = 50),
                "uid-loaded" to ParticipantAudioSettings(volumePercent = 75, muted = true),
            ),
        )

        assertEquals(140, state.value.participantAudioSettings["uid-edited"]?.volumePercent)
        assertEquals(ParticipantAudioSettings(volumePercent = 75, muted = true), state.value.participantAudioSettings["uid-loaded"])
        assertEquals(1, persistedCalls.size)
    }

    @Test
    fun concurrentEditsAndMergeLoadedRemainConsistent() {
        val state = MutableStateFlow(TeamSpeakServiceState())
        val controller = ParticipantAudioController(state, {})
        val workers =
            listOf(
                Thread {
                    repeat(200) { i ->
                        controller.setVolume("uid-$i", 120)
                    }
                },
                Thread {
                    repeat(50) { i ->
                        controller.mergeLoaded(
                            mapOf(
                                "uid-$i" to ParticipantAudioSettings(volumePercent = 50),
                                "uid-p-$i" to ParticipantAudioSettings(volumePercent = 70),
                            ),
                        )
                    }
                },
            )
        workers.forEach(Thread::start)
        workers.forEach(Thread::join)

        assertTrue(state.value.participantAudioSettings.size >= 200)
        assertEquals(120, state.value.participantAudioSettings["uid-199"]?.volumePercent)
        assertEquals(70, state.value.participantAudioSettings["uid-p-49"]?.volumePercent)
    }

    @Test
    fun onlyCurrentChannelPrioritySpeakersArePublished() {
        val state = MutableStateFlow(TeamSpeakServiceState())
        var ids = emptyList<Int>()
        val controller = ParticipantAudioController(state, {}, { ids = it.toList() })
        val members =
            listOf(
                participant(1, "Self", "own"),
                participant(32769, "Same channel", "local").copy(isPrioritySpeaker = true),
                participant(32770, "Other channel", "other").copy(channelId = 2, isPrioritySpeaker = true),
            )
        controller.applySnapshot(SessionSnapshot(participants = members, ownClientId = 1))
        assertEquals(listOf(32769), ids)
        controller.applySnapshot(SessionSnapshot(participants = members, ownClientId = 32770))
        assertEquals(listOf(32770), ids)
        controller.applySnapshot(SessionSnapshot.Empty)
        assertTrue(ids.isEmpty())
    }

    @Test
    fun nextManualSessionDiscardsTransientKeysAndEarlierEditProtection() {
        val state = MutableStateFlow(TeamSpeakServiceState())
        val controller = ParticipantAudioController(state, {})
        controller.setVolume("session:12", 50)
        controller.setVolume("uid-known", 180)
        controller.beginSession({ emptyMap() }) { state.value = TeamSpeakServiceState(participantAudioSettings = it) }
        controller.mergeLoaded(mapOf("uid-known" to ParticipantAudioSettings(140, true)))
        assertEquals(mapOf("uid-known" to ParticipantAudioSettings(140, true)), state.value.participantAudioSettings)
    }

    private fun participant(
        id: Int,
        nickname: String,
        uid: String,
    ) = Ts3Participant(
        id = id,
        channelId = 1,
        nickname = nickname,
        isTalking = false,
        isInputMuted = false,
        isOutputMuted = false,
        uniqueIdentifier = uid,
    )
}
