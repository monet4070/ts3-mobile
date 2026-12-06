package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.command.CommandProcessException
import com.github.manevolent.ts3j.command.MultiCommand
import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandOption
import com.github.manevolent.ts3j.command.parameter.CommandParameter
import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.handler.PacketHandler
import com.github.manevolent.ts3j.protocol.packet.handler.client.LocalClientHandlerRetrievingData
import com.github.manevolent.ts3j.protocol.socket.client.AbstractTeamspeakClientSocket
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import com.github.manevolent.ts3j.util.Ts3String
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class StateAwareTeamspeakClientSocket : LocalTeamspeakClientSocket() {
    private val handshakeRejection = AtomicReference<Throwable?>(null)
    private val serverLeaveLatch = CountDownLatch(1)
    private val initServerMap = ConcurrentHashMap<String, String>()

    @Volatile
    internal var voiceFrameCallback: ((VoiceFrame) -> Unit)? = null

    init {
        setVoiceHandler { body: PacketBody0Voice? ->
            val payload = body?.codecData ?: return@setVoiceHandler
            if (payload.isEmpty()) return@setVoiceHandler
            voiceFrameCallback?.invoke(
                VoiceFrame(
                    clientId = body.clientId,
                    packetId = body.packetId,
                    codec = body.codecType.toVoiceCodec(),
                    encodedData = payload.copyOf(),
                    isWhisper = false,
                ),
            )
        }
        setWhisperHandler { body: PacketBody1VoiceWhisper? ->
            val payload = body?.codecData ?: return@setWhisperHandler
            if (payload.isEmpty()) return@setWhisperHandler
            voiceFrameCallback?.invoke(
                VoiceFrame(
                    clientId = body.clientId,
                    packetId = body.packetId,
                    codec = body.codecType.toVoiceCodec(),
                    encodedData = payload.copyOf(),
                    isWhisper = true,
                ),
            )
        }
    }

    fun takeHandshakeRejection(): Throwable? = handshakeRejection.get()

    internal fun recordHandshakeRejection(error: Throwable) {
        handshakeRejection.compareAndSet(null, error)
    }

    internal fun recordInitServerMetadata(fields: Map<String, String>) {
        initServerMap.putAll(fields)
    }

    internal fun initServerMetadata(): Map<String, String> = HashMap(initServerMap)

    internal fun markServerConfirmedLeave() {
        serverLeaveLatch.countDown()
    }

    internal fun awaitServerConfirmedLeave(timeoutMs: Long): Boolean =
        serverLeaveLatch.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)

    public override fun getHandlerClass(state: ClientConnectionState): Class<out PacketHandler> {
        if (state == ClientConnectionState.RETRIEVING_DATA) {
            return Ts3jHandshakeReplyHandler::class.java
        }
        return super.getHandlerClass(state)
    }

    override fun close() {
        try {
            super.close()
        } catch (_: NullPointerException) {
            // LocalTeamspeakClientSocket.close() dereferences its internal DatagramSocket when never connected.
        }
    }

    override fun process(
        client: AbstractTeamspeakClientSocket?,
        command: SingleCommand,
    ) {
        when (command.name) {
            "initserver" -> {
                recordInitServerMetadata(command.toParameterMap())
            }
            "notifyclientleftview" -> {
                val ownId = runCatching { clientId }.getOrDefault(-1)
                val leftId = command.get("clid")?.value?.toIntOrNull()
                if (ownId > 0 && leftId == ownId) {
                    markServerConfirmedLeave()
                }
            }
        }
        super.process(client, command)
    }

    internal fun executeSingleCommand(
        name: String,
        parameters: List<Pair<String, String>> = emptyList(),
        options: List<String> = emptyList(),
        timeoutMs: Long = 5_000L,
    ): List<Map<String, String>> {
        val parts = ArrayList<CommandParameter>(parameters.size + options.size)
        for ((key, value) in parameters) {
            parts.add(NonTrimmingCommandParameter(key, value))
        }
        for (option in options) {
            parts.add(CommandOption(option))
        }
        val command = SingleCommand(name, ProtocolRole.CLIENT, parts)
        val response = executeCommand(command)
        val rawRows =
            try {
                @Suppress("UNCHECKED_CAST")
                response.get(timeoutMs.coerceAtLeast(100L)) as? Iterable<SingleCommand>
            } catch (exec: ExecutionException) {
                throw exec.cause ?: exec
            }
        if (rawRows == null) return emptyList()
        return rawRows.map { it.toParameterMap() }
    }
}

