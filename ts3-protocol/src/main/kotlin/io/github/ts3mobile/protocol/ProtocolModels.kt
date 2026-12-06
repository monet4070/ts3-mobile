package io.github.ts3mobile.protocol

import java.io.IOException
import java.util.Base64

data class ServerConfig(
    val host: String,
    val port: Int = 9987,
    val nickname: String = "TS3 Mobile",
    val password: String = "",
    val defaultChannelId: Int? = null,
    val channelPassword: String = "",
) {
    fun normalized(): ServerConfig {
        val trimmedHost = host.trim()
        val trimmedNickname = nickname.trim()
        return copy(
            host = trimmedHost,
            nickname = trimmedNickname,
            channelPassword = if (defaultChannelId == null) "" else channelPassword,
        )
    }

    fun validationError(): String? {
        val trimmedHost = host.trim()
        val trimmedNickname = nickname.trim()
        return when {
            trimmedHost.isEmpty() -> "Server host is required"
            trimmedHost.length > MAX_HOST_CHARS -> "Server host is too long"
            trimmedHost.any { it.isWhitespace() || it.isISOControl() } -> "Server host contains invalid characters"
            port !in 1..65535 -> "Port must be between 1 and 65535"
            trimmedNickname.isEmpty() -> "Nickname is required"
            trimmedNickname.length < MIN_NICKNAME_CHARS -> "Nickname must be at least 3 characters"
            trimmedNickname.toByteArray(Charsets.UTF_8).size > MAX_NICKNAME_BYTES -> "Nickname is too long"
            trimmedNickname.any { it.isISOControl() } -> "Nickname contains invalid characters"
            defaultChannelId != null && defaultChannelId <= 0 -> "Default channel ID must be positive"
            else -> null
        }
    }

    override fun toString(): String = "ServerConfig(<redacted>)"

    companion object {
        const val MAX_HOST_CHARS = 255
        const val MIN_NICKNAME_CHARS = 3
        const val MAX_NICKNAME_BYTES = 128
    }
}

enum class ConnectionPhase {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTING,
    ERROR,
}

enum class ConnectionFailureCategory {
    NONE,
    NETWORK,
    AUTHENTICATION,
    CLONES_LIMIT,
    SERVER_FULL,
    BANNED,
    PROTOCOL,
    UNKNOWN,
}

data class ConnectionStatus(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val detail: String? = null,
    val retryable: Boolean = false,
    val category: ConnectionFailureCategory = ConnectionFailureCategory.NONE,
)

data class VirtualServerUid private constructor(val value: String) {
    override fun toString(): String = "VirtualServerUid(<redacted>)"

    companion object {
        private const val SHA1_BYTES = 20
        private const val CANONICAL_LENGTH = 28

        fun parse(raw: String?): VirtualServerUid? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.length != CANONICAL_LENGTH) return null
            val decoded =
                try {
                    Base64.getDecoder().decode(trimmed)
                } catch (_: IllegalArgumentException) {
                    return null
                }
            if (decoded.size != SHA1_BYTES) return null
            if (Base64.getEncoder().encodeToString(decoded) != trimmed) return null
            return VirtualServerUid(trimmed)
        }
    }
}

sealed interface ServerImage {
    data class Icon(val id: Long) : ServerImage

    data class Avatar(
        val clientUid: String,
        val hash: String,
    ) : ServerImage

    companion object {
        fun icon(raw: String?): Icon? {
            val parsed = raw?.trim()?.toLongOrNull() ?: return null
            val unsigned = parsed and 0xFFFF_FFFFL
            return if (unsigned == 0L) null else Icon(unsigned)
        }

        fun avatar(
            clientUid: String?,
            hash: String?,
        ): Avatar? {
            val uid = clientUid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val normalizedHash =
                hash?.trim()?.lowercase()?.takeIf { it.length == 32 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
                    ?: return null
            val decoded =
                try {
                    Base64.getDecoder().decode(uid)
                } catch (_: IllegalArgumentException) {
                    return null
                }
            if (decoded.isEmpty() || decoded.size > 64) return null
            return Avatar(uid, normalizedHash)
        }
    }
}

data class Ts3Channel(
    val id: Int,
    val parentId: Int = 0,
    val order: Int = 0,
    val name: String,
    val clientCount: Int = 0,
    val hasPassword: Boolean = false,
    val isDefault: Boolean = false,
    val topic: String? = null,
    val icon: ServerImage.Icon? = null,
)

object ChannelTree {
    data class Row(
        val channel: Ts3Channel,
        val depth: Int,
    )

