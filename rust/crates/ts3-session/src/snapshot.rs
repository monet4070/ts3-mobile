use std::collections::BTreeMap;

use ts3_wire::{CommandRow, ParsedCommand};

use crate::models::{
    bounded_text, parse_group_id_list, GroupIconRef, PokeEvent, ServerImage, SessionSnapshot,
    TextMessageEvent, Ts3Channel, Ts3GroupInfo, Ts3Participant,
};

mod channels;
mod participants;

/// Bounds on server-controlled snapshot entities. Rows beyond these caps are ignored
/// instead of allowing a single 2 MiB command to grow unbounded maps/clones.
pub const MAX_SNAPSHOT_CHANNELS: usize = 2_048;
pub const MAX_SNAPSHOT_PARTICIPANTS: usize = 8_192;
pub const MAX_SNAPSHOT_GROUPS: usize = 1_024;
pub const MAX_CHANNEL_NAME_BYTES: usize = 512;
pub const MAX_PARTICIPANT_NICKNAME_BYTES: usize = 256;
pub const MAX_PARTICIPANT_UID_BYTES: usize = 256;

/// Canonical mutable store that folds TeamSpeak server commands into immutable `SessionSnapshot`s.
#[derive(Debug, Default)]
pub struct SessionSnapshotStore {
    own_client_id: Option<i32>,
    channel_visit: u64,
    server_name: Option<String>,
    server_icon: Option<ServerImage>,
    server_uid: Option<String>,
    welcome_message: Option<String>,
    channels: BTreeMap<i32, Ts3Channel>,
    participants: BTreeMap<i32, Ts3Participant>,
    server_groups: BTreeMap<i32, Ts3GroupInfo>,
    channel_groups: BTreeMap<i32, Ts3GroupInfo>,
}

#[derive(Debug)]
pub enum AppliedNotification {
    SnapshotUpdated {
        own_moved_to: Option<i32>,
        self_left: bool,
    },
    TextMessage(TextMessageEvent),
    Poke(PokeEvent),
    Ignored,
}

impl SessionSnapshotStore {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn set_own_client_id(&mut self, id: i32) {
        self.own_client_id = Some(id);
    }

    pub fn own_client_id(&self) -> Option<i32> {
        self.own_client_id
    }

    pub(crate) fn channel_visit(&self) -> Option<(i32, u64)> {
        let id = self.participants.get(&self.own_client_id?)?.channel_id;
        (id > 0).then_some((id, self.channel_visit))
    }

    pub(crate) fn participant_uid(&self, id: i32) -> Option<&str> {
        let uid = &self.participants.get(&id)?.unique_identifier;
        (!uid.is_empty()).then_some(uid.as_str())
    }

    pub fn server_uid(&self) -> Option<&str> {
        self.server_uid.as_deref()
    }

    pub fn set_server_uid(&mut self, uid: String) {
        self.server_uid = Some(uid);
    }

    pub fn snapshot(&self) -> SessionSnapshot {
        let mut counts: BTreeMap<i32, u32> = BTreeMap::new();
        for p in self.participants.values() {
            *counts.entry(p.channel_id).or_insert(0) += 1;
        }
        let channels = self
            .channels
            .values()
            .map(|ch| {
                let mut copy = ch.clone();
                copy.client_count = counts.get(&ch.id).copied().unwrap_or(0);
                copy
            })
            .collect();

        SessionSnapshot {
            channels,
            participants: self.participants.values().cloned().collect(),
            own_client_id: self.own_client_id,
            server_name: self.server_name.clone(),
            server_icon: self.server_icon.clone(),
            server_uid: self.server_uid.clone(),
            welcome_message: self.welcome_message.clone(),
            server_groups: self.server_groups.values().cloned().collect(),
            channel_groups: self.channel_groups.values().cloned().collect(),
        }
    }

