package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper

/** One socket owns both callbacks. Resolve the active listener again on every delivery. */
internal class Ts3jVoiceReceiver(
    clockNanos: () -> Long,
    private val log: (String) -> Unit,
    private val logFailure: (String, Throwable) -> Unit,
    private val currentListener: () -> Ts3SessionListener?,
) {
    private val diagnostics = VoiceReadFailureLogGate(clockNanos)

    fun dropped(failure: NonFatalVoicePacketReadFailure) {
        val target = currentListener() ?: return
        val count = diagnostics.recordAndShouldReport(failure.reason)
        if (count != null) {
            val kind = if (failure.isWhisper) "whisper" else "voice"
            log("dropped $kind packet, reason=${failure.reason.name}, count=$count")
        }
        try {
            target.onVoicePacketReadFailure(failure.reason, reportDiagnostic = count != null)
        } catch (error: RuntimeException) {
            // An exception escaping the reader callback terminates its receive loop.
            if (count != null) logFailure("voice diagnostic callback rejected", error)
        }
    }

    fun voice(packet: PacketBody0Voice) = forward(packet.clientId, packet.packetId, packet.codecType, packet.codecData, false)

    fun whisper(packet: PacketBody1VoiceWhisper) = forward(packet.clientId, packet.packetId, packet.codecType, packet.codecData, true)

    private fun forward(
        clientId: Int,
        packetId: Int,
        codecType: CodecType,
        payload: ByteArray,
        whisper: Boolean,
    ) {
        val codec =
            when (codecType) {
                CodecType.OPUS_VOICE -> VoiceCodec.OPUS_VOICE
                CodecType.OPUS_MUSIC -> VoiceCodec.OPUS_MUSIC
                else -> {
                    if (payload.isNotEmpty()) {
                        dropped(NonFatalVoicePacketReadFailure(whisper, VoicePacketReadFailureReason.UNSUPPORTED_CODEC))
                    }
                    return
                }
            }
        val target = currentListener() ?: return
        try {
            target.onVoiceFrame(VoiceFrame(clientId, packetId, codec, payload.copyOf(), whisper))
        } catch (error: RuntimeException) {
            logFailure(if (whisper) "whisper callback rejected" else "voice callback rejected", error)
        }
    }
}
