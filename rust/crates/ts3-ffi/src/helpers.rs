use ts3_session::{
    format_channel_attachment_message as session_format_attachment, ChannelAttachment,
    ChannelSpacer, VirtualServerUid, VoicePacketReadFailureReason,
};

use crate::types::{FfiChannelAttachment, FfiChannelSpacer, FfiVoiceReadFailureReason};

#[uniffi::export]
pub fn parse_channel_attachment(reference: String) -> Option<FfiChannelAttachment> {
    ChannelAttachment::parse(&reference).map(Into::into)
}

#[uniffi::export]
pub fn format_channel_attachment_message(
    host: String,
    port: u16,
    server_uid: String,
    channel_id: i32,
    directory: String,
    file_name: String,
) -> Option<String> {
    let uid = VirtualServerUid::parse(&server_uid)?;
    session_format_attachment(&host, port, &uid, channel_id, &directory, &file_name)
}

#[uniffi::export]
pub fn parse_channel_spacer(name: String, parent_id: i32) -> Option<FfiChannelSpacer> {
    ChannelSpacer::parse(&name, parent_id).map(Into::into)
}

#[uniffi::export]
pub fn classify_voice_read_failure(reason: String) -> FfiVoiceReadFailureReason {
    VoicePacketReadFailureReason::from_wire_reason(&reason).into()
}

#[uniffi::export]
pub fn voice_read_failure_diagnostic_code(reason: FfiVoiceReadFailureReason) -> u64 {
    VoicePacketReadFailureReason::from(reason).diagnostic_code()
}
