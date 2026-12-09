package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFeedbackObserverTest {
    @Test
    fun emitsPttSafetyMuteConnectSwitchReconnectAndSameChannelMemberTransitions() {
        var nowMs = 10_000L
        val observer = SessionFeedbackObserver(clockMs = { nowMs })
        val initial = TeamSpeakServiceState(microphoneMode = MicrophoneMode.PUSH_TO_TALK)
        assertTrue(observer.observe(initial).isEmpty())

        // PTT start & stop
        val transmitting = initial.copy(isTransmitting = true, transmissionMode = MicrophoneMode.PUSH_TO_TALK)
        assertEquals(listOf(FeedbackEvent.PTT_START), observer.observe(transmitting))
        val released = transmitting.copy(isTransmitting = false, transmissionMode = null)
        assertEquals(listOf(FeedbackEvent.PTT_STOP), observer.observe(released))

        // Safety mute latch
        val safetyMuted = released.copy(audioRouting = AudioRoutingState(safetyMuted = true))
        assertEquals(listOf(FeedbackEvent.SAFETY_MUTE), observer.observe(safetyMuted))

        // Connected initial channel snapshot emits CONNECTED without false peer join events
        val me = peer(id = 1, channelId = 10)
        val alice = peer(id = 2, channelId = 10)
        val connected =
            safetyMuted.copy(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = SessionSnapshot(participants = listOf(me, alice), ownClientId = 1),
            )
        assertEquals(listOf(FeedbackEvent.CONNECTED), observer.observe(connected))

        // Bob joins same channel
        val bob = peer(id = 3, channelId = 10)
        val withBob = connected.copy(snapshot = SessionSnapshot(participants = listOf(me, alice, bob), ownClientId = 1))
        assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_JOIN), observer.observe(withBob))

        // Alice leaves channel (independent cooldown from join)
        val withoutAlice = withBob.copy(snapshot = SessionSnapshot(participants = listOf(me, bob), ownClientId = 1))
        assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_LEAVE), observer.observe(withoutAlice))

        // Switch channel emits CHANNEL_SWITCHED without false join events for existing peers in new channel
        val meInRoom2 = peer(id = 1, channelId = 20)
        val charlie = peer(id = 4, channelId = 20)
        val switched = withoutAlice.copy(snapshot = SessionSnapshot(participants = listOf(meInRoom2, charlie), ownClientId = 1))
        assertEquals(listOf(FeedbackEvent.CHANNEL_SWITCHED), observer.observe(switched))

        // Drop to reconnecting and restore (RECONNECT_RESTORED, not CONNECTED)
        val reconnecting = switched.copy(status = ConnectionStatus(ConnectionPhase.RECONNECTING))
        assertEquals(listOf(FeedbackEvent.RECONNECT_LOST), observer.observe(reconnecting))
        val restored = reconnecting.copy(status = ConnectionStatus(ConnectionPhase.CONNECTED))
        assertEquals(listOf(FeedbackEvent.RECONNECT_RESTORED), observer.observe(restored))
    }

    @Test
    fun debouncesRapidMemberJoinBurstsWithinCooldownWindow() {
        var nowMs = 5_000L
        val observer = SessionFeedbackObserver(clockMs = { nowMs })
        val me = peer(id = 1, channelId = 10)
        val base =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = SessionSnapshot(participants = listOf(me), ownClientId = 1),
            )
        observer.observe(base)

        val join1 = base.copy(snapshot = SessionSnapshot(participants = listOf(me, peer(2, 10)), ownClientId = 1))
        assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_JOIN), observer.observe(join1))

        nowMs += 400L
        val join2 = base.copy(snapshot = SessionSnapshot(participants = listOf(me, peer(2, 10), peer(3, 10)), ownClientId = 1))
        assertTrue(observer.observe(join2).isEmpty())

        nowMs += SessionFeedbackObserver.MEMBER_CUE_COOLDOWN_MS
        val join3 =
            base.copy(snapshot = SessionSnapshot(participants = listOf(me, peer(2, 10), peer(3, 10), peer(4, 10)), ownClientId = 1))
        assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_JOIN), observer.observe(join3))
    }

    @Test
    fun pttCuesFollowTheTransmittedModeInsteadOfTheMainScreenPreference() {
        val observer = SessionFeedbackObserver()
        val idle = TeamSpeakServiceState(microphoneMode = MicrophoneMode.OFF)
        observer.observe(idle)

        val floatingHold = idle.copy(isTransmitting = true, transmissionMode = MicrophoneMode.PUSH_TO_TALK)
        assertEquals(listOf(FeedbackEvent.PTT_START), observer.observe(floatingHold))
        assertEquals(listOf(FeedbackEvent.PTT_STOP), observer.observe(idle))

        val mainScreenHold = idle.copy(microphoneMode = MicrophoneMode.PUSH_TO_TALK)
        observer.observe(mainScreenHold)
        for (mode in listOf(MicrophoneMode.CONTINUOUS, MicrophoneMode.VOLUME_GATE)) {
            val floatingVoice = mainScreenHold.copy(isTransmitting = true, transmissionMode = mode)
            assertTrue(observer.observe(floatingVoice).isEmpty())
            assertTrue(observer.observe(mainScreenHold).isEmpty())
        }
    }

    @Test
    fun terminalLossCueDistinguishesServerFailureFromManualExit() {
        val connected = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED))
        val observer = SessionFeedbackObserver()
        observer.observe(connected)
        val dropped = ConnectionStatus(ConnectionPhase.DISCONNECTED, detail = "fixture transport closed")
        assertEquals(listOf(FeedbackEvent.RECONNECT_LOST), observer.observe(connected.copy(status = dropped)))
        observer.observe(connected)
        val error = ConnectionStatus(ConnectionPhase.ERROR)
        assertEquals(listOf(FeedbackEvent.RECONNECT_LOST), observer.observe(connected.copy(status = error)))
        observer.observe(connected)
        assertTrue(observer.observe(connected.copy(status = ConnectionStatus(ConnectionPhase.DISCONNECTING))).isEmpty())
        assertTrue(observer.observe(TeamSpeakServiceState()).isEmpty())
    }

    @Test
    fun liveCueRelevanceInvalidatesStalePttAndPreviousChannelMemberCues() {
        val transmittingPtt =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                isTransmitting = true,
                transmissionMode = MicrophoneMode.PUSH_TO_TALK,
                snapshot = SessionSnapshot(participants = listOf(peer(1, 10)), ownClientId = 1),
            )
        val releasedPtt = transmittingPtt.copy(isTransmitting = false, transmissionMode = null)
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.PTT_START, transmittingPtt, transmittingPtt))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.PTT_START, transmittingPtt, releasedPtt))
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.PTT_STOP, releasedPtt, releasedPtt))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.PTT_STOP, releasedPtt, transmittingPtt))

        val channelB = transmittingPtt.copy(snapshot = SessionSnapshot(participants = listOf(peer(1, 20)), ownClientId = 1))
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_MEMBER_JOIN, transmittingPtt, transmittingPtt))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_MEMBER_JOIN, transmittingPtt, channelB))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_MEMBER_LEAVE, transmittingPtt, channelB))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_SWITCHED, transmittingPtt, channelB))
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_SWITCHED, channelB, channelB))
    }

    @Test
    fun manualServerSwitchRemainsANewConnectionWhenConnectingIsConflated() {
        val connection = BookmarkConnection("first", "ts3.example.invalid", 9987, "Fixture")
        val original =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = SessionSnapshot(participants = listOf(peer(1, 10), peer(2, 10)), ownClientId = 1),
                bookmarkConnection = connection,
            )
        val replacementConnection = connection.copy(token = "second")
        for (priorPhase in listOf(ConnectionPhase.CONNECTED, ConnectionPhase.RECONNECTING)) {
            for (nextChannelId in listOf(10, 20)) {
                val observer = SessionFeedbackObserver(clockMs = { 1_000L })
                observer.observe(original)
                val arrived = original.copy(snapshot = original.snapshot.copy(participants = listOf(peer(1, 10), peer(2, 10), peer(4, 10))))
                assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_JOIN), observer.observe(arrived))
                observer.observe(arrived.withStatus(ConnectionStatus(priorPhase)))

                val replacement =
                    original.copy(
                        snapshot = SessionSnapshot(participants = listOf(peer(1, nextChannelId), peer(3, nextChannelId)), ownClientId = 1),
                        bookmarkConnection = replacementConnection,
                    )
                assertEquals(listOf(FeedbackEvent.CONNECTED), observer.observe(replacement))
                val next =
                    replacement.copy(
                        snapshot = replacement.snapshot.copy(participants = listOf(peer(1, nextChannelId), peer(4, nextChannelId))),
                    )
                assertEquals(listOf(FeedbackEvent.CHANNEL_MEMBER_JOIN, FeedbackEvent.CHANNEL_MEMBER_LEAVE), observer.observe(next))
            }
        }
    }

    @Test
    fun previousSessionCuesAreInvalidEvenWhenTheNewServerReusesTheChannelId() {
        val connection = BookmarkConnection("first", "ts3.example.invalid", 9987, "Fixture")
        val connected =
            TeamSpeakServiceState(
                status = ConnectionStatus(ConnectionPhase.CONNECTED),
                snapshot = SessionSnapshot(participants = listOf(peer(1, 10)), ownClientId = 1),
                bookmarkConnection = connection,
            )
        val reconnecting = connected.withStatus(ConnectionStatus(ConnectionPhase.RECONNECTING))
        val replacement = connected.copy(bookmarkConnection = connection.copy(token = "second"))
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.POKE_RECEIVED, connected, connected))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.POKE_RECEIVED, connected, reconnecting))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.POKE_RECEIVED, connected, replacement))
        assertFalse(isLiveCueStillRelevant(FeedbackEvent.CHANNEL_MEMBER_JOIN, connected, replacement))
        assertTrue(isLiveCueStillRelevant(FeedbackEvent.RECONNECT_LOST, reconnecting, reconnecting))
    }

    private fun peer(
        id: Int,
        channelId: Int,
    ) = Ts3Participant(
        id = id,
        channelId = channelId,
        nickname = "User$id",
        isTalking = false,
        isInputMuted = false,
        isOutputMuted = false,
    )
}
