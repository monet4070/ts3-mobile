use std::fmt;

use super::ControlOutcome;

pub const MAX_UPLOAD_BYTES: u64 = 20 * 1024 * 1024;
pub const MAX_AVATAR_UPLOAD_BYTES: usize = 180 * 1024;
pub const MAX_SERVER_IMAGE_BYTES: u64 = 256 * 1024;

#[derive(Clone, PartialEq, Eq)]
pub struct ChannelDetails {
    pub id: i32,
    pub name: String,
    pub topic: Option<String>,
    pub description: Option<String>,
    pub max_clients: Option<i32>,
    pub unlimited_clients: Option<bool>,
    pub needed_talk_power: Option<i32>,
}

impl fmt::Debug for ChannelDetails {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ChannelDetails")
            .field("id", &self.id)
            .finish_non_exhaustive()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChannelInfoResult {
    pub outcome: ControlOutcome,
    pub details: Option<ChannelDetails>,
}

#[derive(Clone, PartialEq, Eq)]
pub struct ClientDetails {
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

impl fmt::Debug for ClientDetails {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ClientDetails")
            .field("client_id", &self.client_id)
            .finish_non_exhaustive()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClientInfoResult {
    pub outcome: ControlOutcome,
    pub details: Option<ClientDetails>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KickScope {
    Channel,
    Server,
}

impl KickScope {
    pub fn wire_reason_id(self) -> i32 {
        match self {
            Self::Channel => 4,
            Self::Server => 5,
        }
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct MoveClientRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub target_channel_id: i32,
    pub channel_password: String,
}

impl fmt::Debug for MoveClientRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("MoveClientRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("target_channel_id", &self.target_channel_id)
            .finish_non_exhaustive()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct TalkerGrantRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub grant: bool,
}

impl fmt::Debug for TalkerGrantRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TalkerGrantRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("grant", &self.grant)
            .finish()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct KickClientRequest {
    pub client_id: i32,
    pub expected_uid: Option<String>,
    pub scope: KickScope,
    pub reason: String,
}

impl fmt::Debug for KickClientRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("KickClientRequest")
            .field("client_id", &self.client_id)
            .field("has_expected_uid", &self.expected_uid.is_some())
            .field("scope", &self.scope)
            .field("reason_len", &self.reason.len())
            .finish()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct CreateChannelRequest {
    pub name: String,
    pub parent_channel_id: i32,
    pub password: String,
    pub topic: String,
    pub needed_talk_power: i32,
}

impl fmt::Debug for CreateChannelRequest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("CreateChannelRequest")
            .finish_non_exhaustive()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChannelFileEntry {
    pub name: String,
    pub directory: bool,
    pub size: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChannelFileFailure {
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

pub(crate) fn parse_group_id_list(raw: Option<&str>) -> Vec<i32> {
    let Some(s) = raw else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for token in s.split(',') {
        if let Ok(id) = token.trim().parse::<i32>() {
            if id > 0 && !out.contains(&id) {
                out.push(id);
                if out.len() >= 32 {
                    break;
                }
            }
        }
    }
    out
}
