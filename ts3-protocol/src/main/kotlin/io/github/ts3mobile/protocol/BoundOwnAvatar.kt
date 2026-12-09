package io.github.ts3mobile.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal class BoundOwnAvatar(
    private val transport: Ts3jChannelFiles,
    private val uid: String,
    private val current: () -> Boolean,
    private val updateFlag: (String, () -> Boolean) -> TextSendOutcome,
    private val onChanged: (ServerImage.Avatar?) -> Unit,
) : OwnAvatarControl {
    override fun isCurrent(): Boolean = current()

    override suspend fun uploadAvatar(imageBytes: ByteArray): ChannelFileResult<ServerImage.Avatar> {
        if (imageBytes.size !in 1..OwnAvatarControl.MAX_UPLOAD_BYTES) return ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE)
        val bytes = imageBytes.copyOf()
        val avatar = ServerImage.avatar(uid, bytes) ?: return ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE)
        return whenCurrent {
            transport.uploadAvatar(avatar, bytes, current) { flag ->
                setFlag(flag, fallback = ChannelFileFailure.AVATAR_UPDATE_FAILED)
                onChanged(avatar)
            }
        }
    }

    override suspend fun clearAvatar(): ChannelFileResult<Unit> =
        whenCurrent {
            transport.clearAvatar(current) { flag ->
                setFlag(flag, fallback = ChannelFileFailure.TIMED_OUT)
                onChanged(null)
            }
        }

    private suspend fun <Value> whenCurrent(action: () -> ChannelFileResult<Value>): ChannelFileResult<Value> {
        val result = runInterruptible(Dispatchers.IO, action)
        return if (current()) result else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    }

    private fun setFlag(
        flag: String,
        fallback: ChannelFileFailure,
    ) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val outcome = updateFlag(flag, current)
        if (!current()) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
        val failure =
            when (outcome) {
                TextSendOutcome.Accepted -> return
                is TextSendOutcome.Rejected ->
                    uploadFailure(outcome.errorCode).takeIf { it != ChannelFileFailure.REJECTED }
                        ?: if (flag.isEmpty()) ChannelFileFailure.REJECTED else fallback
                is TextSendOutcome.NotSent ->
                    if (outcome.reason == TextNotSentReason.BUSY) ChannelFileFailure.BUSY else fallback
                TextSendOutcome.Unsupported -> ChannelFileFailure.UNSUPPORTED
                else -> fallback
            }
        throw FileReplyFailure(failure)
    }
}
