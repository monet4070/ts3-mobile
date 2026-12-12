package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.util.Ts3String
import java.util.concurrent.atomic.AtomicReference

internal class Ts3jControlCommands(private val commands: Ts3jTextCommands) {
    fun updateAvatarFlag(
        version: String,
        canSubmit: () -> Boolean,
    ): TextSendOutcome =
        commands.execute(
            SingleCommand("clientupdate", ProtocolRole.CLIENT, escapedParameter("client_flag_avatar", version)),
            5_000,
            canSubmit,
        )

    fun virtualServerUid(
        clientId: Int,
        canSubmit: () -> Boolean,
    ): VirtualServerUid? {
        val uid = AtomicReference<VirtualServerUid?>()
        val outcome =
            commands.execute(SingleCommand("whoami", ProtocolRole.CLIENT), 1_500, canSubmit) { response ->
                val row = response.singleOrNull()
                if (row?.parameters?.firstOrNull { it.name == "client_id" }?.value?.toIntOrNull() == clientId) {
                    val advertised = row.parameters.firstOrNull { it.name == "virtualserver_unique_identifier" }?.value
                    uid.set(advertised?.let(VirtualServerUid::parse))
                }
            }
        return uid.get().takeIf { outcome == TextSendOutcome.Accepted && canSubmit() }
    }

    fun updatePresence(
        presence: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!presence.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val command =
            SingleCommand(
                "clientupdate",
                ProtocolRole.CLIENT,
                CommandSingleParameter("client_away", if (presence.away) "1" else "0"),
                escapedParameter("client_away_message", if (presence.away) presence.awayMessage else ""),
                CommandSingleParameter("client_input_muted", if (presence.inputMuted) "1" else "0"),
                CommandSingleParameter("client_output_muted", if (presence.outputMuted) "1" else "0"),
            )
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    fun updateTalkPowerRequest(
        request: TalkPowerRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val command =
            SingleCommand(
                "clientupdate",
                ProtocolRole.CLIENT,
                CommandSingleParameter("client_talk_request", if (request.requested) "1" else "0"),
                escapedParameter("client_talk_request_msg", if (request.requested) request.message else ""),
            )
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    fun channelInfo(
        channelId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ChannelInfoResult {
        if (channelId <= 0) return ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val details = AtomicReference<ChannelDetails?>()
        val outcome =
            commands.execute(
                SingleCommand(
                    "channelinfo",
                    ProtocolRole.CLIENT,
                    CommandSingleParameter("cid", channelId.toString()),
                ),
                timeoutMs,
                canSubmit,
            ) { response ->
                val rows = response.toList()
                if (rows.size == 1) {
                    val values = rows.single().parameters.associate { it.name to it.value }
                    if (values["cid"] == null || values["cid"]?.toIntOrNull() == channelId) {
                        details.set(values.toChannelDetails(channelId))
                    }
                }
            }.toControlOutcome()
        return if (outcome.status == ControlStatus.ACCEPTED && details.get() == null) {
            ChannelInfoResult(ControlOutcome(ControlStatus.UNKNOWN))
        } else {
            ChannelInfoResult(outcome, if (outcome.status == ControlStatus.ACCEPTED) details.get() else null)
        }
    }

    fun clientInfo(
        clientId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ClientInfoResult {
        if (clientId <= 0) return ClientInfoResult(ControlOutcome(ControlStatus.NOT_SENT))
        val details = AtomicReference<ClientDetails?>()
        val outcome =
            commands.execute(
                SingleCommand(
                    "clientinfo",
                    ProtocolRole.CLIENT,
                    CommandSingleParameter("clid", clientId.toString()),
                ),
                timeoutMs,
                canSubmit,
            ) { response ->
                val rows = response.toList()
                if (rows.size == 1) {
                    val values = rows.single().parameters.associate { it.name to it.value }
                    if (values["clid"] == null || values["clid"]?.toIntOrNull() == clientId) {
                        details.set(values.toClientDetails(clientId))
                    }
                }
            }.toControlOutcome()
        return if (outcome.status == ControlStatus.ACCEPTED && details.get() == null) {
            ClientInfoResult(ControlOutcome(ControlStatus.UNKNOWN))
        } else {
            ClientInfoResult(outcome, if (outcome.status == ControlStatus.ACCEPTED) details.get() else null)
        }
    }
}

internal fun Map<String, String>.toChannelDetails(id: Int) =
    ChannelDetails(
        id,
        get("channel_name").orEmpty().boundedText(512),
        get("channel_topic")?.boundedText(1024),
        get("channel_description")?.boundedText(16 * 1024),
        get("channel_maxclients")?.toIntOrNull()?.takeIf { it >= 0 },
        get("channel_flag_maxclients_unlimited")?.let {
            when (it) {
                "0" -> false
                "1" -> true
                else -> null
            }
        },
        get("channel_needed_talk_power")?.toIntOrNull()?.takeIf { it >= 0 },
    )

internal fun Map<String, String>.toClientDetails(id: Int) =
    ClientDetails(
        clientId = id,
        nickname = get("client_nickname").orEmpty().boundedText(256),
        version = get("client_version")?.boundedText(256)?.takeIf { it.isNotBlank() },
        platform = get("client_platform")?.boundedText(128)?.takeIf { it.isNotBlank() },
        country = get("client_country")?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } },
        connectedTimeMs = get("connection_connected_time")?.toLongOrNull()?.takeIf { it >= 0L },
        description = get("client_description")?.boundedText(512)?.takeIf { it.isNotBlank() },
        away = get("client_away") == "1",
        awayMessage = get("client_away_message")?.boundedText(256)?.takeIf { it.isNotBlank() },
        talkPower = get("client_talk_power")?.toIntOrNull(),
        serverGroupIds = get("client_servergroups").parseGroupIdList(),
        channelGroupId = get("client_channel_group_id")?.toIntOrNull()?.takeIf { it > 0 },
    )

private fun escapedParameter(
    name: String,
    content: String,
): CommandSingleParameter =
    object : CommandSingleParameter(name, content) {
        override fun toString(): String = name + "=" + Ts3String.escape(value)
    }
