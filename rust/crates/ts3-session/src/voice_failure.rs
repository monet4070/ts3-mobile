/// Closed classification of single-packet voice/whisper read failures matching
/// Android's `VoicePacketReadFailureReason` diagnostic codes.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum VoicePacketReadFailureReason {
    Other,
    DecryptFailed,
    InvalidFlags,
    InvalidLength,
    UnsupportedCodec,
    SessionMarkerMismatch,
}

impl VoicePacketReadFailureReason {
    pub fn diagnostic_code(self) -> u64 {
        match self {
            Self::Other => 0,
            Self::DecryptFailed => 1,
            Self::InvalidFlags => 2,
            Self::InvalidLength => 3,
            Self::UnsupportedCodec => 4,
            Self::SessionMarkerMismatch => 5,
        }
    }

    pub fn from_wire_reason(reason: &str) -> Self {
        let lower = reason.to_ascii_lowercase();
        if lower.contains("marker") {
            Self::SessionMarkerMismatch
        } else if lower.contains("decrypt") || lower.contains("auth") {
            Self::DecryptFailed
        } else if lower.contains("flag") || lower.contains("fragment") {
            Self::InvalidFlags
        } else if lower.contains("length") || lower.contains("short") || lower.contains("truncat") {
            Self::InvalidLength
        } else if lower.contains("codec") {
            Self::UnsupportedCodec
        } else {
            Self::Other
        }
    }
}
