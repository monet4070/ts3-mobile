use std::fmt;

pub const MAX_TEXT_INPUT_BYTES: usize = 1024;
pub const MAX_POKE_BYTES: usize = 100;
pub const MAX_AWAY_MESSAGE_BYTES: usize = 256;
pub const MAX_TALK_REQUEST_BYTES: usize = 256;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OpusCodec {
    OpusVoice,
    OpusMusic,
}

#[derive(Clone, PartialEq, Eq)]
pub struct VoiceFrame {
    pub client_id: i32,
    pub packet_id: u16,
    pub codec: OpusCodec,
    pub encoded_data: Vec<u8>,
    pub is_whisper: bool,
}

impl std::fmt::Debug for VoiceFrame {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("VoiceFrame")
            .field("codec", &self.codec)
            .field("encoded_len", &self.encoded_data.len())
            .field("is_whisper", &self.is_whisper)
            .finish_non_exhaustive()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum TextTarget {
    Channel,
    Private {
        client_id: i32,
        expected_uid: Option<String>,
    },
}

impl fmt::Debug for TextTarget {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Channel => f.write_str("TextTarget::Channel"),
            Self::Private {
                client_id,
                expected_uid,
            } => f
                .debug_struct("TextTarget::Private")
                .field("client_id", client_id)
                .field("has_expected_uid", &expected_uid.is_some())
                .finish(),
        }
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct TextMessageEvent {
    pub target_mode: i32,
    pub invoker_id: i32,
    pub invoker_name: String,
    pub invoker_uid: String,
    pub target_client_id: Option<i32>,
    pub message: String,
}

impl fmt::Debug for TextMessageEvent {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TextMessageEvent")
            .field("target_mode", &self.target_mode)
            .field("invoker_id", &self.invoker_id)
            .field("message_len", &self.message.len())
            .finish()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct PokeEvent {
    pub invoker_id: i32,
    pub invoker_name: String,
    pub invoker_uid: String,
    pub message: String,
}

impl fmt::Debug for PokeEvent {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("PokeEvent")
            .field("invoker_id", &self.invoker_id)
            .field("message_len", &self.message.len())
            .finish()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TextNotSentReason {
    Busy,
    SessionChanged,
    InvalidInput,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TextSendOutcome {
    Accepted,
    Rejected { error_code: Option<i32> },
    NotSent { reason: TextNotSentReason },
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ControlStatus {
    Accepted,
    Rejected,
    Unknown,
    NotSent,
    Busy,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ControlOutcome {
    pub status: ControlStatus,
    pub error_code: Option<i32>,
}

impl From<TextSendOutcome> for ControlOutcome {
    fn from(value: TextSendOutcome) -> Self {
        match value {
            TextSendOutcome::Accepted => Self {
                status: ControlStatus::Accepted,
                error_code: None,
            },
            TextSendOutcome::Rejected { error_code } => Self {
                status: ControlStatus::Rejected,
                error_code,
            },
            TextSendOutcome::NotSent {
                reason: TextNotSentReason::Busy,
            } => Self {
                status: ControlStatus::Busy,
                error_code: None,
            },
            TextSendOutcome::NotSent { .. } => Self {
                status: ControlStatus::NotSent,
                error_code: None,
            },
            TextSendOutcome::Unknown => Self {
                status: ControlStatus::Unknown,
                error_code: None,
            },
        }
    }
}

#[derive(Clone, Default, PartialEq, Eq)]
pub struct OwnPresence {
    pub away: bool,
    pub away_message: String,
    pub input_muted: bool,
    pub output_muted: bool,
}

impl fmt::Debug for OwnPresence {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("OwnPresence")
            .field("away", &self.away)
            .field("away_message_len", &self.away_message.len())
            .field("input_muted", &self.input_muted)
            .field("output_muted", &self.output_muted)
            .finish()
    }
}

impl OwnPresence {
    pub fn is_valid(&self) -> bool {
        self.away_message.len() <= MAX_AWAY_MESSAGE_BYTES
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct TalkPowerRequest {
    pub requested: bool,
    pub message: String,
}

impl fmt::Debug for TalkPowerRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TalkPowerRequest")
            .field("requested", &self.requested)
            .field("message_len", &self.message.len())
            .finish()
    }
}

impl TalkPowerRequest {
    pub fn is_valid(&self) -> bool {
        self.message.len() <= MAX_TALK_REQUEST_BYTES
    }
}

pub(crate) fn bounded_text(input: &str, max_bytes: usize) -> String {
    if input.len() <= max_bytes {
        return input.to_string();
    }
    let mut end = max_bytes;
    while end > 0 && !input.is_char_boundary(end) {
        end -= 1;
    }
    input[..end].to_string()
}
