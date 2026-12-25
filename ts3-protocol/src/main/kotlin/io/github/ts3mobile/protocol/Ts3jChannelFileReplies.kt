package io.github.ts3mobile.protocol

import java.io.IOException
import java.util.concurrent.CompletableFuture

internal class FileReplyFailure(val reason: ChannelFileFailure) : IOException(reason.name)

internal class Ts3jDownloadOffer(val port: Int, val size: Long, val key: String, val address: String?)

internal class Ts3jUploadOffer(val serverId: Int, val port: Int, val key: ByteArray, val address: String?)

internal sealed class FileReply<Value> {
    val completion = CompletableFuture<Value>()

    open fun fail(reason: ChannelFileFailure) {
        completion.completeExceptionally(FileReplyFailure(reason))
    }

    class Listing(val channelId: Int, val directory: String) : FileReply<List<ChannelFileEntry>>() {
        val entries = linkedMapOf<String, ChannelFileEntry>()
    }

    class Download(val id: Int) : FileReply<Ts3jDownloadOffer>()

    class Upload(val id: Int) : FileReply<Ts3jUploadOffer>() {
        var offer: Ts3jUploadOffer? = null
        val status = CompletableFuture<Unit>()

        override fun fail(reason: ChannelFileFailure) {
            super.fail(reason)
            status.completeExceptionally(FileReplyFailure(reason))
        }
    }
}

