package io.github.ts3mobile.protocol

data class OwnPresence(
    val away: Boolean = false,
    val awayMessage: String = "",
    val inputMuted: Boolean = false,
    val outputMuted: Boolean = false,
) {
    fun valid(): Boolean = awayMessage.toByteArray(Charsets.UTF_8).size <= 256

    override fun toString() = "OwnPresence(away=$away, inputMuted=$inputMuted, outputMuted=$outputMuted, message=<redacted>)"
}

data class TalkPowerRequest(
    val requested: Boolean,
    val message: String = "",
) {
    fun valid(): Boolean = message.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES

    override fun toString(): String = "TalkPowerRequest(requested=$requested, message=<redacted>)"

    companion object {
        const val MAX_MESSAGE_BYTES = 256
    }
}

enum class ControlStatus { ACCEPTED, REJECTED, UNKNOWN, NOT_SENT, BUSY, UNSUPPORTED }

data class ControlOutcome(val status: ControlStatus, val errorCode: Int? = null)

data class ChannelDetails(
    val id: Int,
    val name: String,
    val topic: String?,
    val description: String?,
    val maxClients: Int?,
    val unlimitedClients: Boolean?,
    val neededTalkPower: Int? = null,
)

data class ChannelInfoResult(val outcome: ControlOutcome, val details: ChannelDetails? = null)

data class ClientDetails(
    val clientId: Int,
    val nickname: String,
    val version: String? = null,
    val platform: String? = null,
    val country: String? = null,
    val connectedTimeMs: Long? = null,
    val description: String? = null,
    val away: Boolean = false,
    val awayMessage: String? = null,
    val talkPower: Int? = null,
    val serverGroupIds: List<Int> = emptyList(),
    val channelGroupId: Int? = null,
) {
    override fun toString(): String = "ClientDetails(clientId=$clientId)"
}

data class ClientInfoResult(val outcome: ControlOutcome, val details: ClientDetails? = null)

internal fun TextSendOutcome.toControlOutcome() =
    when (this) {
        TextSendOutcome.Accepted -> ControlOutcome(ControlStatus.ACCEPTED)
        is TextSendOutcome.Rejected -> ControlOutcome(ControlStatus.REJECTED, errorCode)
        is TextSendOutcome.NotSent -> ControlOutcome(if (reason == TextNotSentReason.BUSY) ControlStatus.BUSY else ControlStatus.NOT_SENT)
        TextSendOutcome.Unknown -> ControlOutcome(ControlStatus.UNKNOWN)
        TextSendOutcome.Unsupported -> ControlOutcome(ControlStatus.UNSUPPORTED)
    }
