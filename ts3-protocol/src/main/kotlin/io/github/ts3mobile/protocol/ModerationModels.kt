package io.github.ts3mobile.protocol

enum class KickScope(val wireReasonId: Int) {
    CHANNEL(4),
    SERVER(5),
}

data class MoveClientRequest(
    val clientId: Int,
    val targetChannelId: Int,
    val channelPassword: String = "",
) {
    fun valid(): Boolean = clientId > 0 && targetChannelId > 0 && channelPassword.toByteArray(Charsets.UTF_8).size <= 1_024

    override fun toString(): String = "MoveClientRequest(clientId=$clientId, targetChannelId=$targetChannelId, password=<redacted>)"
}

data class TalkerGrantRequest(
    val clientId: Int,
    val grant: Boolean,
) {
    fun valid(): Boolean = clientId > 0
}

data class KickClientRequest(
    val clientId: Int,
    val scope: KickScope,
    val reason: String = "",
) {
    fun valid(): Boolean = clientId > 0 && reason.toByteArray(Charsets.UTF_8).size <= MAX_REASON_BYTES

    override fun toString(): String = "KickClientRequest(clientId=$clientId, scope=$scope, reason=<redacted>)"

    companion object {
        const val MAX_REASON_BYTES = 80
    }
}

data class CreateChannelRequest(
    val name: String,
    val parentChannelId: Int = 0,
    val password: String = "",
    val topic: String = "",
    val neededTalkPower: Int = 0,
) {
    fun normalized(): CreateChannelRequest = copy(name = name.trim(), topic = topic.trim())

    fun valid(): Boolean {
        val clean = normalized()
        return clean.name.isNotEmpty() &&
            clean.name.length <= MAX_NAME_CHARS &&
            clean.name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES &&
            clean.parentChannelId >= 0 &&
            clean.password.toByteArray(Charsets.UTF_8).size <= 1_024 &&
            clean.topic.toByteArray(Charsets.UTF_8).size <= MAX_TOPIC_BYTES &&
            clean.neededTalkPower in 0..10_000
    }

    override fun toString(): String =
        "CreateChannelRequest(parentChannelId=$parentChannelId, hasPassword=${password.isNotEmpty()}, neededTalkPower=$neededTalkPower)"

    companion object {
        const val MAX_NAME_CHARS = 40
        const val MAX_NAME_BYTES = 120
        const val MAX_TOPIC_BYTES = 255
    }
}

object Ts3ModerationErrors {
    const val CLIENT_INVALID_ID = 512
    const val CHANNEL_INVALID_ID = 768
    const val CHANNEL_NAME_IN_USE = 771
    const val CHANNEL_MAXCLIENTS_REACHED = 777
    const val INVALID_CHANNEL_PASSWORD = 781
    const val INSUFFICIENT_PERMISSIONS = 2568
}
