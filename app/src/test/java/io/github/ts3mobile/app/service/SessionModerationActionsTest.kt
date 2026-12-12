package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.moderationFeedbackRes
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.CreateChannelRequest
import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.KickClientRequest
import io.github.ts3mobile.protocol.KickScope
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.TalkerGrantRequest
import io.github.ts3mobile.protocol.Ts3ModerationErrors
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3SessionListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionModerationActionsTest {
    @Test
    fun rejectedMoveReportsWhyTheTargetChannelCouldNotBeJoined() {
        val success = R.string.moderation_moved_success
        assertEquals(R.string.moderation_error_channel_password, ControlOutcome(ControlStatus.REJECTED, 781).moderationFeedbackRes(success))
        assertEquals(R.string.moderation_error_channel_full, ControlOutcome(ControlStatus.REJECTED, 777).moderationFeedbackRes(success))
        assertEquals(R.string.moderation_error_channel_missing, ControlOutcome(ControlStatus.REJECTED, 768).moderationFeedbackRes(success))
    }

    @Test
    fun delegatesWhenConnectedAndRetriesBusyOnce() =
        runBlocking {
            val state = MutableStateFlow(TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED)))
            val actions = SessionModerationActions(state)
            var moveCalls = 0
            val fake =
                object : FakeModerationSession() {
                    override suspend fun moveClient(
                        request: MoveClientRequest,
                        timeoutMs: Long,
                        canSubmit: () -> Boolean,
                    ): ControlOutcome {
                        moveCalls++
                        return if (moveCalls == 1) ControlOutcome(ControlStatus.BUSY) else ControlOutcome(ControlStatus.ACCEPTED)
                    }

                    override suspend fun setClientTalker(
                        request: TalkerGrantRequest,
                        timeoutMs: Long,
                        canSubmit: () -> Boolean,
                    ): ControlOutcome = ControlOutcome(ControlStatus.ACCEPTED)

                    override suspend fun kickClient(
                        request: KickClientRequest,
                        timeoutMs: Long,
                        canSubmit: () -> Boolean,
                    ): ControlOutcome = ControlOutcome(ControlStatus.REJECTED, Ts3ModerationErrors.INSUFFICIENT_PERMISSIONS)

                    override suspend fun createTemporaryChannel(
                        request: CreateChannelRequest,
                        timeoutMs: Long,
                        canSubmit: () -> Boolean,
                    ): ControlOutcome = ControlOutcome(ControlStatus.ACCEPTED)
                }
            actions.attach(fake)

            assertEquals(ControlStatus.ACCEPTED, actions.moveClient(MoveClientRequest(2, 5)).status)
            assertEquals(2, moveCalls)
            assertEquals(ControlStatus.ACCEPTED, actions.setClientTalker(TalkerGrantRequest(2, true)).status)
            val kickOutcome = actions.kickClient(KickClientRequest(2, KickScope.CHANNEL, "test"))
            assertEquals(ControlStatus.REJECTED, kickOutcome.status)
            assertEquals(R.string.moderation_error_permission, kickOutcome.moderationFeedbackRes(R.string.moderation_kicked_success))
            assertEquals(ControlStatus.ACCEPTED, actions.createTemporaryChannel(CreateChannelRequest("Raid")).status)
        }

    @Test
    fun rejectsWhenDisconnectedOrInvalidRequest() =
        runBlocking {
            val state = MutableStateFlow(TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.DISCONNECTED)))
            val actions = SessionModerationActions(state)
            actions.attach(FakeModerationSession())

            assertEquals(ControlStatus.NOT_SENT, actions.moveClient(MoveClientRequest(2, 5)).status)
            assertEquals(ControlStatus.NOT_SENT, actions.kickClient(KickClientRequest(0, KickScope.SERVER)).status)
            assertEquals(ControlStatus.NOT_SENT, actions.createTemporaryChannel(CreateChannelRequest("   ")).status)
        }

    private open class FakeModerationSession : Ts3SessionClient {
        override fun connect(
            config: ServerConfig,
            identityMaterial: String,
            listener: Ts3SessionListener,
        ) = Unit

        override fun setVoiceSource(source: EncodedVoiceSource?) = Unit

        override fun joinChannel(
            channelId: Int,
            password: String,
        ) = Unit

        override fun disconnect(reason: String) = Unit

        override fun close() = Unit
    }
}
