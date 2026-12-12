package io.github.ts3mobile.protocol

internal class SessionSnapshotStore {
    private val lock = Any()
    private val channels = linkedMapOf<Int, Ts3Channel>()
    private val channelLifetimes = mutableMapOf<Int, Long>()
    private val participants = linkedMapOf<Int, Ts3Participant>()
    private val channelRevisions = mutableMapOf<Int, Long>()
    private var nextChannelRevision = 0L
    private var nextChannelLifetime = 0L
    private var channelView: List<Ts3Channel>? = null
    private var participantView: List<Ts3Participant>? = null
    private val counts = mutableMapOf<Int, Int>()

    fun participant(id: Int): Ts3Participant? = synchronized(lock) { participants[id] }

    fun participantCount(): Int = synchronized(lock) { participants.size }

    fun clear() =
        synchronized(lock) {
            channels.clear()
            channelLifetimes.clear()
            participants.clear()
            channelRevisions.clear()
            counts.clear()
            channelView = null
            participantView = null
        }

    fun putChannel(channel: Ts3Channel) =
        synchronized(lock) {
            if (channels.put(channel.id, channel) != channel) channelView = null
            if (channel.id !in channelLifetimes) channelLifetimes[channel.id] = ++nextChannelLifetime
        }

    fun updateChannel(
        id: Int,
        transform: (Ts3Channel) -> Ts3Channel,
    ) = synchronized(lock) {
        channels[id]?.let { previous ->
            val updated = transform(previous)
            if (updated != previous) {
                channels[id] = updated
                channelView = null
            }
        }
    }

    fun removeChannel(id: Int) =
        synchronized(lock) {
            if (channels.remove(id) != null) channelView = null
            channelLifetimes.remove(id)
        }

    fun channelLifetime(id: Int): Long? = synchronized(lock) { channelLifetimes[id] }

    fun putParticipant(participant: Ts3Participant) =
        synchronized(lock) {
            putParticipantLocked(participant)
        }

    fun updateParticipant(
        id: Int,
        transform: (Ts3Participant) -> Ts3Participant,
    ) = synchronized(lock) {
        participants[id]?.let { putParticipantLocked(transform(it)) }
    }

    fun removeParticipant(id: Int) =
        synchronized(lock) {
            participants.remove(id)?.let { participant ->
                adjustCount(participant.channelId, -1)
                participantView = null
            }
            channelRevisions.remove(id)
        }

    fun channelRevision(
        clientId: Int,
        channelId: Int,
    ): Long? = synchronized(lock) { channelRevisions[clientId].takeIf { participants[clientId]?.channelId == channelId } }

    private fun putParticipantLocked(participant: Ts3Participant) {
        val previous = participants.put(participant.id, participant)
        if (previous == participant) return
        participantView = null
        if (previous?.channelId != participant.channelId) {
            previous?.let { adjustCount(it.channelId, -1) }
            adjustCount(participant.channelId, 1)
            channelRevisions[participant.id] = ++nextChannelRevision
        }
    }

    private fun adjustCount(
        channelId: Int,
        delta: Int,
    ) {
        val count = (counts[channelId] ?: 0) + delta
        if (count == 0) counts.remove(channelId) else counts[channelId] = count
        if (channelId in channels) channelView = null
    }

    fun snapshot(): SessionSnapshot =
        synchronized(lock) {
            val visibleChannels =
                channelView ?: channels.values.map { channel ->
                    val count = counts[channel.id] ?: 0
                    if (channel.clientCount == count) channel else channel.copy(clientCount = count)
                }.also { channelView = it }
            val visibleParticipants =
                participantView ?: participants.values.sortedBy { it.nickname.lowercase() }.also { participantView = it }
            SessionSnapshot(channels = visibleChannels, participants = visibleParticipants)
        }
}
