package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand

/**
 * Isolated channel directory creation and single-entry deletion commands.
 * Extracted from Ts3jChannelFiles to keep file management operations cohesive and reviewable.
 */
internal class Ts3jChannelFileOps(
    private val buildCommand: (name: String, channelId: Int, passwordHash: String, field: Pair<String, String>) -> SingleCommand,
    private val execute: (SingleCommand, Long, () -> Boolean) -> TextSendOutcome,
    private val timeoutMs: Long,
) {
    fun createDirectory(
        channelId: Int,
        remotePath: String,
        passwordHash: String,
        current: () -> Boolean,
    ) {
        val command = buildCommand("ftcreatedir", channelId, passwordHash, "dirname" to remotePath)
        when (val outcome = execute(command, timeoutMs, current)) {
            TextSendOutcome.Accepted -> Unit
            is TextSendOutcome.Rejected -> throw FileReplyFailure(uploadFailure(outcome.errorCode))
            is TextSendOutcome.NotSent ->
                throw FileReplyFailure(
                    if (outcome.reason == TextNotSentReason.BUSY) ChannelFileFailure.BUSY else ChannelFileFailure.SESSION_CHANGED,
                )
            else -> throw FileReplyFailure(ChannelFileFailure.TIMED_OUT)
        }
    }

    fun delete(
        channelId: Int,
        remotePath: String,
        passwordHash: String,
        current: () -> Boolean,
    ) {
        val command = buildCommand("ftdeletefile", channelId, passwordHash, "name" to remotePath)
        when (val outcome = execute(command, timeoutMs, current)) {
            TextSendOutcome.Accepted -> Unit
            is TextSendOutcome.Rejected -> throw FileReplyFailure(uploadFailure(outcome.errorCode))
            is TextSendOutcome.NotSent ->
                throw FileReplyFailure(
                    if (outcome.reason == TextNotSentReason.BUSY) ChannelFileFailure.BUSY else ChannelFileFailure.SESSION_CHANGED,
                )
            else -> throw FileReplyFailure(ChannelFileFailure.TIMED_OUT)
        }
    }
}
