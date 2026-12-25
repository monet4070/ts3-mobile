use super::WireCodec;
use crate::{
    datagram::MAX_STANDARD_DATAGRAM,
    packet::{
        decode_server_voice_body, header_flags, IncomingVoicePacket, PacketType, ServerHeader,
        MAX_BUNDLE_DATAGRAM, SERVER_HEADER_LEN, SHORT_VOICE_BODY,
    },
    WireError,
};

const MARKER_MISMATCH: &str = "voice session marker mismatch";
const INVALID_LENGTH: &str = "invalid voice datagram length";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VoiceReadFailure {
    AuthenticationFailed,
    SessionMarkerMismatch,
    MalformedBody,
    UnsupportedCodec,
}

impl VoiceReadFailure {
    /// Map only errors from the voice decoder. Preserve the public wire error for
    /// direct codec callers and send fixed, non-sensitive reasons to listeners.
    pub(crate) fn decode_error_reason(error: &WireError) -> &'static str {
        let failure = match error {
            WireError::Crypto(_) => Self::AuthenticationFailed,
            WireError::InvalidPacket(MARKER_MISMATCH) => Self::SessionMarkerMismatch,
            WireError::InvalidPacket(SHORT_VOICE_BODY | INVALID_LENGTH) => Self::MalformedBody,
            _ => return "voice_malformed",
        };
        match failure {
            Self::AuthenticationFailed => "voice_decrypt_failed",
            Self::SessionMarkerMismatch => "voice_session_marker_mismatch",
            Self::MalformedBody => "voice_invalid_length",
            Self::UnsupportedCodec => "unsupported_codec",
        }
    }
}

impl WireCodec {
    pub(super) fn decode_voice_packet(
        &mut self,
        header: ServerHeader,
        body_wire: &[u8],
    ) -> Result<IncomingVoicePacket, WireError> {
        let is_whisper = header.packet_type == PacketType::VoiceWhisper;
        let encrypted = header.flags & header_flags::UNENCRYPTED == 0;
        if body_wire.len() > MAX_BUNDLE_DATAGRAM - SERVER_HEADER_LEN {
            return Err(WireError::InvalidPacket(INVALID_LENGTH));
        }
        if !encrypted && header.mac != self.cipher.fake_mac() {
            return Err(WireError::InvalidPacket(MARKER_MISMATCH));
        }

        let counter = if is_whisper {
            &mut self.rx_whisper
        } else {
            &mut self.rx_voice
        };
        let (generation, plain) = if encrypted {
            let (generation, bytes) = counter.decrypt(
                &self.cipher,
                header.packet_type as u8,
                header.packet_id,
                &header.mac,
                &header.aad_bytes(),
                body_wire,
            )?;
            (generation, std::borrow::Cow::Owned(bytes))
        } else {
            (counter.generation(), std::borrow::Cow::Borrowed(body_wire))
        };
        let voice = decode_server_voice_body(header.flags, is_whisper, &plain)?;
        // The larger receive buffer is exclusively for validated legacy bundles.
        // Reject malformed or oversized input before advancing either sequence.
        if body_wire.len() > MAX_STANDARD_DATAGRAM - SERVER_HEADER_LEN
            && voice.legacy_bundle_width(header.flags).is_none()
        {
            return Err(WireError::InvalidPacket(INVALID_LENGTH));
        }
        counter.accept(header.packet_id, generation, encrypted);
        Ok(voice)
    }
}
