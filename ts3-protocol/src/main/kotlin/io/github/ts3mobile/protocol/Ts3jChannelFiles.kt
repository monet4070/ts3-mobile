package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.util.Ts3String
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class Ts3jChannelFiles(
    private val replies: Ts3jChannelFileReplies,
    private val peerAddress: () -> InetAddress?,
    private val execute: (SingleCommand, Long, () -> Boolean) -> TextSendOutcome,
    private val transfer: Ts3jChannelFileTcp = Ts3jChannelFileTcp(),
    private val commandTimeoutMs: Long = 5_000,
) {
    private val slot = ChannelFileTransferSlot()
    private val fileOps =
        Ts3jChannelFileOps(
            buildCommand = { name, channelId, passwordHash, field -> command(name, channelId, passwordHash, field) },
            execute = execute,
            timeoutMs = commandTimeoutMs,
        )

    fun list(
        channelId: Int,
        path: String,
        passwordHash: String = "",
        current: () -> Boolean,
    ): ChannelFileResult<List<ChannelFileEntry>> =
        operation(channelId > 0 && path.isChannelFilePath(allowRoot = true), current) {
            readDirectory(channelId, path, passwordHash, commandTimeoutMs, current)
        }

    fun createDirectory(
        channelId: Int,
        path: String,
        passwordHash: String = "",
        current: () -> Boolean,
    ): ChannelFileResult<Unit> =
        operation(channelId > 0 && path.isChannelFilePath(allowRoot = false), current) {
            fileOps.createDirectory(channelId, path, passwordHash, current)
        }

    fun delete(
        channelId: Int,
        path: String,
        passwordHash: String = "",
        current: () -> Boolean,
    ): ChannelFileResult<Unit> =
        operation(channelId > 0 && path.isChannelFilePath(allowRoot = false), current) {
            fileOps.delete(channelId, path, passwordHash, current)
        }

    private fun readDirectory(
        channelId: Int,
        path: String,
        passwordHash: String,
        timeoutMs: Long,
        current: () -> Boolean,
    ): List<ChannelFileEntry> {
        val reply = replies.listing(channelId, path)
        var mayHaveOutstandingEvents = true
        try {
            val command = command("ftgetfilelist", channelId, passwordHash, "path" to path)
            val start = System.nanoTime()
            val outcome = execute(command, timeoutMs, current)
            return when (outcome) {
                TextSendOutcome.Accepted -> await(reply, start, timeoutMs).also { mayHaveOutstandingEvents = false }
                is TextSendOutcome.Rejected -> {
                    val entries = if (outcome.errorCode == EMPTY_DIRECTORY) replies.emptyDirectory(reply) else null
                    mayHaveOutstandingEvents = false
                    entries ?: throw FileReplyFailure(outcome.errorCode.fileRejection())
                }
                is TextSendOutcome.NotSent -> {
                    mayHaveOutstandingEvents = false
                    throw FileReplyFailure(outcome.failureReason())
                }
                else -> throw FileReplyFailure(outcome.failureReason())
            }
        } finally {
            replies.finish(reply, mayHaveOutstandingEvents)
        }
    }

    fun download(
        channelId: Int,
        path: String,
        stagingDirectory: Path,
        passwordHash: String = "",
        maxBytes: Long = ChannelFiles.MAX_UPLOAD_BYTES,
        automatic: Boolean = false,
        current: () -> Boolean,
    ): ChannelFileResult<Path> =
        operation(channelId > 0 && path.isChannelFilePath(allowRoot = false) && maxBytes >= 0, current, automatic = automatic) {
            requestDownload(channelId, path, current, passwordHash) { peer, offer ->
                transfer.stage(peer, offer, stagingDirectory, maxBytes, current)
            }
        }

    fun downloadImage(
        image: ServerImage,
        automatic: Boolean = false,
        current: () -> Boolean,
    ): ChannelFileResult<ByteArray> =
        operation(validPath = true, current, automatic = automatic) {
            requestDownload(0, image.path, current) { peer, offer ->
                val bytes = transfer.readImage(peer, offer, current)
                if (!image.matchesVersion(bytes)) throw FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE)
                bytes
            }
        }

    fun upload(
        channelId: Int,
        path: String,
        stagedFile: Path,
        overwrite: Boolean,
        passwordHash: String = "",
        current: () -> Boolean,
        canTransfer: () -> Boolean = current,
        onProgress: (Long, Long) -> Unit,
    ): ChannelFileResult<Unit> =
        operation(channelId > 0 && path.isChannelFilePath(allowRoot = false), current, canStart = canTransfer) {
            FileChannel.open(stagedFile, StandardOpenOption.READ).use { file ->
                val size = file.size()
                if (size > ChannelFiles.MAX_UPLOAD_BYTES) throw FileReplyFailure(ChannelFileFailure.TOO_LARGE)
                val source = Channels.newInputStream(file)
                if (overwrite) {
                    replacement(channelId, passwordHash, current).replace(path, size, canTransfer) { staging ->
                        requestUpload(
                            channelId,
                            staging,
                            size,
                            source,
                            false,
                            canTransfer,
                            passwordHash,
                            UploadProgress(),
                            onProgress = onProgress,
                        )
                    }
                } else {
                    uploadNewFile(channelId, path, size, source, passwordHash, current, canTransfer, onProgress)
                }
            }
        }

    private fun replacement(
        channelId: Int,
        passwordHash: String,
        current: () -> Boolean,
    ) = Ts3jChannelFileReplacement(
        lookup = { path, timeout, allowed ->
            val parent = path.substringBeforeLast('/').ifEmpty { "/" }
            readDirectory(channelId, parent, passwordHash, timeout, allowed).firstOrNull { it.name == path.substringAfterLast('/') }
        },
        rename = { from, to, timeout, allowed ->
            execute(command("ftrenamefile", channelId, passwordHash, "oldname" to from, "newname" to to), timeout, allowed)
        },
        delete = { path, timeout, allowed ->
            execute(command("ftdeletefile", channelId, passwordHash, "name" to path), timeout, allowed)
        },
        timeoutMs = commandTimeoutMs,
        current = current,
    )

    fun uploadAvatar(
        avatar: ServerImage.Avatar,
        bytes: ByteArray,
        current: () -> Boolean,
        update: (String) -> Unit,
    ): ChannelFileResult<ServerImage.Avatar> =
        operation(validPath = true, current) {
            requestUpload(
                channelId = 0,
                path = avatar.path,
                size = bytes.size.toLong(),
                source = bytes.inputStream(),
                overwrite = true,
                current = current,
                passwordHash = "",
                progress = UploadProgress(),
            ) { _, _ -> }
            if (!current()) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
            update(avatar.version)
            avatar
        }

    fun clearAvatar(
        current: () -> Boolean,
        update: (String) -> Unit,
    ): ChannelFileResult<Unit> = operation(validPath = true, current) { update("") }

    private fun uploadNewFile(
        channelId: Int,
        path: String,
        size: Long,
        source: InputStream,
        passwordHash: String,
        current: () -> Boolean,
        canTransfer: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
    ) {
        var offerAccepted = false
        var completed = false
        val progress = UploadProgress()
        try {
            requestUpload(
                channelId,
                path,
                size,
                source,
                overwrite = false,
                current = canTransfer,
                passwordHash = passwordHash,
                progress = progress,
                onProgress = onProgress,
                onOfferAccepted = { offerAccepted = true },
            )
            completed = true
        } finally {
            // Only clean up a partial payload this transfer actually wrote and the server
            // did not explicitly reject; an offer alone proves neither ownership nor content.
            if (offerAccepted && !completed && progress.wrotePayload && !progress.serverRejected) {
                val outcome =
                    runBoundedCleanup(current) {
                        execute(
                            command("ftdeletefile", channelId, passwordHash, "name" to path),
                            Ts3jChannelFileReplacement.CLEANUP_TIMEOUT_MS,
                            current,
                        )
                    }
                if (outcome != null && outcome != TextSendOutcome.Accepted &&
                    (outcome as? TextSendOutcome.Rejected)?.errorCode != Ts3jChannelFileReplacement.DELETE_MISSING
                ) {
                    System.err.println("TS3_FILE: partial upload cleanup could not remove the incomplete file")
                }
            }
        }
    }

    private fun requestUpload(
        channelId: Int,
        path: String,
        size: Long,
        source: InputStream,
        overwrite: Boolean,
        current: () -> Boolean,
        passwordHash: String,
        progress: UploadProgress,
        onOfferAccepted: () -> Unit = {},
        onProgress: (Long, Long) -> Unit,
    ) {
        val peer = peerAddress() ?: throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
        val reply = replies.upload()
        try {
            val command =
                command(
                    "ftinitupload",
                    channelId,
                    passwordHash,
                    "name" to path,
                    "clientftfid" to reply.id.toString(),
                    "size" to size.toString(),
                    "overwrite" to if (overwrite) "1" else "0",
                    "resume" to "0",
                    "proto" to "1",
                )
            val start = System.nanoTime()
            val outcome = execute(command, commandTimeoutMs, current)
            if (outcome is TextSendOutcome.Rejected) throw FileReplyFailure(uploadFailure(outcome.errorCode))
            if (outcome != TextSendOutcome.Accepted) throw FileReplyFailure(outcome.failureReason())
            val offer = awaitUpload(reply.completion, start, commandTimeoutMs, current)
            if (!matchesTransferPeer(offer.address, peer)) throw FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE)
            onOfferAccepted()
            try {
                transfer.send(
                    peer,
                    offer,
                    source,
                    size,
                    progress,
                    current,
                    { reply.status.isDone.also { if (it) awaitCompletion(reply.status, 0) } },
                    onProgress,
                )
                if (reply.status.isCompletedExceptionally) {
                    progress.serverRejected = true
                    awaitCompletion(reply.status, 0)
                }
            } catch (error: Throwable) {
                if (reply.status.isCompletedExceptionally) progress.serverRejected = true
                throw error
            }
        } finally {
            replies.finish(reply, listMayHaveOutstandingEvents = false)
        }
    }

    private fun <Value> awaitUpload(
        completion: CompletableFuture<Value>,
        started: Long,
        budgetMs: Long,
        current: () -> Boolean,
    ): Value {
        val deadline = started + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        while (current()) {
            val waitMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(0, 100)
            try {
                return awaitCompletion(completion, waitMs)
            } catch (error: TimeoutException) {
                if (waitMs == 0L) throw error
            }
        }
        throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
    }

    private fun <Value> awaitCompletion(
        completion: CompletableFuture<Value>,
        waitMs: Long,
    ): Value =
        try {
            completion.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (error: ExecutionException) {
            throw (error.cause as? FileReplyFailure ?: FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE))
        }

    private fun <Value> requestDownload(
        channelId: Int,
        path: String,
        current: () -> Boolean,
        passwordHash: String = "",
        consume: (InetAddress, Ts3jDownloadOffer) -> Value,
    ): Value {
        val peer = peerAddress() ?: throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
        val reply = replies.download()
        try {
            val command =
                command(
                    "ftinitdownload",
                    channelId,
                    passwordHash,
                    "name" to path,
                    "clientftfid" to reply.id.toString(),
                    "seekpos" to "0",
                    "proto" to "1",
                )
            val start = System.nanoTime()
            val outcome = execute(command, commandTimeoutMs, current)
            if (outcome != TextSendOutcome.Accepted) throw FileReplyFailure(outcome.failureReason())
            return consume(peer, await(reply, start))
        } finally {
            replies.finish(reply, listMayHaveOutstandingEvents = false)
        }
    }

    fun close() {
        slot.close()
        replies.close()
        transfer.close()
    }

    private fun <Value> operation(
        validPath: Boolean,
        current: () -> Boolean,
        automatic: Boolean = false,
        canStart: () -> Boolean = current,
        action: () -> Value,
    ): ChannelFileResult<Value> {
        if (!validPath) return ChannelFileResult.Failed(ChannelFileFailure.INVALID_PATH)
        slot.acquire(automatic, canStart)?.let { return ChannelFileResult.Failed(it) }
        return try {
            if (!canStart()) return ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
            ChannelFileResult.Success(action())
        } catch (error: FileReplyFailure) {
            ChannelFileResult.Failed(error.reason)
        } catch (error: ChannelFileReadException) {
            ChannelFileResult.Failed(
                when (error.reason) {
                    ChannelFileReadFailure.SESSION_CHANGED -> ChannelFileFailure.SESSION_CHANGED
                    ChannelFileReadFailure.TOO_LARGE -> ChannelFileFailure.TOO_LARGE
                    else -> ChannelFileFailure.INVALID_RESPONSE
                },
            )
        } catch (_: TimeoutException) {
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: java.net.SocketTimeoutException) {
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: IOException) {
            ChannelFileResult.Failed(if (current()) ChannelFileFailure.IO else ChannelFileFailure.SESSION_CHANGED)
        } finally {
            slot.release()
        }
    }

    private fun <Value> await(
        reply: FileReply<Value>,
        started: Long,
        timeoutMs: Long = commandTimeoutMs,
    ): Value {
        val remaining = TimeUnit.MILLISECONDS.toNanos(timeoutMs) - (System.nanoTime() - started)
        return try {
            reply.completion.get(remaining.coerceAtLeast(0), TimeUnit.NANOSECONDS)
        } catch (error: ExecutionException) {
            throw (error.cause as? FileReplyFailure ?: FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE))
        }
    }

    private fun command(
        name: String,
        channelId: Int,
        passwordHash: String,
        vararg fields: Pair<String, String>,
    ): SingleCommand =
        SingleCommand(
            name,
            ProtocolRole.CLIENT,
            CommandSingleParameter("cid", channelId.toString()),
        ).apply {
            for ((key, content) in listOf("cpw" to passwordHash) + fields) {
                add(
                    object : CommandSingleParameter(key, content) {
                        override fun toString(): String = key + "=" + Ts3String.escape(value)
                    },
                )
            }
        }

    private fun TextSendOutcome.failureReason(): ChannelFileFailure =
        when (this) {
            is TextSendOutcome.Rejected -> errorCode.fileRejection()
            is TextSendOutcome.NotSent ->
                if (reason == TextNotSentReason.BUSY) ChannelFileFailure.BUSY else ChannelFileFailure.SESSION_CHANGED
            else -> ChannelFileFailure.TIMED_OUT
        }

    private companion object {
        const val EMPTY_DIRECTORY = 1281
    }
}
