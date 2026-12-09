package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.audio.opus.EarconTone
import io.github.ts3mobile.protocol.ConnectionFailureCategory
import io.github.ts3mobile.protocol.ConnectionPhase

/**
 * Pure state-transition detector that translates immutable [TeamSpeakServiceState] updates into
 * discrete [FeedbackEvent] cues without false positives on initial channel entry or self-updates.
 */
internal class SessionFeedbackObserver(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var previous: TeamSpeakServiceState? = null
    private var previousChannelId: Int? = null
    private var previousChannelPeers: Set<Int> = emptySet()
    private var lastJoinCueMs = Long.MIN_VALUE
    private var lastLeaveCueMs = Long.MIN_VALUE

    fun observe(current: TeamSpeakServiceState): List<FeedbackEvent> {
        val prior = previous
        previous = current
        if (prior == null) {
            updateChannelBaseline(current)
            return emptyList()
        }
        val events = mutableListOf<FeedbackEvent>()
        val newConnection = current.bookmarkConnection?.let { it.token != prior.bookmarkConnection?.token } == true
        val wasTransmitting = prior.isTransmitting && !newConnection

        if (!wasTransmitting && current.isTransmitting && current.transmissionMode == MicrophoneMode.PUSH_TO_TALK) {
            events += FeedbackEvent.PTT_START
        } else if (wasTransmitting && !current.isTransmitting && prior.transmissionMode == MicrophoneMode.PUSH_TO_TALK) {
            events += FeedbackEvent.PTT_STOP
        }

        // Bluetooth safety-mute latch
        if (!prior.audioRouting.safetyMuted && current.audioRouting.safetyMuted) {
            events += FeedbackEvent.SAFETY_MUTE
        }

        if (newConnection) {
            lastJoinCueMs = Long.MIN_VALUE
            lastLeaveCueMs = Long.MIN_VALUE
            updateChannelBaseline(current)
            if (current.status.phase == ConnectionPhase.CONNECTED) events += FeedbackEvent.CONNECTED
            return events
        }

        // Connect / reconnect lost / restored transitions
        val failed =
            current.status.phase == ConnectionPhase.ERROR ||
                current.status.phase == ConnectionPhase.DISCONNECTED &&
                (
                    current.status.category != ConnectionFailureCategory.UNCLASSIFIED ||
                        current.status.detail != null || current.status.retryable
                )
        if (prior.status.phase == ConnectionPhase.CONNECTED && (current.status.phase == ConnectionPhase.RECONNECTING || failed)) {
            events += FeedbackEvent.RECONNECT_LOST
        } else if (prior.status.phase == ConnectionPhase.RECONNECTING && current.status.phase == ConnectionPhase.CONNECTED) {
            events += FeedbackEvent.RECONNECT_RESTORED
        } else if (prior.status.phase != ConnectionPhase.CONNECTED && current.status.phase == ConnectionPhase.CONNECTED) {
            events += FeedbackEvent.CONNECTED
        }

        // Channel switches and current-channel peer joins & leaves
        val channelId = current.snapshot.currentChannelId
        val ownId = current.snapshot.ownClientId
        if (current.status.phase == ConnectionPhase.CONNECTED && channelId != null) {
            val currentPeers =
                current.snapshot.participants
                    .asSequence()
                    .filter { it.channelId == channelId && it.id != ownId }
                    .map { it.id }
                    .toSet()
            if (prior.status.phase == ConnectionPhase.CONNECTED) {
                if (previousChannelId != null && previousChannelId != channelId) {
                    events += FeedbackEvent.CHANNEL_SWITCHED
                } else if (previousChannelId == channelId) {
                    val now = clockMs()
                    if ((currentPeers - previousChannelPeers).isNotEmpty() && allowMemberCue(lastJoinCueMs, now)) {
                        lastJoinCueMs = now
                        events += FeedbackEvent.CHANNEL_MEMBER_JOIN
                    }
                    if ((previousChannelPeers - currentPeers).isNotEmpty() && allowMemberCue(lastLeaveCueMs, now)) {
                        lastLeaveCueMs = now
                        events += FeedbackEvent.CHANNEL_MEMBER_LEAVE
                    }
                }
            }
            previousChannelId = channelId
            previousChannelPeers = currentPeers
        } else {
            previousChannelId = null
            previousChannelPeers = emptySet()
        }
        return events
    }

    private fun allowMemberCue(
        lastEmittedMs: Long,
        nowMs: Long,
    ): Boolean = lastEmittedMs == Long.MIN_VALUE || nowMs - lastEmittedMs >= MEMBER_CUE_COOLDOWN_MS

    private fun updateChannelBaseline(state: TeamSpeakServiceState) {
        val channelId = state.snapshot.currentChannelId
        val ownId = state.snapshot.ownClientId
        if (state.status.phase == ConnectionPhase.CONNECTED && channelId != null) {
            previousChannelId = channelId
            previousChannelPeers =
                state.snapshot.participants
                    .asSequence()
                    .filter { it.channelId == channelId && it.id != ownId }
                    .map { it.id }
                    .toSet()
        } else {
            previousChannelId = null
            previousChannelPeers = emptySet()
        }
    }

    internal companion object {
        const val MEMBER_CUE_COOLDOWN_MS = 1_500L
    }
}

internal fun FeedbackEvent.toEarconTone(): EarconTone =
    when (this) {
        FeedbackEvent.PTT_START -> EarconTone.PTT_START
        FeedbackEvent.PTT_STOP -> EarconTone.PTT_STOP
        FeedbackEvent.SAFETY_MUTE -> EarconTone.SAFETY_MUTE
        FeedbackEvent.CONNECTED -> EarconTone.CONNECTED
        FeedbackEvent.RECONNECT_LOST -> EarconTone.RECONNECT_LOST
        FeedbackEvent.RECONNECT_RESTORED -> EarconTone.RECONNECT_RESTORED
        FeedbackEvent.CHANNEL_SWITCHED -> EarconTone.CHANNEL_SWITCHED
        FeedbackEvent.CHANNEL_MEMBER_JOIN -> EarconTone.CHANNEL_JOIN
        FeedbackEvent.CHANNEL_MEMBER_LEAVE -> EarconTone.CHANNEL_LEAVE
        FeedbackEvent.POKE_RECEIVED -> EarconTone.POKE_RECEIVED
    }
