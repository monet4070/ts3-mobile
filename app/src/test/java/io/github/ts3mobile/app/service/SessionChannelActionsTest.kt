package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ChannelDetails
import io.github.ts3mobile.protocol.ChannelInfoResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.TalkPowerRequest
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3SessionListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionChannelActionsTest {
    @Test fun disconnectedOrClosedSessionDoesNotSubmitChannelActions() =
        runTest {
            val state = MutableStateFlow(TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.DISCONNECTED)))
            val actions = SessionChannelActions(state)
            val fake = FakeChannelActionSession()
            actions.attach(fake)

            assertEquals(ControlStatus.NOT_SENT, actions.loadChannelDetails(2).outcome.status)
            assertEquals(ControlStatus.NOT_SENT, actions.setTalkPowerRequest(true, "hi").status)
            assertEquals(0, fake.infoCalls)
            assertEquals(0, fake.talkPowerCalls)

            state.value = TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED))
            actions.close()
            assertEquals(ControlStatus.NOT_SENT, actions.loadChannelDetails(2).outcome.status)
            assertEquals(ControlStatus.NOT_SENT, actions.setTalkPowerRequest(true, "hi").status)
        }

    @Test fun connectedSessionRetriesBusyAndForwardsChannelInfoAndTalkPowerRequest() =
        runTest {
            val state = MutableStateFlow(TeamSpeakServiceState(status = ConnectionStatus(ConnectionPhase.CONNECTED)))
            val actions = SessionChannelActions(state)
            val fake = FakeChannelActionSession(busyBeforeAccept = 1)
            actions.attach(fake)

            val info = actions.loadChannelDetails(5)
            assertEquals(ControlStatus.ACCEPTED, info.outcome.status)
            assertEquals(5, info.details?.id)
            assertEquals(50, info.details?.neededTalkPower)
            assertEquals(2, fake.infoCalls)

            val req = actions.setTalkPowerRequest(true, "  Ready to speak  ")
            assertEquals(ControlStatus.ACCEPTED, req.status)
            assertEquals(TalkPowerRequest(true, "Ready to speak"), fake.lastTalkPowerRequest)

            val overlong = actions.setTalkPowerRequest(true, "中".repeat(90))
            assertEquals(ControlStatus.NOT_SENT, overlong.status)
        }

    private class FakeChannelActionSession(
        private val busyBeforeAccept: Int = 0,
    ) : Ts3SessionClient {
        var infoCalls = 0
        var talkPowerCalls = 0
        var lastTalkPowerRequest: TalkPowerRequest? = null

        override suspend fun channelInfo(
            channelId: Int,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): ChannelInfoResult {
            infoCalls++
            if (!canSubmit()) return ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
            if (infoCalls <= busyBeforeAccept) return ChannelInfoResult(ControlOutcome(ControlStatus.BUSY))
            return ChannelInfoResult(
                ControlOutcome(ControlStatus.ACCEPTED),
                ChannelDetails(channelId, "Briefing", "Topic", "[b]Rules[/b]", 10, false, neededTalkPower = 50),
            )
        }

        override suspend fun updateTalkPowerRequest(
            request: TalkPowerRequest,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): ControlOutcome {
            talkPowerCalls++
            if (!canSubmit()) return ControlOutcome(ControlStatus.NOT_SENT)
            lastTalkPowerRequest = request
            return ControlOutcome(ControlStatus.ACCEPTED)
        }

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