internal class Ts3jChannelFileReplies(
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private data class ListingKey(
        val channelId: Int,
        val directory: String,
    )

    private var active: FileReply<*>? = null
    private var retired = false
    private val uncertainListings = mutableMapOf<ListingKey, Long>()
    private var nextId = 1

    @Synchronized
    fun listing(
        channelId: Int,
        directory: String,
    ): FileReply.Listing {
        checkIdle()
        val key = listingKey(channelId, directory)
        val uncertainUntil = uncertainListings[key]
        if (uncertainUntil != null) {
            if (clockNanos() < uncertainUntil) throw FileReplyFailure(ChannelFileFailure.RECONNECT_REQUIRED)
            uncertainListings.remove(key)
        }
        return FileReply.Listing(channelId, directory).also { active = it }
    }

    @Synchronized
    fun download(): FileReply.Download {
        checkIdle()
        if (nextId > 65_535) throw FileReplyFailure(ChannelFileFailure.RECONNECT_REQUIRED)
        return FileReply.Download(nextId++).also { active = it }
    }

    @Synchronized
    fun upload(): FileReply.Upload {
        checkIdle()
        if (nextId > 65_535) throw FileReplyFailure(ChannelFileFailure.RECONNECT_REQUIRED)
        return FileReply.Upload(nextId++).also { active = it }
    }

    @Synchronized
    fun finish(
        reply: FileReply<*>,
        listMayHaveOutstandingEvents: Boolean,
    ) {
        if (reply is FileReply.Upload) reply.offer?.key?.fill(0)
        if (active !== reply) return
        if (reply is FileReply.Listing) {
            val key = listingKey(reply.channelId, reply.directory)
            if (listMayHaveOutstandingEvents) {
                uncertainListings[key] = clockNanos() + STALE_LIST_DRAIN_NANOS
            } else {
                uncertainListings.remove(key)
            }
        }
        active = null
    }

    @Synchronized
    fun emptyDirectory(reply: FileReply.Listing): List<ChannelFileEntry> {
        if (reply.entries.isNotEmpty()) throw FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE)
        return emptyList()
    }

    @Synchronized
    fun accept(
        command: String,
        fields: Map<String, String>,
    ): Boolean {
        when (command) {
            "notifyfilelist", "notifyfilelistfinished" -> (active as? FileReply.Listing)?.accept(command, fields)
            "notifystartdownload" -> (active as? FileReply.Download)?.accept(command, fields)
            "notifystartupload" -> (active as? FileReply.Upload)?.acceptOffer(fields)
            "notifystatusfiletransfer" ->
                when (val reply = active) {
                    is FileReply.Download -> reply.accept(command, fields)
                    is FileReply.Upload -> reply.acceptStatus(fields)
                    else -> Unit
                }
            else -> return false
        }
        return true
    }

    @Synchronized
    fun close() {
        retired = true
        uncertainListings.clear()
        active?.fail(ChannelFileFailure.SESSION_CHANGED)
        active = null
    }

    private fun listingKey(
        channelId: Int,
        directory: String,
    ): ListingKey = ListingKey(channelId, if (directory.length > 1) directory.trimEnd('/') else directory)

    private fun checkIdle() {
        if (retired) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
        if (active != null) throw FileReplyFailure(ChannelFileFailure.BUSY)
    }

    private fun FileReply.Listing.accept(
        command: String,
        fields: Map<String, String>,
    ) {
        val responsePath = fields["path"]
        val samePath = responsePath == directory || (directory != "/" && responsePath == "$directory/")
        if (completion.isDone || fields["cid"]?.toIntOrNull() != channelId || !samePath) return
        if (command == "notifyfilelistfinished") {
            completion.complete(entries.values.toList())
            return
        }
        val name = fields["name"]
        val size = fields["size"]?.toLongOrNull()
        val type = fields["type"]
        if (name == null || !name.isChannelFileName() || size == null || size < 0 || type !in setOf("0", "1") ||
            name in entries || entries.size >= MAX_DIRECTORY_ENTRIES
        ) {
            fail(ChannelFileFailure.INVALID_RESPONSE)
        } else {
            entries[name] = ChannelFileEntry(name, type == "0", size)
        }
    }

    private fun FileReply.Download.accept(
        command: String,
        fields: Map<String, String>,
    ) {
        if (completion.isDone || fields["clientftfid"]?.toIntOrNull() != id) return
        if (command == "notifystatusfiletransfer") {
            if (fields["status"] != "0") fail(fields["status"]?.toIntOrNull().fileRejection())
            return
        }
        val port = fields["port"]?.toIntOrNull()
        val size = fields["size"]?.toLongOrNull()
        val key = fields["ftkey"]
        if (port == null || port !in 1..65_535 || size == null || size < 0 || key == null ||
            !key.isTransferKey() || fields["proto"]?.let { it != "1" } == true
        ) {
            fail(ChannelFileFailure.INVALID_RESPONSE)
        } else {
            completion.complete(Ts3jDownloadOffer(port, size, key, fields["ip"]))
        }
    }

    private fun FileReply.Upload.acceptOffer(fields: Map<String, String>) {
        if (completion.isDone || fields["clientftfid"]?.toIntOrNull() != id) return
        val serverId = fields["serverftfid"]?.toIntOrNull()
        val port = fields["port"]?.toIntOrNull()
        val key = fields["ftkey"]
        if (serverId == null || serverId !in 1..65_535 || port == null || port !in 1..65_535 || key == null ||
            !key.isTransferKey() || fields["seekpos"]?.toLongOrNull() != 0L || fields["proto"]?.let { it != "1" } == true
        ) {
            fail(ChannelFileFailure.INVALID_RESPONSE)
        } else {
            val accepted = Ts3jUploadOffer(serverId, port, key.toByteArray(Charsets.US_ASCII), fields["ip"])
            offer = accepted
            completion.complete(accepted)
        }
    }

    private fun FileReply.Upload.acceptStatus(fields: Map<String, String>) {
        val offered = offer
        val code = fields["status"]?.toIntOrNull()
        if (offered == null) {
            if (fields["clientftfid"]?.toIntOrNull() == id) {
                fail(if (code == 0 || code == 2065) ChannelFileFailure.INVALID_RESPONSE else uploadFailure(code))
            }
        } else if (fields["serverftfid"]?.toIntOrNull() == offered.serverId) {
            if (code == 0 || code == 2065) status.complete(Unit) else fail(uploadFailure(code))
        }
    }

    private fun String.isTransferKey(): Boolean = length in 1..256 && all { it.code in 33..126 }

    private companion object {
        const val MAX_DIRECTORY_ENTRIES = 512
        const val STALE_LIST_DRAIN_NANOS = 5_000_000_000L
    }
}

internal fun uploadFailure(code: Int?): ChannelFileFailure =
    when (code) {
        null -> ChannelFileFailure.INVALID_RESPONSE
        2050 -> ChannelFileFailure.ALREADY_EXISTS
        2049, 2568, 2569 -> ChannelFileFailure.PERMISSION_DENIED
        2060, 2068, 2069 -> ChannelFileFailure.QUOTA_EXCEEDED
        2057, 2061, 2073 -> ChannelFileFailure.TOO_LARGE
        2062 -> ChannelFileFailure.TIMED_OUT
        else -> code.fileRejection()
    }

internal fun Int?.fileRejection(): ChannelFileFailure =
    if (this == 781) ChannelFileFailure.INVALID_CHANNEL_PASSWORD else ChannelFileFailure.REJECTED
