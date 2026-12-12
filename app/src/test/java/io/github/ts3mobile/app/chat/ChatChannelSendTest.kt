package io.github.ts3mobile.app.chat

import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.TextNotSentReason
import io.github.ts3mobile.protocol.TextSendOutcome
import io.github.ts3mobile.protocol.TextTarget
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3SessionListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatChannelSendTest {
    private val from = ChatBinding(1, 1, 12, 5)

    @Test fun linkFromThePreviousChannelIsNeverRedirectedToTheCurrentChannel() =
        runTest {
            val controller = SessionChatController(this)
            val client = DelayedChatClient()
            controller.begin(from.scope)
            controller.bind(from, client, false) { true }
            controller.bind(from.copy(channelId = 13), client, false) { true }
            assertEquals(
                TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED),
                controller.sendChannelMessage(from, "attachment") { true },
            )
            assertEquals(emptyList<TextTarget>(), client.targets)
        }

    @Test fun linkSubmissionWaitsForTheServerAndReturnsItsResult() =
        runTest {
            val controller = SessionChatController(this)
            val client = DelayedChatClient()
            controller.begin(from.scope)
            controller.bind(from, client, false) { true }
            val result = async { controller.sendChannelMessage(from, "attachment") { true } }
            runCurrent()
            assertEquals(listOf(TextTarget.Channel(12)), client.targets)
            assertFalse(result.isCompleted)
            client.response.complete(TextSendOutcome.Unknown)
            assertEquals(TextSendOutcome.Unknown, result.await())
            assertEquals(TextSendOutcome.Unknown, controller.state.value.messages.last().outcome)
        }

    @Test fun leavingAndReturningToTheSameChannelInvalidatesAnAlreadyQueuedLink() =
        runTest {
            val controller = SessionChatController(this)
            val client = DelayedChatClient()
            val visitCurrent = CompletableDeferred<Boolean>()
            controller.begin(from.scope)
            controller.bind(from, client, false) { true }
            client.ready = visitCurrent
            var firstVisit = true
            val result = async { controller.sendChannelMessage(from, "attachment") { firstVisit } }
            runCurrent()
            firstVisit = false
            visitCurrent.complete(true)
            assertEquals(TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED), result.await())
            assertEquals(emptyList<TextTarget>(), client.targets)
        }

    private class DelayedChatClient : Ts3SessionClient {
        val targets = mutableListOf<TextTarget>()
        val response = CompletableDeferred<TextSendOutcome>()
        var ready: CompletableDeferred<Boolean>? = null

        override suspend fun sendTextMessage(
            target: TextTarget,
            body: String,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): TextSendOutcome {
            ready?.await()
            if (!canSubmit()) return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            targets += target
            return response.await()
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
