package io.github.ts3mobile.protocol

import java.util.UUID

/** Keep the old bytes in a backup until the new name is confirmed. */
internal class Ts3jChannelFileReplacement(
    private val lookup: (path: String, timeoutMs: Long, current: () -> Boolean) -> ChannelFileEntry?,
    private val rename: (from: String, to: String, timeoutMs: Long, current: () -> Boolean) -> TextSendOutcome,
    private val delete: (path: String, timeoutMs: Long, current: () -> Boolean) -> TextSendOutcome,
    private val timeoutMs: Long,
    private val current: () -> Boolean,
) {
    fun replace(
        target: String,
        size: Long,
        canTransfer: () -> Boolean,
        stage: (String) -> Unit,
    ) {
        val directory = target.substringBeforeLast('/')
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val staged = "$directory/.ts3m-upload-$nonce.tmp"
        val backup = "$directory/.ts3m-backup-$nonce"
        if (!staged.isChannelFilePath(false) || !backup.isChannelFilePath(false)) {
            throw FileReplyFailure(ChannelFileFailure.INVALID_PATH)
        }

        // Probe with fresh temporary names. Some TS3 servers delete the source of a self-rename.
        val probe = rename(staged, backup, timeoutMs, canTransfer)
        if (probe !is TextSendOutcome.Rejected || probe.errorCode != FILE_MISSING) {
            if (probe == TextSendOutcome.Accepted) throw FileReplyFailure(ChannelFileFailure.REPLACEMENT_UNCONFIRMED)
            throw failed(probe)
        }

        if (lookup(target, timeoutMs, canTransfer)?.directory == true) throw FileReplyFailure(ChannelFileFailure.ALREADY_EXISTS)

        var removeStaging = true
        try {
            try {
                stage(staged)
            } catch (error: FileReplyFailure) {
                if (error.reason == ChannelFileFailure.ALREADY_EXISTS) removeStaging = false
                throw error
            }

            val uploaded = lookup(staged, timeoutMs, canTransfer)
            if (uploaded == null || uploaded.directory || uploaded.size != size) throw FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE)
            if (lookup(target, timeoutMs, canTransfer)?.directory == true) throw FileReplyFailure(ChannelFileFailure.ALREADY_EXISTS)
            if (!canTransfer()) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
            // Once replacement starts, user cancellation must not interrupt the rename or rollback.
            val backedUp =
                when (val moved = rename(target, backup, timeoutMs, current)) {
                    TextSendOutcome.Accepted -> true
                    is TextSendOutcome.Rejected -> if (moved.errorCode == FILE_MISSING) false else throw rejected(moved)
                    TextSendOutcome.Unknown -> {
                        restore(backup, target)
                        throw FileReplyFailure(ChannelFileFailure.REPLACEMENT_UNCONFIRMED)
                    }
                    else -> throw failed(moved)
                }

            if (!isVacant(target)) {
                throw FileReplyFailure(ChannelFileFailure.REPLACEMENT_UNCONFIRMED)
            }
            val installed = rename(staged, target, timeoutMs, current)
            if (installed == TextSendOutcome.Accepted) {
                removeStaging = false
                if (backedUp) remove(backup)
                return
            }

            if (backedUp && !restore(backup, target) || installed == TextSendOutcome.Unknown) {
                throw FileReplyFailure(ChannelFileFailure.REPLACEMENT_UNCONFIRMED)
            }
            throw failed(installed)
        } finally {
            if (removeStaging) remove(staged)
        }
    }

    private fun isVacant(path: String): Boolean = cleanup { lookup(path, CLEANUP_TIMEOUT_MS, current) == null } == true

    private fun restore(
        backup: String,
        target: String,
    ): Boolean =
        isVacant(target) &&
            cleanup { rename(backup, target, CLEANUP_TIMEOUT_MS, current) == TextSendOutcome.Accepted } == true

    private fun remove(path: String) {
        val outcome = cleanup { delete(path, CLEANUP_TIMEOUT_MS, current) }
        if (outcome != null && outcome != TextSendOutcome.Accepted && (outcome as? TextSendOutcome.Rejected)?.errorCode != DELETE_MISSING) {
            System.err.println("TS3_FILE: replacement cleanup could not remove a temporary file")
        }
    }

    private fun <T> cleanup(action: () -> T): T? = runBoundedCleanup(current, action)

    private fun failed(outcome: TextSendOutcome): FileReplyFailure =
        when (outcome) {
            is TextSendOutcome.Rejected -> rejected(outcome)
            is TextSendOutcome.NotSent ->
                FileReplyFailure(
                    if (outcome.reason == TextNotSentReason.BUSY) ChannelFileFailure.BUSY else ChannelFileFailure.SESSION_CHANGED,
                )
            else -> FileReplyFailure(ChannelFileFailure.TIMED_OUT)
        }

    private fun rejected(outcome: TextSendOutcome.Rejected) = FileReplyFailure(uploadFailure(outcome.errorCode))

    internal companion object {
        const val FILE_MISSING = 2052
        const val DELETE_MISSING = 2054
        const val CLEANUP_TIMEOUT_MS = 1_500L
    }
}

internal fun <T> runBoundedCleanup(
    current: () -> Boolean,
    action: () -> T,
): T? {
    if (!current()) return null
    val interrupted = Thread.interrupted()
    return try {
        action()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (_: java.io.IOException) {
        null
    } catch (_: java.util.concurrent.TimeoutException) {
        null
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}
