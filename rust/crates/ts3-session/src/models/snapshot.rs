use std::fmt;

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use md5::{Digest as _, Md5};

#[derive(Clone, PartialEq, Eq, Hash)]
pub enum ServerImage {
    Icon {
        id: u32,
    },
    Avatar {
        encoded_uid: String,
        version: String,
    },
}

impl fmt::Debug for ServerImage {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Icon { id } => f.debug_struct("ServerImage::Icon").field("id", id).finish(),
            Self::Avatar { .. } => f
                .debug_struct("ServerImage::Avatar")
                .finish_non_exhaustive(),
        }
    }
}

impl ServerImage {
    pub fn icon(wire_id: &str) -> Option<Self> {
        if !(1..=11).contains(&wire_id.len())
            || wire_id.starts_with('+')
            || wire_id.bytes().any(|b| b != b'-' && !b.is_ascii_digit())
        {
            return None;
        }
        let parsed: i64 = wire_id.parse().ok()?;
        if parsed == 0 || !(i64::from(i32::MIN)..=i64::from(u32::MAX)).contains(&parsed) {
            return None;
        }
        let id = (parsed as u64 & 0xFFFF_FFFF) as u32;
        if id == 0 {
            return None;
        }
        Some(Self::Icon { id })
    }

    pub fn avatar(uid: &str, version: &str) -> Option<Self> {
        if uid.len() != 28 || version.len() != 32 || !version.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return None;
        }
        let bytes = BASE64.decode(uid).ok()?;
        if bytes.len() != 20 || BASE64.encode(&bytes) != uid {
            return None;
        }
        Some(Self::Avatar {
            encoded_uid: to_nibbles(&bytes, b"abcdefghijklmnop"),
            version: version.to_ascii_lowercase(),
        })
    }

    pub fn avatar_from_bytes(uid: &str, image_bytes: &[u8]) -> Option<Self> {
        let version = md5_hex(image_bytes);
        Self::avatar(uid, &version)
    }

    pub fn remote_path(&self) -> String {
        match self {
            Self::Icon { id } => format!("/icon_{id}"),
            Self::Avatar { encoded_uid, .. } => format!("/avatar_{encoded_uid}"),
        }
    }

    pub fn matches_version(&self, bytes: &[u8]) -> bool {
        match self {
            Self::Icon { .. } => true,
            Self::Avatar { version, .. } => md5_hex(bytes) == *version,
        }
    }
}

fn md5_hex(bytes: &[u8]) -> String {
    let digest = Md5::digest(bytes);
    to_nibbles(&digest, b"0123456789abcdef")
}

fn to_nibbles(bytes: &[u8], alphabet: &[u8; 16]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(alphabet[(b >> 4) as usize] as char);
        out.push(alphabet[(b & 0x0F) as usize] as char);
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum GroupIconRef {
    Builtin(i32),
    Custom(u32),
}

impl GroupIconRef {
    pub fn parse(wire_id: &str) -> Option<Self> {
        let parsed: i64 = wire_id.parse().ok()?;
        if parsed == 0 {
            return None;
        }
        if (100..=600).contains(&parsed) {
            return Some(Self::Builtin(parsed as i32));
        }
        match ServerImage::icon(wire_id)? {
            ServerImage::Icon { id } => Some(Self::Custom(id)),
            ServerImage::Avatar { .. } => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ts3GroupInfo {
    pub id: i32,
    pub name: String,
    pub icon: Option<GroupIconRef>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ts3Channel {
    pub id: i32,
    pub parent_id: i32,
    pub order_after_id: i32,
    pub name: String,
    pub client_count: u32,
    pub has_password: bool,
    pub is_default: bool,
    pub topic: Option<String>,
    pub max_clients: Option<i32>,
    pub unlimited_clients: Option<bool>,
    pub icon: Option<ServerImage>,
    pub needed_talk_power: i32,
}

#[derive(Clone, PartialEq, Eq)]
pub struct Ts3Participant {
    pub id: i32,
    pub channel_id: i32,
    pub nickname: String,
    pub is_talking: bool,
    pub is_input_muted: bool,
    pub is_output_muted: bool,
    pub unique_identifier: String,
    pub is_away: bool,
    pub away_message: String,
    pub avatar: Option<ServerImage>,
    pub is_priority_speaker: bool,
    pub talk_power: i32,
    pub is_talker: bool,
    pub talk_request: bool,
    pub talk_request_message: String,
    pub server_group_ids: Vec<i32>,
    pub channel_group_id: Option<i32>,
}

impl fmt::Debug for Ts3Participant {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Ts3Participant")
            .field("id", &self.id)
            .field("channel_id", &self.channel_id)
            .finish_non_exhaustive()
    }
}

#[derive(Clone, Default, PartialEq, Eq)]
pub struct SessionSnapshot {
    pub channels: Vec<Ts3Channel>,
    pub participants: Vec<Ts3Participant>,
    pub own_client_id: Option<i32>,
    pub server_name: Option<String>,
    pub server_icon: Option<ServerImage>,
    pub server_uid: Option<String>,
    pub welcome_message: Option<String>,
    pub server_groups: Vec<Ts3GroupInfo>,
    pub channel_groups: Vec<Ts3GroupInfo>,
}

impl fmt::Debug for SessionSnapshot {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("SessionSnapshot")
            .field("channel_count", &self.channels.len())
            .field("participant_count", &self.participants.len())
            .field("own_client_id", &self.own_client_id)
            .finish_non_exhaustive()
    }
}

impl SessionSnapshot {
    pub fn current_channel_id(&self) -> Option<i32> {
        let own = self.own_client_id?;
        self.participants
            .iter()
            .find(|p| p.id == own)
            .map(|p| p.channel_id)
            .filter(|id| *id > 0)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChannelRow {
    pub channel: Ts3Channel,
    pub depth: u32,
}