    pub fn apply_command(&mut self, cmd: &ParsedCommand) -> AppliedNotification {
        match cmd.name.as_str() {
            "initserver" => {
                if let Some(row) = cmd.first_row() {
                    if let Some(id) = row.get_i32("aclid") {
                        self.own_client_id = Some(id);
                    }
                    if let Some(name) = row.get("virtualserver_name") {
                        self.server_name = Some(bounded_text(name, 256));
                    }
                    if let Some(uid) = row
                        .get("virtualserver_unique_identifier")
                        .and_then(crate::VirtualServerUid::parse)
                    {
                        self.set_server_uid(uid.as_str().to_owned());
                    }
                    if let Some(icon) = row.get("virtualserver_icon_id") {
                        self.server_icon = ServerImage::icon(icon);
                    }
                    if let Some(msg) = row.get("virtualserver_welcomemessage") {
                        let bounded = bounded_text(msg, 4096);
                        self.welcome_message = (!bounded.trim().is_empty()).then_some(bounded);
                    }
                }
                AppliedNotification::SnapshotUpdated {
                    own_moved_to: None,
                    self_left: false,
                }
            }
            "notifyserveredited" => {
                let mut changed = false;
                if let Some(row) = cmd.first_row() {
                    if let Some(name) = row.get("virtualserver_name") {
                        self.server_name = Some(bounded_text(name, 256));
                        changed = true;
                    }
                    if let Some(icon) = row.get("virtualserver_icon_id") {
                        self.server_icon = ServerImage::icon(icon);
                        changed = true;
                    }
                    if let Some(msg) = row.get("virtualserver_welcomemessage") {
                        let bounded = bounded_text(msg, 4096);
                        self.welcome_message = (!bounded.trim().is_empty()).then_some(bounded);
                        changed = true;
                    }
                }
                if changed {
                    AppliedNotification::SnapshotUpdated {
                        own_moved_to: None,
                        self_left: false,
                    }
                } else {
                    AppliedNotification::Ignored
                }
            }
            "channellist"
            | "notifychannellist"
            | "notifychannelcreated"
            | "notifychanneldeleted"
            | "notifychanneledited"
            | "notifychannelmoved" => self.apply_channels(cmd),
            "notifycliententerview"
            | "notifyclientleftview"
            | "notifyclientmoved"
            | "notifyclientupdated" => self.apply_participants(cmd),
            "notifyservergrouplist" => {
                let mut any = false;
                for row in &cmd.rows {
                    if let Some(info) = parse_group_row(row, "sgid") {
                        if self.server_groups.contains_key(&info.id)
                            || self.server_groups.len() < MAX_SNAPSHOT_GROUPS
                        {
                            self.server_groups.insert(info.id, info);
                            any = true;
                        }
                    }
                }
                if any {
                    AppliedNotification::SnapshotUpdated {
                        own_moved_to: None,
                        self_left: false,
                    }
                } else {
                    AppliedNotification::Ignored
                }
            }
            "notifychannelgrouplist" => {
                let mut any = false;
                for row in &cmd.rows {
                    if let Some(info) = parse_group_row(row, "cgid") {
                        if self.channel_groups.contains_key(&info.id)
                            || self.channel_groups.len() < MAX_SNAPSHOT_GROUPS
                        {
                            self.channel_groups.insert(info.id, info);
                            any = true;
                        }
                    }
                }
                if any {
                    AppliedNotification::SnapshotUpdated {
                        own_moved_to: None,
                        self_left: false,
                    }
                } else {
                    AppliedNotification::Ignored
                }
            }
            "notifytextmessage" => {
                if let Some(row) = cmd.first_row() {
                    let event = TextMessageEvent {
                        target_mode: row.get_i32("targetmode").unwrap_or(0),
                        invoker_id: row.get_i32("invokerid").unwrap_or(0),
                        invoker_name: bounded_text(row.get("invokername").unwrap_or(""), 128),
                        invoker_uid: bounded_text(row.get("invokeruid").unwrap_or(""), 64),
                        target_client_id: row.get_i32("target"),
                        message: bounded_text(row.get("msg").unwrap_or(""), 16 * 1024),
                    };
                    AppliedNotification::TextMessage(event)
                } else {
                    AppliedNotification::Ignored
                }
            }
            "notifyclientpoke" => {
                if let Some(row) = cmd.first_row() {
                    let event = PokeEvent {
                        invoker_id: row.get_i32("invokerid").unwrap_or(0),
                        invoker_name: bounded_text(row.get("invokername").unwrap_or(""), 128),
                        invoker_uid: bounded_text(row.get("invokeruid").unwrap_or(""), 64),
                        message: bounded_text(row.get("msg").unwrap_or(""), 16 * 1024),
                    };
                    AppliedNotification::Poke(event)
                } else {
                    AppliedNotification::Ignored
                }
            }
            _ => AppliedNotification::Ignored,
        }
    }
}

fn parse_group_row(row: &CommandRow, id_key: &str) -> Option<Ts3GroupInfo> {
    let id = row.get_i32(id_key)?;
    if id <= 0 {
        return None;
    }
    let name = bounded_text(row.get("name").unwrap_or(""), 128);
    let icon = row.get("iconid").and_then(GroupIconRef::parse);
    Some(Ts3GroupInfo { id, name, icon })
}
