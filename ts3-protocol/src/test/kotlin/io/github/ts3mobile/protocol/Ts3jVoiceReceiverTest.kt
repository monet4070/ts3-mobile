package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ts3jVoiceReceiverTest {
    @Test fun unsupportedCodecsUseTheSameBoundedDiagnosticsAsReadFailures() {
        val failures = mutableListOf<VoicePacketReadFailureReason>()
        val frames = mutableListOf<VoiceFrame>()
        var notices = 0
        var now = 0L
        var listener: Ts3SessionListener? =
            object : Ts3SessionListener {
                override fun onStatusChanged(status: ConnectionStatus) = Unit

                override fun onSnapshotChanged(snapshot: SessionSnapshot) = Unit

                override fun onVoiceFrame(frame: VoiceFrame) {
                    frames += frame
                }

                override fun onVoicePacketReadFailure(
                    reason: VoicePacketReadFailureReason,
                    reportDiagnostic: Boolean,
                ) {
                    failures += reason
                    if (reportDiagnostic) notices++
                }
            }
        val receiver = Ts3jVoiceReceiver({ now }, {}, { _, error -> throw error }) { listener }
        val voice = PacketBody0Voice(ProtocolRole.SERVER).apply { codecData = byteArrayOf(1) }
        val whisper = PacketBody1VoiceWhisper(ProtocolRole.SERVER).apply { codecData = byteArrayOf(2) }
        val unsupported = CodecType.entries.filterNot { it == CodecType.OPUS_MUSIC || it == CodecType.OPUS_VOICE }
        repeat(1_000) {
            voice.codecType = unsupported[it % unsupported.size]
            whisper.codecType = voice.codecType
            receiver.voice(voice)
            receiver.whisper(whisper)
            now += 5_000_000_000L
        }
        assertEquals(2_000, failures.size)
        assertTrue(failures.all { it == VoicePacketReadFailureReason.UNSUPPORTED_CODEC })
        assertEquals(6, notices)
        assertTrue(frames.isEmpty())
        receiver.dropped(NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.DECRYPT_FAILED))
        assertEquals(7, notices)
        voice.codecType = CodecType.OPUS_VOICE
        whisper.codecType = CodecType.OPUS_MUSIC
        receiver.voice(voice)
        receiver.whisper(whisper)
        listener = null
        receiver.voice(voice)
        receiver.dropped(NonFatalVoicePacketReadFailure(false, VoicePacketReadFailureReason.INVALID_LENGTH))
        assertEquals(listOf(VoiceCodec.OPUS_VOICE, VoiceCodec.OPUS_MUSIC), frames.map { it.codec })
        assertEquals(2_001, failures.size)
    }
}
