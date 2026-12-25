use super::*;

impl SessionSnapshotStore {
    pub(super) fn apply_participants(&mut self, cmd: &ParsedCommand) -> AppliedNotification {
        let entered = cmd.name == "notifycliententerview";
        let moved = cmd.name == "notifyclientmoved";
        let mut target = None;
        let mut changed = false;
        let mut self_left = false;
        let mut own_moved_to = None;
        for row in &cmd.rows {
            // Multi-row notifications may carry a shared target only on the first row.
            // Explicit invalid targets end inheritance, even on an otherwise unusable row.
            if entered || moved {
                if let Some(raw) = row.get("ctid").or_else(|| row.get("cid")) {
                    target = raw.parse::<i32>().ok().filter(|id| *id > 0);
                }
            }
            let Some(id) = row.get_i32("clid").filter(|id| *id > 0) else {
                continue;
            };
            let own = Some(id) == self.own_client_id;
            if cmd.name == "notifyclientleftview" {
                self_left |= own;
                changed |= self.participants.remove(&id).is_some();
                continue;
            }
            if entered && row.get_i32("client_type").unwrap_or(0) != 0 {
                continue;
            }
            if moved && target.is_none() {
                continue;
            }
            if let Some(p) = self.participants.get_mut(&id) {
                if let Some(cid) = target.filter(|cid| *cid != p.channel_id) {
                    if own {
                        self.channel_visit = self.channel_visit.wrapping_add(1);
                        own_moved_to = Some(cid);
                    }
                    change_channel(p, cid);
                }
                update_participant(p, row);
            } else if entered {
                if self.participants.len() >= MAX_SNAPSHOT_PARTICIPANTS {
                    continue;
                }
                let cid = target.unwrap_or(0);
                if own && cid > 0 {
                    self.channel_visit = self.channel_visit.wrapping_add(1);
                }
                self.participants
                    .insert(id, row_to_participant(id, cid, row));
            } else {
                continue;
            }
            changed = true;
        }
        if changed || self_left {
            AppliedNotification::SnapshotUpdated {
                own_moved_to,
                self_left,
            }
        } else {
            AppliedNotification::Ignored
        }
    }

    pub(super) fn invalidate_membership(&mut self, channel_id: i32) -> bool {
        let mut changed = false;
        for p in self
            .participants
            .values_mut()
            .filter(|p| p.channel_id == channel_id)
        {
            // Keep the client ID available for a subsequent move notification.
            change_channel(p, 0);
            changed = true;
        }
        changed
    }
}

fn change_channel(p: &mut Ts3Participant, channel_id: i32) {
    p.channel_id = channel_id;
    p.channel_group_id = None;
    p.is_talker = false;
    p.talk_power = 0;
    p.talk_request = false;
    p.talk_request_message.clear();
    p.is_talking = false;
}

fn row_to_participant(id: i32, channel_id: i32, row: &CommandRow) -> Ts3Participant {
    let uid = bounded_text(
        row.get("client_unique_identifier").unwrap_or(""),
        MAX_PARTICIPANT_UID_BYTES,
    );
    let avatar = row
        .get("client_flag_avatar")
        .and_then(|v| ServerImage::avatar(&uid, v));
    Ts3Participant {
        id,
        channel_id,
        nickname: bounded_text(
            row.get("client_nickname").unwrap_or(""),
            MAX_PARTICIPANT_NICKNAME_BYTES,
        ),
        is_talking: row.get_bool("client_flag_talking").unwrap_or(false),
        is_input_muted: row.get_bool("client_input_muted").unwrap_or(false),
        is_output_muted: row.get_bool("client_output_muted").unwrap_or(false),
        unique_identifier: uid,
        is_away: row.get_bool("client_away").unwrap_or(false),
        away_message: bounded_text(row.get("client_away_message").unwrap_or(""), 256),
        avatar,
        is_priority_speaker: row.get_bool("client_is_priority_speaker").unwrap_or(false),
        talk_power: row.get_i32("client_talk_power").unwrap_or(0),
        is_talker: row.get_bool("client_is_talker").unwrap_or(false),
        talk_request: row.get_i64("client_talk_request").unwrap_or(0) > 0,
        talk_request_message: bounded_text(row.get("client_talk_request_msg").unwrap_or(""), 256),
        server_group_ids: parse_group_id_list(row.get("client_servergroups")),
        channel_group_id: row.get_i32("client_channel_group_id").filter(|&v| v > 0),
    }
}

fn update_participant(p: &mut Ts3Participant, row: &CommandRow) {
    if let Some(uid_raw) = row.get("client_unique_identifier") {
        let uid = bounded_text(uid_raw, MAX_PARTICIPANT_UID_BYTES);
        if !p.unique_identifier.is_empty() && p.unique_identifier != uid {
            // A numeric client ID can be reused. No previous identity state crosses over.
            *p = row_to_participant(p.id, p.channel_id, row);
            return;
        }
        p.unique_identifier = uid;
    }
    if let Some(nick) = row.get("client_nickname") {
        p.nickname = bounded_text(nick, MAX_PARTICIPANT_NICKNAME_BYTES);
    }
    if let Some(v) = row
        .get_bool("client_flag_talking")
        .or_else(|| row.get_bool("status"))
    {
        p.is_talking = v;
    }
    if let Some(v) = row.get_bool("client_away") {
        p.is_away = v;
    }
    if let Some(msg) = row.get("client_away_message") {
        p.away_message = bounded_text(msg, 256);
    }
    if let Some(v) = row.get_bool("client_input_muted") {
        p.is_input_muted = v;
    }
    if let Some(v) = row.get_bool("client_output_muted") {
        p.is_output_muted = v;
    }
    if let Some(ver) = row.get("client_flag_avatar") {
        p.avatar = ServerImage::avatar(&p.unique_identifier, ver);
    }
    if let Some(v) = row.get_bool("client_is_priority_speaker") {
        p.is_priority_speaker = v;
    }
    if let Some(tp) = row.get_i32("client_talk_power") {
        p.talk_power = tp;
    }
    if let Some(v) = row.get_bool("client_is_talker") {
        p.is_talker = v;
    }
    if let Some(req) = row.get_i64("client_talk_request") {
        p.talk_request = req > 0;
        if !p.talk_request && row.get("client_talk_request_msg").is_none() {
            p.talk_request_message.clear();
        }
    }
    if let Some(msg) = row.get("client_talk_request_msg") {
        p.talk_request_message = bounded_text(msg, 256);
    }
    if let Some(groups) = row.get("client_servergroups") {
        p.server_group_ids = parse_group_id_list(Some(groups));
    }
    if row.get("client_channel_group_id").is_some() {
        p.channel_group_id = row.get_i32("client_channel_group_id").filter(|&v| v > 0);
    }
}