class Ts3jHandshakeReplyHandler(
    private val stateSocket: StateAwareTeamspeakClientSocket,
) : LocalClientHandlerRetrievingData(stateSocket) {
    override fun handleCommand(command: MultiCommand) {
        for (sub in command.simplify()) {
            when (sub.name) {
                "initserver" -> stateSocket.recordInitServerMetadata(sub.toParameterMap())
                "error" -> {
                    val map = sub.toParameterMap()
                    val errorId = map["id"]?.toIntOrNull() ?: 0
                    if (errorId != 0) {
                        stateSocket.recordHandshakeRejection(CommandException(map["msg"] ?: "Handshake error", errorId))
                    }
                }
            }
        }
        try {
            super.handleCommand(command)
        } catch (error: CommandException) {
            stateSocket.recordHandshakeRejection(error)
            throw error
        } catch (error: CommandProcessException) {
            stateSocket.recordHandshakeRejection(error)
            throw error
        }
    }
}

internal class NonTrimmingCommandParameter(
    private val paramName: String,
    private var rawValue: String,
) : CommandParameter {
    override fun getName(): String = paramName

    override fun getValue(): String = rawValue

    override fun set(value: String?) {
        rawValue = value.orEmpty()
    }

    override fun set(value: Boolean) {
        rawValue = if (value) "1" else "0"
    }

    override fun set(value: Byte) {
        rawValue = value.toString()
    }

    override fun set(value: Short) {
        rawValue = value.toString()
    }

    override fun set(value: Char) {
        rawValue = value.toString()
    }

    override fun set(value: Int) {
        rawValue = value.toString()
    }

    override fun set(value: Long) {
        rawValue = value.toString()
    }

    override fun set(value: Float) {
        rawValue = value.toString()
    }

    override fun set(value: Double) {
        rawValue = value.toString()
    }

    override fun set(value: ByteArray?) {
        rawValue = value?.toString(Charsets.UTF_8).orEmpty()
    }

    override fun toString(): String = "$paramName=${Ts3String.escape(rawValue)}"
}

internal fun SingleCommand.toParameterMap(): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    for (param in parameters) {
        if (param is CommandParameter) {
            val key = param.name ?: continue
            map[key] = param.value.orEmpty()
        }
    }
    return map
}

internal class TalkspurtMicrophone(
    private val source: EncodedVoiceSource,
    private val timing: VoiceTimingCollector,
) : Microphone {
    override fun isReady(): Boolean = source.isReady()

    override fun getCodec(): CodecType = CodecType.OPUS_VOICE

    override fun provide(): ByteArray {
        val frame =
            if (source is TimedEncodedVoiceSource) {
                source.pollTimedEncodedFrame()?.bytes
            } else {
                source.pollEncodedFrame()
            }
        if (frame == null) {
            if (source.isReady()) timing.recordEmptyUplinkRead()
            return EMPTY_FRAME
        }
        return frame
    }

    private companion object {
        val EMPTY_FRAME = ByteArray(0)
    }
}

internal fun CodecType?.toVoiceCodec(): VoiceCodec =
    when (this) {
        CodecType.SPEEX_NARROWBAND -> VoiceCodec.SPEEX_NARROWBAND
        CodecType.SPEEX_WIDEBAND -> VoiceCodec.SPEEX_WIDEBAND
        CodecType.SPEEX_ULTRA_WIDEBAND -> VoiceCodec.SPEEX_ULTRAWIDEBAND
        CodecType.CELT_MONO -> VoiceCodec.CELT_MONO
        CodecType.OPUS_MUSIC -> VoiceCodec.OPUS_MUSIC
        CodecType.OPUS_VOICE,
        CodecType.RAW,
        null,
        -> VoiceCodec.OPUS_VOICE
    }
