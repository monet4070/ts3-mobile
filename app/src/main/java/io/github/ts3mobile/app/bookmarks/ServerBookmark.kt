package io.github.ts3mobile.app.bookmarks

import io.github.ts3mobile.protocol.ServerConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal fun sameBookmarkHost(
    host: String,
    other: String,
): Boolean = host.trim().equals(other.trim(), ignoreCase = true)

data class ServerBookmark(
    val id: String,
    val revision: Long = 0,
    val name: String,
    val host: String,
    val port: Int = 9987,
    val nickname: String = "TS3 Mobile",
    val defaultChannelId: Int? = null,
    val rememberPasswords: Boolean = false,
    val password: String = "",
    val channelPassword: String = "",
    val identityProfileId: String? = null,
) {
    fun validate() {
        require(id.matches(Regex("[a-zA-Z0-9-]{1,64}")) && revision >= 0)
        require(name.isNotBlank() && name.length <= 80 && host.length <= 255)
        require(toConfig().validationError() == null)
        require(defaultChannelId == null || defaultChannelId > 0)
        require(password.toByteArray().size <= 1024 && channelPassword.toByteArray().size <= 1024)
        require(identityProfileId == null || identityProfileId.matches(Regex("[a-zA-Z0-9-]{1,64}")))
    }

    fun forStorage(): ServerBookmark = if (rememberPasswords) this else copy(password = "", channelPassword = "")

    internal fun normalizedForSave(): ServerBookmark {
        val config = toConfig()
        return copy(host = config.host, nickname = config.nickname).forStorage()
    }

    fun toConfig() = ServerConfig(host, port, nickname, password, defaultChannelId, channelPassword).normalized()

    override fun toString() = "ServerBookmark(<redacted>)"
}

internal object BookmarkCodec {
    const val MAX_ENTRIES = 50
    const val MAX_ARCHIVE_BYTES = 256 * 1024

    fun encode(entries: List<ServerBookmark>): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            require(entries.size <= MAX_ENTRIES && entries.map { it.id }.distinct().size == entries.size)
            val version = if (entries.any { it.identityProfileId != null }) 2 else 1
            DataOutputStream(bytes).use { out ->
                out.writeInt(version)
                out.writeInt(entries.size)
                entries.forEach { original ->
                    original.validate()
                    val entry = original.forStorage()
                    listOf(entry.id, entry.name, entry.host, entry.nickname, entry.password, entry.channelPassword).forEach(out::writeUTF)
                    out.writeLong(entry.revision)
                    out.writeInt(entry.port)
                    out.writeInt(entry.defaultChannelId ?: 0)
                    out.writeBoolean(entry.rememberPasswords)
                    if (version == 2) out.writeUTF(entry.identityProfileId.orEmpty())
                    require(bytes.size() <= MAX_ARCHIVE_BYTES) { "Bookmark archive exceeds its size limit" }
                }
            }
            bytes.toByteArray()
        }

    fun decode(bytes: ByteArray): List<ServerBookmark> =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(bytes.size <= MAX_ARCHIVE_BYTES)
            val version = input.readInt()
            require(version == 1 || version == 2)
            val count = input.readInt()
            require(count in 0..MAX_ENTRIES)
            val entries =
                List(count) {
                    val fields = List(6) { input.readUTF() }
                    val revision = input.readLong()
                    val port = input.readInt()
                    val defaultChannelId = input.readInt().let { if (it == 0) null else it }
                    val rememberPasswords = input.readBoolean()
                    val identityProfileId = if (version == 2) input.readUTF().ifEmpty { null } else null
                    ServerBookmark(
                        id = fields[0],
                        name = fields[1],
                        host = fields[2],
                        nickname = fields[3],
                        password = fields[4],
                        channelPassword = fields[5],
                        revision = revision,
                        port = port,
                        defaultChannelId = defaultChannelId,
                        rememberPasswords = rememberPasswords,
                        identityProfileId = identityProfileId,
                    ).also { entry ->
                        entry.validate()
                        require(entry == entry.forStorage())
                    }
                }
            require(entries.map { it.id }.distinct().size == count && input.available() == 0)
            entries
        }

    fun save(
        entries: List<ServerBookmark>,
        requested: ServerBookmark,
    ): List<ServerBookmark> {
        requested.validate()
        val previous = entries.singleOrNull { it.id == requested.id }
        require((previous == null && requested.revision == 0L) || previous?.revision == requested.revision) { "Stale bookmark" }
        require(previous != null || entries.size < MAX_ENTRIES) { "Bookmark limit" }
        val updated = requested.normalizedForSave().copy(revision = Math.addExact(requested.revision, 1))
        return if (previous == null) entries + updated else entries.map { if (it.id == updated.id) updated else it }
    }

    fun remove(
        entries: List<ServerBookmark>,
        requested: ServerBookmark,
    ): List<ServerBookmark> {
        require(entries.singleOrNull { it.id == requested.id }?.revision == requested.revision) { "Stale bookmark" }
        return entries.filterNot { it.id == requested.id }
    }
}
