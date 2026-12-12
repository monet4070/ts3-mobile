package io.github.ts3mobile.protocol

data class ServerConfig(
    val host: String,
    val port: Int = 9987,
    val nickname: String,
    val password: String = "",
    val defaultChannelId: Int? = null,
    val channelPassword: String = "",
) {
    fun normalized(): ServerConfig =
        copy(
            host = host.trim(),
            nickname = nickname.trim(),
        )

    fun validationError(): String? =
        when {
            host.trim().isEmpty() -> "Server address is required"
            defaultChannelId != null && defaultChannelId <= 0 -> "Invalid default channel ID"
            port !in 1..65535 -> "Port must be between 1 and 65535"
            nickname.trim().length !in 3..30 -> "Nickname must contain 3 to 30 characters"
            else -> null
        }
}

enum class ConnectionPhase {
    DISCONNECTED,
    CONNECTING,
    RECONNECTING,
    CONNECTED,
    DISCONNECTING,
    ERROR,
}

data class ConnectionStatus(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val detail: String? = null,
    val retryable: Boolean = false,
    /**
     * Closed classification of the failure when the producer could classify it.
     * Defaults to [ConnectionFailureCategory.UNCLASSIFIED] so every existing
     * construction stays source-compatible.
     */
    val category: ConnectionFailureCategory = ConnectionFailureCategory.UNCLASSIFIED,
)

data class Ts3Channel(
    val id: Int,
    val parentId: Int,
    val orderAfterId: Int,
    val name: String,
    val clientCount: Int,
    val hasPassword: Boolean,
    val isDefault: Boolean,
    val topic: String? = null,
    val maxClients: Int? = null,
    val unlimitedClients: Boolean? = null,
    val icon: ServerImage.Icon? = null,
    val neededTalkPower: Int = 0,
)

data class Ts3Participant(
    val id: Int,
    val channelId: Int,
    val nickname: String,
    val isTalking: Boolean,
    val isInputMuted: Boolean,
    val isOutputMuted: Boolean,
    val uniqueIdentifier: String = "",
    val isAway: Boolean = false,
    val awayMessage: String = "",
    val avatar: ServerImage.Avatar? = null,
    val isPrioritySpeaker: Boolean = false,
    val talkPower: Int = 0,
    val isTalker: Boolean = false,
    val talkRequest: Boolean = false,
    val talkRequestMessage: String = "",
    val serverGroupIds: List<Int> = emptyList(),
    val channelGroupId: Int? = null,
)

data class SessionSnapshot(
    val channels: List<Ts3Channel> = emptyList(),
    val participants: List<Ts3Participant> = emptyList(),
    val ownClientId: Int? = null,
    val serverIcon: ServerImage.Icon? = null,
    val serverUid: VirtualServerUid? = null,
    val welcomeMessage: String? = null,
    val serverGroupIcons: Map<Int, GroupIconRef> = emptyMap(),
    val channelGroupIcons: Map<Int, GroupIconRef> = emptyMap(),
    val serverGroups: Map<Int, Ts3GroupInfo> = emptyMap(),
    val channelGroups: Map<Int, Ts3GroupInfo> = emptyMap(),
) {
    val currentChannelId: Int?
        get() = participants.firstOrNull { it.id == ownClientId }?.channelId

    companion object {
        val Empty = SessionSnapshot()
    }
}

data class ChannelRow(
    val channel: Ts3Channel,
    val depth: Int,
)
