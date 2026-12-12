package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.CreateChannelRequest
import io.github.ts3mobile.protocol.KickClientRequest
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.TalkerGrantRequest
import io.github.ts3mobile.protocol.Ts3Participant
import io.github.ts3mobile.protocol.Ts3SessionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** Session-bound lightweight moderation commands kept separate from TeamSpeakService. */
internal class SessionModerationActions(
    private val state: StateFlow<TeamSpeakServiceState>,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : AutoCloseable {
    private val lock = Any()
    private var boundSession: Ts3SessionClient? = null

    fun attach(session: Ts3SessionClient) {
        synchronized(lock) { boundSession = session }
    }

    suspend fun moveClient(
        request: MoveClientRequest,
        current: () -> Boolean = { true },
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        return runBounded(current) { session, valid -> session.moveClient(request, timeoutMs, valid) }
    }

    suspend fun setClientTalker(
        request: TalkerGrantRequest,
        current: () -> Boolean = { true },
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        return runBounded(current) { session, valid -> session.setClientTalker(request, timeoutMs, valid) }
    }

    suspend fun kickClient(
        request: KickClientRequest,
        current: () -> Boolean = { true },
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        return runBounded(current) { session, valid -> session.kickClient(request, timeoutMs, valid) }
    }

    suspend fun createTemporaryChannel(
        request: CreateChannelRequest,
        current: () -> Boolean = { true },
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        return runBounded(current) { session, valid -> session.createTemporaryChannel(request, timeoutMs, valid) }
    }

    private suspend fun runBounded(
        current: () -> Boolean,
        action: suspend (Ts3SessionClient, () -> Boolean) -> ControlOutcome,
    ): ControlOutcome {
        val session = synchronized(lock) { boundSession } ?: return ControlOutcome(ControlStatus.NOT_SENT)
        val valid = {
            synchronized(lock) { boundSession === session } &&
                state.value.status.phase == ConnectionPhase.CONNECTED && current()
        }
        var busyAttempts = 0
        while (true) {
            if (!valid()) return ControlOutcome(ControlStatus.NOT_SENT)
            val outcome =
                try {
                    action(session, valid)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    ControlOutcome(ControlStatus.UNKNOWN)
                }
            if (outcome.status == ControlStatus.BUSY && busyAttempts++ < MAX_BUSY_RETRIES && valid()) {
                delay(BUSY_RETRY_DELAY_MS)
            } else {
                return outcome
            }
        }
    }

    override fun close() {
        synchronized(lock) { boundSession = null }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 4_000L
        const val MAX_BUSY_RETRIES = 3
        const val BUSY_RETRY_DELAY_MS = 200L
    }
}

internal fun Ts3Participant.matchesModerationTarget(expected: Ts3Participant): Boolean =
    uniqueIdentifier.isNotBlank() && matchesSessionMember(expected)

internal fun Ts3Participant.matchesSessionMember(expected: Ts3Participant): Boolean =
    id == expected.id && uniqueIdentifier == expected.uniqueIdentifier