    fun flatten(channels: List<Ts3Channel>): List<Row> {
        if (channels.isEmpty()) return emptyList()
        val validIds = channels.mapTo(HashSet(channels.size)) { it.id }
        val byParent = LinkedHashMap<Int, MutableList<Ts3Channel>>()
        for (channel in channels) {
            val parent = if (channel.parentId in validIds && channel.parentId != channel.id) channel.parentId else 0
            byParent.getOrPut(parent) { ArrayList() }.add(channel)
        }
        val rows = ArrayList<Row>(channels.size)
        val visited = HashSet<Int>(channels.size)

        fun visit(
            parentId: Int,
            depth: Int,
        ) {
            val siblings = byParent[parentId] ?: return
            for (channel in orderSiblings(siblings)) {
                if (!visited.add(channel.id)) continue
                rows.add(Row(channel, depth))
                visit(channel.id, depth + 1)
            }
        }

        visit(0, 0)
        for (channel in channels) {
            if (visited.add(channel.id)) {
                rows.add(Row(channel, 0))
                visit(channel.id, 1)
            }
        }
        return rows
    }

    private fun orderSiblings(siblings: List<Ts3Channel>): List<Ts3Channel> {
        if (siblings.size <= 1) return siblings
        val siblingIds = siblings.mapTo(HashSet(siblings.size)) { it.id }
        val afterPredecessor = LinkedHashMap<Int, MutableList<Ts3Channel>>()
        for (channel in siblings) {
            val predecessor = if (channel.order in siblingIds && channel.order != channel.id) channel.order else 0
            afterPredecessor.getOrPut(predecessor) { ArrayList() }.add(channel)
        }
        val ordered = ArrayList<Ts3Channel>(siblings.size)
        val emitted = HashSet<Int>(siblings.size)

        fun walkChain(predecessorId: Int) {
            val nextList = afterPredecessor[predecessorId] ?: return
            for (next in nextList) {
                if (!emitted.add(next.id)) continue
                ordered.add(next)
                walkChain(next.id)
            }
        }

        walkChain(0)
        for (channel in siblings) {
            if (emitted.add(channel.id)) {
                ordered.add(channel)
                walkChain(channel.id)
            }
        }
        return ordered
    }
}

data class Ts3Participant(
    val id: Int,
    val channelId: Int,
    val nickname: String,
    val isTalking: Boolean = false,
    val isInputMuted: Boolean = false,
    val isOutputMuted: Boolean = false,
    val uniqueIdentifier: String = "",
    val isAway: Boolean = false,
    val awayMessage: String = "",
    val avatar: ServerImage.Avatar? = null,
)

data class SessionSnapshot(
    val channels: List<Ts3Channel> = emptyList(),
    val participants: List<Ts3Participant> = emptyList(),
    val ownClientId: Int? = null,
    val serverName: String? = null,
    val serverUid: VirtualServerUid? = null,
    val serverIcon: ServerImage.Icon? = null,
) {
    val currentChannelId: Int?
        get() = ownClientId?.let { id -> participants.firstOrNull { it.id == id }?.channelId }

    companion object {
        val Empty = SessionSnapshot()
    }
}

data class OwnPresence(
    val away: Boolean = false,
    val awayMessage: String = "",
    val inputMuted: Boolean = false,
    val outputMuted: Boolean = false,
)

enum class ControlStatus {
    ACCEPTED,
    REJECTED,
    BUSY,
    NOT_CONNECTED,
    STALE,
    UNSUPPORTED,
    UNKNOWN,
}

data class ControlOutcome(val status: ControlStatus)

enum class DisconnectOutcome {
    SERVER_CONFIRMED,
    TIMED_OUT,
    FAILED,
    NO_ACTIVE_SESSION,
    UNSUPPORTED,
}

class ChannelMoveNotSubmittedException(
    message: String = "Channel move was not submitted",
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

class ChannelMoveUnconfirmedException(
    message: String = "Channel move was not confirmed",
    cause: Throwable? = null,
) : IOException(message, cause)
