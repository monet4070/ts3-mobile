mod connection;
mod controls;
mod messaging;
mod snapshot;

pub use connection::{
    ConnectionFailureCategory, ConnectionPhase, ConnectionStatus, DisconnectOutcome,
    LivenessProbeResult, ServerConfig, SessionDiagnostics, DEFAULT_DISCONNECT_REASON,
};
pub(crate) use controls::parse_group_id_list;
pub use controls::{
    ChannelDetails, ChannelFileEntry, ChannelFileFailure, ChannelInfoResult, ClientDetails,
    ClientInfoResult, CreateChannelRequest, KickClientRequest, KickScope, MoveClientRequest,
    TalkerGrantRequest, MAX_AVATAR_UPLOAD_BYTES, MAX_SERVER_IMAGE_BYTES, MAX_UPLOAD_BYTES,
};
pub(crate) use messaging::bounded_text;
pub use messaging::{
    ControlOutcome, ControlStatus, OpusCodec, OwnPresence, PokeEvent, TalkPowerRequest,
    TextMessageEvent, TextNotSentReason, TextSendOutcome, TextTarget, VoiceFrame,
    MAX_AWAY_MESSAGE_BYTES, MAX_POKE_BYTES, MAX_TALK_REQUEST_BYTES, MAX_TEXT_INPUT_BYTES,
};
pub use snapshot::{
    ChannelRow, GroupIconRef, ServerImage, SessionSnapshot, Ts3Channel, Ts3GroupInfo,
    Ts3Participant,
};
