package io.github.ts3mobile.app.settings

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** One form snapshot; values must never be included in logs or diagnostics. */
data class RememberedConnection(
    val host: String,
    val port: String,
    val nickname: String,
    val password: String,
    val identityProfileId: String? = null,
    val defaultChannelId: Int? = null,
) {
    override fun toString(): String = "RememberedConnection(<redacted>)"
}

internal object RememberedConnectionCodec {
    private val profileIdPattern = Regex("[a-zA-Z0-9-]{1,64}")

    fun encode(value: RememberedConnection): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                val version =
                    when {
                        value.defaultChannelId != null -> 3
                        value.identityProfileId != null -> 2
                        else -> 1
                    }
                output.writeInt(version)
                listOf(value.host, value.port, value.nickname, value.password).forEach(output::writeUTF)
                when (version) {
                    2 -> output.writeUTF(requireNotNull(value.identityProfileId))
                    3 -> {
                        val profileId = value.identityProfileId
                        output.writeBoolean(profileId != null)
                        if (profileId != null) output.writeUTF(profileId)
                        output.writeInt(requireNotNull(value.defaultChannelId))
                    }
                }
            }
            bytes.toByteArray()
        }

    fun decode(bytes: ByteArray): RememberedConnection =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version in 1..3) { "Unsupported connection settings version" }
            val host = input.readUTF()
            val port = input.readUTF()
            val nickname = input.readUTF()
            val password = input.readUTF()
            val profileId =
                when (version) {
                    2 -> input.readUTF().also { require(profileIdPattern.matches(it)) }
                    3 -> if (input.readBoolean()) input.readUTF().also { require(profileIdPattern.matches(it)) } else null
                    else -> null
                }
            val defaultChannelId =
                if (version == 3) {
                    input.readInt().also { require(it > 0) { "Invalid remembered default channel" } }
                } else {
                    null
                }
            val result = RememberedConnection(host, port, nickname, password, profileId, defaultChannelId)
            require(input.available() == 0) { "Unexpected connection settings content" }
            result
        }
}
