package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.VoiceFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tracks recently active remote voice speakers from incoming UDP voice frames
 * and notifies observers only when the active speaker set changes.
 */
internal class SessionSpeakerActivity(
    private val scope: CoroutineScope,
    private val clockMs: () -> Long,
    private val holdMillis: Long = DEFAULT_HOLD_MILLIS,
    private val onActiveSpeakersChanged: (Set<Int>) -> Unit,
) {
    private val lock = Any()
    private val lastHeardAt = mutableMapOf<Int, Long>()
    private var publishedSpeakers: Set<Int> = emptySet()
    private var expiryJob: Job? = null

    fun record(frame: VoiceFrame) {
        if (frame.isWhisper || frame.encodedData.isEmpty()) return
        val changedSet =
            synchronized(lock) {
                val now = clockMs()
                lastHeardAt[frame.clientId] = now
                pruneExpiredLocked(now)
                ensureExpiryScheduledLocked(now)
                publishDeltaLocked()
            }
        if (changedSet != null) onActiveSpeakersChanged(changedSet)
    }

    fun retainOnly(validClientIds: Set<Int>) {
        val changedSet =
            synchronized(lock) {
                if (lastHeardAt.isEmpty()) return
                lastHeardAt.keys.retainAll(validClientIds)
                if (lastHeardAt.isEmpty()) {
                    expiryJob?.cancel()
                    expiryJob = null
                }
                publishDeltaLocked()
            }
        if (changedSet != null) onActiveSpeakersChanged(changedSet)
    }

    fun clear() {
        val changedSet =
            synchronized(lock) {
                expiryJob?.cancel()
                expiryJob = null
                lastHeardAt.clear()
                publishDeltaLocked()
            }
        if (changedSet != null) onActiveSpeakersChanged(changedSet)
    }

    private fun pruneExpiredLocked(now: Long) {
        lastHeardAt.values.removeAll { now - it >= holdMillis }
    }

    private fun publishDeltaLocked(): Set<Int>? {
        val current = lastHeardAt.keys.toSet()
        if (current == publishedSpeakers) return null
        publishedSpeakers = current
        return current
    }

    private fun ensureExpiryScheduledLocked(now: Long) {
        if (expiryJob?.isActive == true || lastHeardAt.isEmpty()) return
        expiryJob =
            scope.launch {
                while (true) {
                    val waitMs =
                        synchronized(lock) {
                            val currentNow = clockMs()
                            pruneExpiredLocked(currentNow)
                            val earliest = lastHeardAt.values.minOrNull()
                            if (earliest == null) {
                                expiryJob = null
                                -1L
                            } else {
                                (holdMillis - (currentNow - earliest)).coerceAtLeast(1L)
                            }
                        }
                    if (waitMs < 0L) {
                        val cleared = synchronized(lock) { publishDeltaLocked() }
                        if (cleared != null) onActiveSpeakersChanged(cleared)
                        return@launch
                    }
                    delay(waitMs)
                    val updated =
                        synchronized(lock) {
                            val afterDelay = clockMs()
                            pruneExpiredLocked(afterDelay)
                            val delta = publishDeltaLocked()
                            if (lastHeardAt.isEmpty()) expiryJob = null
                            delta to lastHeardAt.isEmpty()
                        }
                    updated.first?.let(onActiveSpeakersChanged)
                    if (updated.second) return@launch
                }
            }
    }

    private companion object {
        const val DEFAULT_HOLD_MILLIS = 650L
    }
}
