package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.event.ChannelCreateEvent
import com.github.manevolent.ts3j.event.ChannelDeletedEvent
import com.github.manevolent.ts3j.event.ChannelEditedEvent
import com.github.manevolent.ts3j.event.ChannelListEvent
import com.github.manevolent.ts3j.event.ChannelMovedEvent
import com.github.manevolent.ts3j.event.ClientJoinEvent
import com.github.manevolent.ts3j.event.ClientLeaveEvent
import com.github.manevolent.ts3j.event.ClientMovedEvent
import com.github.manevolent.ts3j.event.ClientPokeEvent
import com.github.manevolent.ts3j.event.ClientUpdatedEvent
import com.github.manevolent.ts3j.event.DisconnectedEvent
import com.github.manevolent.ts3j.event.ServerEditedEvent
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.event.TextMessageEvent

/**
 * Adapts ts3j server events into snapshot mutations, gated by the session
 * generation so a stale adapter cannot write into a replacement session's
 * store. The disconnect path is delegated to [onDisconnected] because the
 * session client owns the socket and listener lifecycle. Extracted from
 * Ts3jSessionClient so event mapping is reviewable in isolation.
 */
internal class Ts3jEventAdapter(
    private val token: Long,
    private val generation: SessionGenerationGate,
    private val snapshotStore: SessionSnapshotStore,
    private val client: Ts3jClientSocket,
    private val isCurrentSocket: () -> Boolean = { true },
    private val publishSnapshot: () -> Unit,
    private val handleDisconnected: (DisconnectedEvent) -> Unit,
    private val onText: (Ts3TextEvent) -> Unit = {},
    private val onPoke: (Ts3PokeEvent) -> Unit = {},
    private val publishBulkSnapshot: () -> Unit = publishSnapshot,
    private val onOwnChannelMoved: (Int) -> Unit = {},
) : TS3Listener {
    override fun onClientPoke(event: ClientPokeEvent) {
        if (generation.withCurrent(token) { isCurrentSocket() } == true) onPoke(event.map.toPokeEvent())
    }

    override fun onTextMessage(event: TextMessageEvent) {
        if (generation.withCurrent(token) { isCurrentSocket() } == true) onText(event.map.toTextEvent())
    }

    override fun onDisconnected(event: DisconnectedEvent) = handleDisconnected(event)

    override fun onServerEdit(event: ServerEditedEvent) {
        if ("virtualserver_icon_id" in event.map || "virtualserver_welcomemessage" in event.map) {
            publishSnapshotWhenConnected()
        }
    }

    override fun onChannelList(event: ChannelListEvent) {
        applySnapshotMutation {
            snapshotStore.putChannel(event.map.toTs3Channel(event.channelId))
        }?.let { publishSnapshotWhenConnected(bulk = true) }
    }

    override fun onClientJoin(event: ClientJoinEvent) {
        if (event.clientType == REGULAR_CLIENT_TYPE) {
            val bulk =
                applySnapshotMutation {
                    val previous = snapshotStore.participant(event.clientId)
                    val ownChannel = snapshotStore.participant(client.clientId)?.channelId
                    snapshotStore.putParticipant(event.toParticipant())
                    previous == null && ownChannel != null && event.clientId != client.clientId &&
                        event.clientTargetId != ownChannel && snapshotStore.participantCount() >= BULK_PARTICIPANT_THRESHOLD
                } ?: return
            publishSnapshotWhenConnected(bulk)
        }
    }

    override fun onClientLeave(event: ClientLeaveEvent) {
        applySnapshotMutation {
            snapshotStore.removeParticipant(event.clientId)
        }?.let { publishSnapshotWhenConnected() }
    }

    override fun onClientMoved(event: ClientMovedEvent) {
        val ownTarget =
            applySnapshotMutation {
                val previous = snapshotStore.participant(event.clientId)?.channelId
                snapshotStore.updateParticipant(event.clientId) { it.copy(channelId = event.targetChannelId) }
                if (event.clientId == client.clientId && previous != null && previous > 0 && previous != event.targetChannelId) {
                    event.targetChannelId
                } else {
                    NO_OWN_MOVE
                }
            } ?: return
        if (ownTarget != NO_OWN_MOVE) {
            onOwnChannelMoved(ownTarget)
        }
        publishSnapshotWhenConnected()
    }

    override fun onClientChanged(event: ClientUpdatedEvent) {
        applySnapshotMutation {
            snapshotStore.updateParticipant(event.clientId) { it.withTeamSpeakUpdates(event.map) }
        }?.let { publishSnapshotWhenConnected() }
    }

    override fun onChannelCreate(event: ChannelCreateEvent) {
        applySnapshotMutation {
            snapshotStore.putChannel(event.map.toTs3Channel(event.channelId))
        }?.let { publishSnapshotWhenConnected() }
    }

    override fun onChannelDeleted(event: ChannelDeletedEvent) {
        applySnapshotMutation {
            snapshotStore.removeChannel(event.channelId)
        }?.let { publishSnapshotWhenConnected() }
    }

    override fun onChannelEdit(event: ChannelEditedEvent) {
        applySnapshotMutation {
            snapshotStore.updateChannel(event.channelId) { it.withTeamSpeakUpdates(event.map) }
        }?.let { publishSnapshotWhenConnected() }
    }

    override fun onChannelMoved(event: ChannelMovedEvent) {
        applySnapshotMutation {
            snapshotStore.updateChannel(event.channelId) {
                it.copy(parentId = event.channelParentId, orderAfterId = event.channelOrder)
            }
        }?.let { publishSnapshotWhenConnected() }
    }

    private fun publishSnapshotWhenConnected(bulk: Boolean = false) {
        if (generation.withCurrent(token) { isCurrentSocket() && client.isConnected } != true) return
        if (bulk) publishBulkSnapshot() else publishSnapshot()
    }

    private fun <T> applySnapshotMutation(mutation: () -> T): T? =
        generation.withCurrent(token) {
            if (!isCurrentSocket()) return@withCurrent null
            mutation()
        }

    private fun ClientJoinEvent.toParticipant() =
        Ts3Participant(
            id = clientId,
            channelId = clientTargetId,
            nickname = clientNickname,
            isTalking = isClientTalking,
            isInputMuted = isClientInputMuted,
            isOutputMuted = isClientOutputMuted,
            uniqueIdentifier = uniqueClientIdentifier,
            isAway = map["client_away"] == "1",
            awayMessage = map["client_away_message"].orEmpty().boundedText(256),
            avatar = map.toAvatar(uniqueClientIdentifier),
            isPrioritySpeaker = map["client_is_priority_speaker"] == "1",
            talkPower = map["client_talk_power"]?.toIntOrNull() ?: 0,
            isTalker = map["client_is_talker"] == "1",
            talkRequest = (map["client_talk_request"]?.toLongOrNull() ?: 0L) > 0L,
            talkRequestMessage = map["client_talk_request_msg"].orEmpty().boundedText(256),
            serverGroupIds = map["client_servergroups"].parseGroupIdList(),
            channelGroupId = map["client_channel_group_id"]?.toIntOrNull()?.takeIf { it > 0 },
        )

    private companion object {
        const val REGULAR_CLIENT_TYPE = 0
        const val BULK_PARTICIPANT_THRESHOLD = 32
        const val NO_OWN_MOVE = Int.MIN_VALUE
    }
}
