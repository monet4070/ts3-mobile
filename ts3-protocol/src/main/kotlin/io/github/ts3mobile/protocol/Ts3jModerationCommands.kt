package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.util.Ts3Crypt
import com.github.manevolent.ts3j.util.Ts3String

internal class Ts3jModerationCommands(private val commands: Ts3jTextCommands) {
    fun moveClient(
        request: MoveClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val params =
            buildList {
                add(CommandSingleParameter("clid", request.clientId.toString()))
                add(CommandSingleParameter("cid", request.targetChannelId.toString()))
                if (request.channelPassword.isNotEmpty()) {
                    add(escapedParameter("cpw", Ts3Crypt.hashPassword(request.channelPassword)))
                }
            }
        val command = SingleCommand("clientmove", ProtocolRole.CLIENT, *params.toTypedArray())
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    fun setClientTalker(
        request: TalkerGrantRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val command =
            SingleCommand(
                "clientedit",
                ProtocolRole.CLIENT,
                CommandSingleParameter("clid", request.clientId.toString()),
                CommandSingleParameter("client_is_talker", if (request.grant) "1" else "0"),
            )
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    fun kickClient(
        request: KickClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val params =
            buildList {
                add(CommandSingleParameter("clid", request.clientId.toString()))
                add(CommandSingleParameter("reasonid", request.scope.wireReasonId.toString()))
                if (request.reason.isNotEmpty()) {
                    add(escapedParameter("reasonmsg", request.reason))
                }
            }
        val command = SingleCommand("clientkick", ProtocolRole.CLIENT, *params.toTypedArray())
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    fun createTemporaryChannel(
        request: CreateChannelRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        if (!request.valid()) return ControlOutcome(ControlStatus.NOT_SENT)
        val clean = request.normalized()
        val params =
            buildList {
                add(escapedParameter("channel_name", clean.name))
                add(CommandSingleParameter("channel_flag_permanent", "0"))
                add(CommandSingleParameter("channel_flag_semi_permanent", "0"))
                if (clean.parentChannelId > 0) {
                    add(CommandSingleParameter("cpid", clean.parentChannelId.toString()))
                }
                if (clean.password.isNotEmpty()) {
                    add(escapedParameter("channel_password", Ts3Crypt.hashPassword(clean.password)))
                }
                if (clean.topic.isNotEmpty()) {
                    add(escapedParameter("channel_topic", clean.topic))
                }
                if (clean.neededTalkPower > 0) {
                    add(CommandSingleParameter("channel_needed_talk_power", clean.neededTalkPower.toString()))
                }
            }
        val command = SingleCommand("channelcreate", ProtocolRole.CLIENT, *params.toTypedArray())
        return commands.execute(command, timeoutMs, canSubmit).toControlOutcome()
    }

    private fun escapedParameter(
        name: String,
        content: String,
    ): CommandSingleParameter =
        object : CommandSingleParameter(name, content) {
            override fun toString(): String = name + "=" + Ts3String.escape(value)
        }
}
