use ts3_session::{
    ControlOutcome, ControlStatus, OpusCodec, OwnPresence, PokeEvent, TalkPowerRequest,
    TextMessageEvent, TextNotSentReason, TextSendOutcome, TextTarget, VoiceFrame, VoiceSubmission,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiOpusCodec {
    OpusVoice,
    OpusMusic,
}

impl From<OpusCodec> for FfiOpusCodec {
    fn from(v: OpusCodec) -> Self {
        match v {
            OpusCodec::OpusVoice => Self::OpusVoice,
            OpusCodec::OpusMusic => Self::OpusMusic,
        }
    }
}

impl From<FfiOpusCodec> for OpusCodec {
    fn from(v: FfiOpusCodec) -> Self {
        match v {
            FfiOpusCodec::OpusVoice => Self::OpusVoice,
            FfiOpusCodec::OpusMusic => Self::OpusMusic,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiVoiceFrame {
    pub client_id: i32,
    pub packet_id: u16,
    pub codec: FfiOpusCodec,
    pub encoded_data: Vec<u8>,
    pub is_whisper: bool,
}

impl std::fmt::Debug for FfiVoiceFrame {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiVoiceFrame")
            .field("codec", &self.codec)
            .field("encoded_len", &self.encoded_data.len())
            .field("is_whisper", &self.is_whisper)
            .finish_non_exhaustive()
    }
}

impl From<VoiceFrame> for FfiVoiceFrame {
    fn from(v: VoiceFrame) -> Self {
        Self {
            client_id: v.client_id,
            packet_id: v.packet_id,
            codec: v.codec.into(),
            encoded_data: v.encoded_data,
            is_whisper: v.is_whisper,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiVoiceSubmission {
    Queued,
    Busy,
    Closed,
}

impl From<VoiceSubmission> for FfiVoiceSubmission {
    fn from(result: VoiceSubmission) -> Self {
        match result {
            VoiceSubmission::Queued => Self::Queued,
            VoiceSubmission::Busy => Self::Busy,
            VoiceSubmission::Closed => Self::Closed,
        }
    }
}

#[derive(Clone, uniffi::Enum)]
pub enum FfiTextTarget {
    Channel,
    Private {
        client_id: i32,
        expected_uid: Option<String>,
    },
}

impl std::fmt::Debug for FfiTextTarget {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Channel => f.write_str("FfiTextTarget::Channel"),
            Self::Private {
                client_id,
                expected_uid,
            } => f
                .debug_struct("FfiTextTarget::Private")
                .field("client_id", client_id)
                .field("has_expected_uid", &expected_uid.is_some())
                .finish(),
        }
    }
}

impl From<FfiTextTarget> for TextTarget {
    fn from(v: FfiTextTarget) -> Self {
        match v {
            FfiTextTarget::Channel => Self::Channel,
            FfiTextTarget::Private {
                client_id,
                expected_uid,
            } => Self::Private {
                client_id,
                expected_uid,
            },
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiTextMessageEvent {
    pub target_mode: i32,
    pub invoker_id: i32,
    pub invoker_name: String,
    pub invoker_uid: String,
    pub target_client_id: Option<i32>,
    pub message: String,
}

impl std::fmt::Debug for FfiTextMessageEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiTextMessageEvent")
            .finish_non_exhaustive()
    }
}

impl From<TextMessageEvent> for FfiTextMessageEvent {
    fn from(v: TextMessageEvent) -> Self {
        Self {
            target_mode: v.target_mode,
            invoker_id: v.invoker_id,
            invoker_name: v.invoker_name,
            invoker_uid: v.invoker_uid,
            target_client_id: v.target_client_id,
            message: v.message,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiPokeEvent {
    pub invoker_id: i32,
    pub invoker_name: String,
    pub invoker_uid: String,
    pub message: String,
}

impl std::fmt::Debug for FfiPokeEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiPokeEvent").finish_non_exhaustive()
    }
}

impl From<PokeEvent> for FfiPokeEvent {
    fn from(v: PokeEvent) -> Self {
        Self {
            invoker_id: v.invoker_id,
            invoker_name: v.invoker_name,
            invoker_uid: v.invoker_uid,
            message: v.message,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTextNotSentReason {
    Busy,
    SessionChanged,
    InvalidInput,
}

impl From<TextNotSentReason> for FfiTextNotSentReason {
    fn from(v: TextNotSentReason) -> Self {
        match v {
            TextNotSentReason::Busy => Self::Busy,
            TextNotSentReason::SessionChanged => Self::SessionChanged,
            TextNotSentReason::InvalidInput => Self::InvalidInput,
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiTextSendOutcome {
    Accepted,
    Rejected { error_code: Option<i32> },
    NotSent { reason: FfiTextNotSentReason },
    Unknown,
}

impl From<TextSendOutcome> for FfiTextSendOutcome {
    fn from(v: TextSendOutcome) -> Self {
        match v {
            TextSendOutcome::Accepted => Self::Accepted,
            TextSendOutcome::Rejected { error_code } => Self::Rejected { error_code },
            TextSendOutcome::NotSent { reason } => Self::NotSent {
                reason: reason.into(),
            },
            TextSendOutcome::Unknown => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiControlStatus {
    Accepted,
    Rejected,
    Unknown,
    NotSent,
    Busy,
}

impl From<ControlStatus> for FfiControlStatus {
    fn from(v: ControlStatus) -> Self {
        match v {
            ControlStatus::Accepted => Self::Accepted,
            ControlStatus::Rejected => Self::Rejected,
            ControlStatus::Unknown => Self::Unknown,
            ControlStatus::NotSent => Self::NotSent,
            ControlStatus::Busy => Self::Busy,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiControlOutcome {
    pub status: FfiControlStatus,
    pub error_code: Option<i32>,
}

impl From<ControlOutcome> for FfiControlOutcome {
    fn from(v: ControlOutcome) -> Self {
        Self {
            status: v.status.into(),
            error_code: v.error_code,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiOwnPresence {
    pub away: bool,
    pub away_message: String,
    pub input_muted: bool,
    pub output_muted: bool,
}

impl std::fmt::Debug for FfiOwnPresence {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiOwnPresence")
            .field("away", &self.away)
            .field("away_message_len", &self.away_message.len())
            .field("input_muted", &self.input_muted)
            .field("output_muted", &self.output_muted)
            .finish()
    }
}

impl From<FfiOwnPresence> for OwnPresence {
    fn from(v: FfiOwnPresence) -> Self {
        Self {
            away: v.away,
            away_message: v.away_message,
            input_muted: v.input_muted,
            output_muted: v.output_muted,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiTalkPowerRequest {
    pub requested: bool,
    pub message: String,
}

impl std::fmt::Debug for FfiTalkPowerRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiTalkPowerRequest")
            .field("requested", &self.requested)
            .field("message_len", &self.message.len())
            .finish()
    }
}

impl From<FfiTalkPowerRequest> for TalkPowerRequest {
    fn from(v: FfiTalkPowerRequest) -> Self {
        Self {
            requested: v.requested,
            message: v.message,
        }
    }
}
