use ts3_session::{
    ChannelDetails, ChannelFileEntry, ChannelFileFailure, ChannelInfoResult, ClientDetails,
    ClientInfoResult, CreateChannelRequest, KickClientRequest, KickScope, MoveClientRequest,
    TalkerGrantRequest,
};

use super::FfiControlOutcome;

#[derive(Clone, uniffi::Record)]
pub struct FfiChannelDetails {
    pub id: i32,
    pub name: String,
    pub topic: Option<String>,
    pub description: Option<String>,
    pub max_clients: Option<i32>,
    pub unlimited_clients: Option<bool>,
    pub needed_talk_power: Option<i32>,
}

impl std::fmt::Debug for FfiChannelDetails {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiChannelDetails")
            .field("id", &self.id)
            .finish_non_exhaustive()
    }
}

impl From<ChannelDetails> for FfiChannelDetails {
    fn from(v: ChannelDetails) -> Self {
        Self {
            id: v.id,
            name: v.name,
            topic: v.topic,
            description: v.description,
            max_clients: v.max_clients,
            unlimited_clients: v.unlimited_clients,
            needed_talk_power: v.needed_talk_power,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiChannelInfoResult {
    pub outcome: FfiControlOutcome,
    pub details: Option<FfiChannelDetails>,
}

impl From<ChannelInfoResult> for FfiChannelInfoResult {
    fn from(v: ChannelInfoResult) -> Self {
        Self {
            outcome: v.outcome.into(),
            details: v.details.map(Into::into),
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiClientDetails {
    pub client_id: i32,
    pub nickname: String,
    pub version: Option<String>,
    pub platform: Option<String>,
    pub country: Option<String>,
    pub connected_time_ms: Option<u64>,
    pub description: Option<String>,
    pub away: bool,
    pub away_message: Option<String>,
    pub talk_power: Option<i32>,
    pub server_group_ids: Vec<i32>,
    pub channel_group_id: Option<i32>,
}

impl std::fmt::Debug for FfiClientDetails {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiClientDetails")
            .field("client_id", &self.client_id)
            .finish_non_exhaustive()
    }
}

impl From<ClientDetails> for FfiClientDetails {
    fn from(v: ClientDetails) -> Self {
        Self {
            client_id: v.client_id,
            nickname: v.nickname,
            version: v.version,
            platform: v.platform,
            country: v.country,
            connected_time_ms: v.connected_time_ms,
            description: v.description,
            away: v.away,
            away_message: v.away_message,
            talk_power: v.talk_power,
            server_group_ids: v.server_group_ids,
            channel_group_id: v.channel_group_id,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiClientInfoResult {
    pub outcome: FfiControlOutcome,
    pub details: Option<FfiClientDetails>,
}

impl From<ClientInfoResult> for FfiClientInfoResult {
    fn from(v: ClientInfoResult) -> Self {
        Self {
            outcome: v.outcome.into(),
            details: v.details.map(Into::into),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiKickScope {
    Channel,
    Server,
}

impl From<FfiKickScope> for KickScope {
    fn from(v: FfiKickScope) -> Self {
        match v {
            FfiKickScope::Channel => Self::Channel,
            FfiKickScope::Server => Self::Server,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiMoveClientRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub target_channel_id: i32,
    pub channel_password: String,
}

impl std::fmt::Debug for FfiMoveClientRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiMoveClientRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("target_channel_id", &self.target_channel_id)
            .finish_non_exhaustive()
    }
}

impl From<FfiMoveClientRequest> for MoveClientRequest {
    fn from(v: FfiMoveClientRequest) -> Self {
        Self {
            client_id: v.client_id,
            expected_uid: v.expected_uid,
            target_channel_id: v.target_channel_id,
            channel_password: v.channel_password,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiTalkerGrantRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub grant: bool,
}

impl std::fmt::Debug for FfiTalkerGrantRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiTalkerGrantRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("grant", &self.grant)
            .finish()
    }
}

impl From<FfiTalkerGrantRequest> for TalkerGrantRequest {
    fn from(v: FfiTalkerGrantRequest) -> Self {
        Self {
            client_id: v.client_id,
            expected_uid: v.expected_uid,
            grant: v.grant,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiKickClientRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub scope: FfiKickScope,
    pub reason: String,
}

impl std::fmt::Debug for FfiKickClientRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiKickClientRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("scope", &self.scope)
            .field("reason_len", &self.reason.len())
            .finish()
    }
}

impl From<FfiKickClientRequest> for KickClientRequest {
    fn from(v: FfiKickClientRequest) -> Self {
        Self {
            client_id: v.client_id,
            expected_uid: v.expected_uid,
            scope: v.scope.into(),
            reason: v.reason,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiCreateChannelRequest {
    pub name: String,
    pub parent_channel_id: i32,
    pub password: String,
    pub topic: String,
    pub needed_talk_power: i32,
}

impl std::fmt::Debug for FfiCreateChannelRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiCreateChannelRequest")
            .finish_non_exhaustive()
    }
}

impl From<FfiCreateChannelRequest> for CreateChannelRequest {
    fn from(v: FfiCreateChannelRequest) -> Self {
        Self {
            name: v.name,
            parent_channel_id: v.parent_channel_id,
            password: v.password,
            topic: v.topic,
            needed_talk_power: v.needed_talk_power,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiChannelFileEntry {
    pub name: String,
    pub directory: bool,
    pub size: u64,
}

impl From<ChannelFileEntry> for FfiChannelFileEntry {
    fn from(v: ChannelFileEntry) -> Self {
        Self {
            name: v.name,
            directory: v.directory,
            size: v.size,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiChannelFileFailure {
    InvalidPath,
    SessionChanged,
    Busy,
    Rejected,
    TimedOut,
    InvalidResponse,
    TooLarge,
    Io,
    AlreadyExists,
    PermissionDenied,
    QuotaExceeded,
    InvalidChannelPassword,
    AvatarUpdateFailed,
    ReplacementUnconfirmed,
}

impl From<ChannelFileFailure> for FfiChannelFileFailure {
    fn from(v: ChannelFileFailure) -> Self {
        match v {
            ChannelFileFailure::InvalidPath => Self::InvalidPath,
            ChannelFileFailure::SessionChanged => Self::SessionChanged,
            ChannelFileFailure::Busy => Self::Busy,
            ChannelFileFailure::Rejected => Self::Rejected,
            ChannelFileFailure::TimedOut => Self::TimedOut,
            ChannelFileFailure::InvalidResponse => Self::InvalidResponse,
            ChannelFileFailure::TooLarge => Self::TooLarge,
            ChannelFileFailure::Io => Self::Io,
            ChannelFileFailure::AlreadyExists => Self::AlreadyExists,
            ChannelFileFailure::PermissionDenied => Self::PermissionDenied,
            ChannelFileFailure::QuotaExceeded => Self::QuotaExceeded,
            ChannelFileFailure::InvalidChannelPassword => Self::InvalidChannelPassword,
            ChannelFileFailure::AvatarUpdateFailed => Self::AvatarUpdateFailed,
            ChannelFileFailure::ReplacementUnconfirmed => Self::ReplacementUnconfirmed,
        }
    }
}
