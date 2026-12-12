package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ChannelInfoResult
import io.github.ts3mobile.protocol.ClientInfoResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.TalkPowerRequest
import io.github.ts3mobile.protocol.Ts3SessionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** Session-bound channel metadata and talk-power request helper kept separate from TeamSpeakService. */
internal class SessionChannelActions(
    private val state: StateFlow<TeamSpeakServiceState>,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : AutoCloseable {
    private val lock = Any()
    private var boundSession: Ts3SessionClient? = null

    fun attach(session: Ts3SessionClient) {
        synchronized(lock) { boundSession = session }
    }

    suspend fun loadChannelDetails(channelId: Int): ChannelInfoResult {
        if (channelId <= 0) return ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val session = synchronized(lock) { boundSession } ?: return ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val valid = { synchronized(lock) { boundSession === session } && state.value.status.phase == ConnectionPhase.CONNECTED }
        if (!valid()) return ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        var busyAttempts = 0
        while (true) {
            val result =
                try {
                    session.channelInfo(channelId, timeoutMs, valid)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    ChannelInfoResult(ControlOutcome(ControlStatus.UNKNOWN))
                }
            if (result.outcome.status == ControlStatus.BUSY && busyAttempts++ < MAX_BUSY_RETRIES && valid()) {
                delay(BUSY_RETRY_DELAY_MS)
            } else {
                return result
            }
        }
    }

    suspend fun loadClientDetails(clientId: Int): ClientInfoResult {
        if (clientId <= 0) return ClientInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val session = synchronized(lock) { boundSession } ?: return ClientInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val valid = { synchronized(lock) { boundSession === session } && state.value.status.phase == ConnectionPhase.CONNECTED }
        if (!valid()) return ClientInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        var busyAttempts = 0
        while (true) {
            val result =
                try {
                    session.clientInfo(clientId, timeoutMs, valid)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    ClientInfoResult(ControlOutcome(ControlStatus.UNKNOWN))
                }
            if (result.outcome.status == ControlStatus.BUSY && busyAttempts++ < MAX_BUSY_RETRIES && valid()) {
                delay(BUSY_RETRY_DELAY_MS)
            } else {
                return result
            }
        }
    }

    suspend fun setTalkPowerRequest(
        requested: Boolean,
        message: String,
    ): ControlOutcome {
        val request = TalkPowerRequest(requested = requested, message = if (requested) message.trim() else "")
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val session = synchronized(lock) { boundSession } ?: return ControlOutcome(ControlStatus.NOT_SENT)
        val valid = { synchronized(lock) { boundSession === session } && state.value.status.phase == ConnectionPhase.CONNECTED }
        if (!valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        var busyAttempts = 0
        while (true) {
            val outcome =
                try {
                    session.updateTalkPowerRequest(request, timeoutMs, valid)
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
