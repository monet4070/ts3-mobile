use ts3_session::{
    ChannelRow, GroupIconRef, ServerImage, SessionSnapshot, Ts3Channel, Ts3GroupInfo,
    Ts3Participant,
};

#[derive(Clone, uniffi::Enum)]
pub enum FfiServerImage {
    Icon {
        id: u32,
    },
    Avatar {
        encoded_uid: String,
        version: String,
    },
}

impl std::fmt::Debug for FfiServerImage {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Icon { id } => f
                .debug_struct("FfiServerImage::Icon")
                .field("id", id)
                .finish(),
            Self::Avatar { .. } => f
                .debug_struct("FfiServerImage::Avatar")
                .finish_non_exhaustive(),
        }
    }
}

impl From<ServerImage> for FfiServerImage {
    fn from(v: ServerImage) -> Self {
        match v {
            ServerImage::Icon { id } => Self::Icon { id },
            ServerImage::Avatar {
                encoded_uid,
                version,
            } => Self::Avatar {
                encoded_uid,
                version,
            },
        }
    }
}

impl From<FfiServerImage> for ServerImage {
    fn from(v: FfiServerImage) -> Self {
        match v {
            FfiServerImage::Icon { id } => Self::Icon { id },
            FfiServerImage::Avatar {
                encoded_uid,
                version,
            } => Self::Avatar {
                encoded_uid,
                version,
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiGroupIconRef {
    Builtin { id: i32 },
    Custom { id: u32 },
}

impl From<GroupIconRef> for FfiGroupIconRef {
    fn from(v: GroupIconRef) -> Self {
        match v {
            GroupIconRef::Builtin(id) => Self::Builtin { id },
            GroupIconRef::Custom(id) => Self::Custom { id },
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGroupInfo {
    pub id: i32,
    pub name: String,
    pub icon: Option<FfiGroupIconRef>,
}

impl From<Ts3GroupInfo> for FfiGroupInfo {
    fn from(v: Ts3GroupInfo) -> Self {
        Self {
            id: v.id,
            name: v.name,
            icon: v.icon.map(Into::into),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiChannel {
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
    pub icon: Option<FfiServerImage>,
    pub needed_talk_power: i32,
}

impl From<Ts3Channel> for FfiChannel {
    fn from(v: Ts3Channel) -> Self {
        Self {
            id: v.id,
            parent_id: v.parent_id,
            order_after_id: v.order_after_id,
            name: v.name,
            client_count: v.client_count,
            has_password: v.has_password,
            is_default: v.is_default,
            topic: v.topic,
            max_clients: v.max_clients,
            unlimited_clients: v.unlimited_clients,
            icon: v.icon.map(Into::into),
            needed_talk_power: v.needed_talk_power,
        }
    }
}

impl From<FfiChannel> for Ts3Channel {
    fn from(v: FfiChannel) -> Self {
        Self {
            id: v.id,
            parent_id: v.parent_id,
            order_after_id: v.order_after_id,
            name: v.name,
            client_count: v.client_count,
            has_password: v.has_password,
            is_default: v.is_default,
            topic: v.topic,
            max_clients: v.max_clients,
            unlimited_clients: v.unlimited_clients,
            icon: v.icon.map(Into::into),
            needed_talk_power: v.needed_talk_power,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiChannelRow {
    pub channel: FfiChannel,
    pub depth: u32,
}

impl From<ChannelRow> for FfiChannelRow {
    fn from(v: ChannelRow) -> Self {
        Self {
            channel: v.channel.into(),
            depth: v.depth,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiParticipant {
    pub id: i32,
    pub channel_id: i32,
    pub nickname: String,
    pub is_talking: bool,
    pub is_input_muted: bool,
    pub is_output_muted: bool,
    pub unique_identifier: String,
    pub is_away: bool,
    pub away_message: String,
    pub avatar: Option<FfiServerImage>,
    pub is_priority_speaker: bool,
    pub talk_power: i32,
    pub is_talker: bool,
    pub talk_request: bool,
    pub talk_request_message: String,
    pub server_group_ids: Vec<i32>,
    pub channel_group_id: Option<i32>,
}

impl std::fmt::Debug for FfiParticipant {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiParticipant")
            .field("id", &self.id)
            .field("channel_id", &self.channel_id)
            .finish_non_exhaustive()
    }
}

impl From<Ts3Participant> for FfiParticipant {
    fn from(v: Ts3Participant) -> Self {
        Self {
            id: v.id,
            channel_id: v.channel_id,
            nickname: v.nickname,
            is_talking: v.is_talking,
            is_input_muted: v.is_input_muted,
            is_output_muted: v.is_output_muted,
            unique_identifier: v.unique_identifier,
            is_away: v.is_away,
            away_message: v.away_message,
            avatar: v.avatar.map(Into::into),
            is_priority_speaker: v.is_priority_speaker,
            talk_power: v.talk_power,
            is_talker: v.is_talker,
            talk_request: v.talk_request,
            talk_request_message: v.talk_request_message,
            server_group_ids: v.server_group_ids,
            channel_group_id: v.channel_group_id,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiSessionSnapshot {
    pub channels: Vec<FfiChannel>,
    pub participants: Vec<FfiParticipant>,
    pub own_client_id: Option<i32>,
    pub current_channel_id: Option<i32>,
    pub server_name: Option<String>,
    pub server_icon: Option<FfiServerImage>,
    pub server_uid: Option<String>,
    pub welcome_message: Option<String>,
    pub server_groups: Vec<FfiGroupInfo>,
    pub channel_groups: Vec<FfiGroupInfo>,
}

impl std::fmt::Debug for FfiSessionSnapshot {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiSessionSnapshot")
            .field("channel_count", &self.channels.len())
            .field("participant_count", &self.participants.len())
            .field("own_client_id", &self.own_client_id)
            .field("current_channel_id", &self.current_channel_id)
            .finish_non_exhaustive()
    }
}

impl From<SessionSnapshot> for FfiSessionSnapshot {
    fn from(v: SessionSnapshot) -> Self {
        let current_channel_id = v.current_channel_id();
        Self {
            channels: v.channels.into_iter().map(Into::into).collect(),
            participants: v.participants.into_iter().map(Into::into).collect(),
            own_client_id: v.own_client_id,
            current_channel_id,
            server_name: v.server_name,
            server_icon: v.server_icon.map(Into::into),
            server_uid: v.server_uid,
            welcome_message: v.welcome_message,
            server_groups: v.server_groups.into_iter().map(Into::into).collect(),
            channel_groups: v.channel_groups.into_iter().map(Into::into).collect(),
        }
    }
}
