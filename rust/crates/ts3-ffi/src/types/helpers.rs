use ts3_session::{
    ChannelAttachment, ChannelSpacer, ChannelSpacerStyle, VoicePacketReadFailureReason,
};

#[derive(Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiChannelAttachment {
    pub server_uid: String,
    pub channel_id: i32,
    pub directory: String,
    pub file_name: String,
    pub remote_path: String,
}

impl std::fmt::Debug for FfiChannelAttachment {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("FfiChannelAttachment(<redacted>)")
    }
}

impl From<ChannelAttachment> for FfiChannelAttachment {
    fn from(v: ChannelAttachment) -> Self {
        Self {
            server_uid: v.server_uid.as_str().to_string(),
            channel_id: v.channel_id,
            directory: v.directory,
            file_name: v.file_name,
            remote_path: v.remote_path,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiChannelSpacerStyle {
    Left,
    Center,
    Right,
    Repeat,
}

impl From<ChannelSpacerStyle> for FfiChannelSpacerStyle {
    fn from(v: ChannelSpacerStyle) -> Self {
        match v {
            ChannelSpacerStyle::Left => Self::Left,
            ChannelSpacerStyle::Center => Self::Center,
            ChannelSpacerStyle::Right => Self::Right,
            ChannelSpacerStyle::Repeat => Self::Repeat,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiChannelSpacer {
    pub style: FfiChannelSpacerStyle,
    pub label: String,
}

impl From<ChannelSpacer> for FfiChannelSpacer {
    fn from(v: ChannelSpacer) -> Self {
        Self {
            style: v.style.into(),
            label: v.label,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum FfiVoiceReadFailureReason {
    Other,
    DecryptFailed,
    InvalidFlags,
    InvalidLength,
    UnsupportedCodec,
    SessionMarkerMismatch,
}

impl From<VoicePacketReadFailureReason> for FfiVoiceReadFailureReason {
    fn from(v: VoicePacketReadFailureReason) -> Self {
        match v {
            VoicePacketReadFailureReason::Other => Self::Other,
            VoicePacketReadFailureReason::DecryptFailed => Self::DecryptFailed,
            VoicePacketReadFailureReason::InvalidFlags => Self::InvalidFlags,
            VoicePacketReadFailureReason::InvalidLength => Self::InvalidLength,
            VoicePacketReadFailureReason::UnsupportedCodec => Self::UnsupportedCodec,
            VoicePacketReadFailureReason::SessionMarkerMismatch => Self::SessionMarkerMismatch,
        }
    }
}

impl From<FfiVoiceReadFailureReason> for VoicePacketReadFailureReason {
    fn from(v: FfiVoiceReadFailureReason) -> Self {
        match v {
            FfiVoiceReadFailureReason::Other => Self::Other,
            FfiVoiceReadFailureReason::DecryptFailed => Self::DecryptFailed,
            FfiVoiceReadFailureReason::InvalidFlags => Self::InvalidFlags,
            FfiVoiceReadFailureReason::InvalidLength => Self::InvalidLength,
            FfiVoiceReadFailureReason::UnsupportedCodec => Self::UnsupportedCodec,
            FfiVoiceReadFailureReason::SessionMarkerMismatch => Self::SessionMarkerMismatch,
        }
    }
}
