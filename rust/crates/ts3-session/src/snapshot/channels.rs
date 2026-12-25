use super::*;

impl SessionSnapshotStore {
    pub(super) fn apply_channels(&mut self, cmd: &ParsedCommand) -> AppliedNotification {
        let mut changed = false;
        for row in &cmd.rows {
            let Some(id) = row.get_i32("cid").filter(|id| *id > 0) else {
                continue;
            };
            match cmd.name.as_str() {
                "notifychanneldeleted" => {
                    changed |= self.channels.remove(&id).is_some();
                    changed |= self.invalidate_membership(id);
                }
                "notifychannelmoved" => {
                    let Some(channel) = self.channels.get_mut(&id) else {
                        continue;
                    };
                    if let Some(pid) = row.get_i32("cpid").or_else(|| row.get_i32("pid")) {
                        channel.parent_id = pid;
                    }
                    if let Some(order) = row
                        .get_i32("order")
                        .or_else(|| row.get_i32("channel_order"))
                    {
                        channel.order_after_id = order;
                    }
                    changed = true;
                }
                _ => {
                    if let Some(channel) = self.channels.get_mut(&id) {
                        update_channel(channel, row);
                    } else if cmd.name != "notifychanneledited" {
                        if self.channels.len() >= MAX_SNAPSHOT_CHANNELS {
                            continue;
                        }
                        self.channels.insert(id, row_to_channel(id, row));
                    } else {
                        continue;
                    }
                    changed = true;
                }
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
}

fn row_to_channel(id: i32, row: &CommandRow) -> Ts3Channel {
    Ts3Channel {
        id,
        parent_id: row
            .get_i32("pid")
            .or_else(|| row.get_i32("cpid"))
            .unwrap_or(0),
        order_after_id: row.get_i32("channel_order").unwrap_or(0),
        name: bounded_text(
            row.get("channel_name").unwrap_or(""),
            MAX_CHANNEL_NAME_BYTES,
        ),
        client_count: 0,
        has_password: row.get_bool("channel_flag_password").unwrap_or(false),
        is_default: row.get_bool("channel_flag_default").unwrap_or(false),
        topic: row.get("channel_topic").map(|t| bounded_text(t, 1024)),
        max_clients: row.get_i32("channel_maxclients").filter(|&v| v >= 0),
        unlimited_clients: row.get_bool("channel_flag_maxclients_unlimited"),
        icon: row.get("channel_icon_id").and_then(ServerImage::icon),
        needed_talk_power: row.get_i32("channel_needed_talk_power").unwrap_or(0).max(0),
    }
}

fn update_channel(ch: &mut Ts3Channel, row: &CommandRow) {
    if let Some(pid) = row.get_i32("pid").or_else(|| row.get_i32("cpid")) {
        ch.parent_id = pid;
    }
    if let Some(order) = row.get_i32("channel_order") {
        ch.order_after_id = order;
    }
    if let Some(name) = row.get("channel_name") {
        ch.name = bounded_text(name, MAX_CHANNEL_NAME_BYTES);
    }
    if let Some(v) = row.get_bool("channel_flag_password") {
        ch.has_password = v;
    }
    if let Some(v) = row.get_bool("channel_flag_default") {
        ch.is_default = v;
    }
    if let Some(t) = row.get("channel_topic") {
        ch.topic = Some(bounded_text(t, 1024));
    }
    if let Some(m) = row.get_i32("channel_maxclients") {
        ch.max_clients = (m >= 0).then_some(m);
    }
    if let Some(u) = row.get_bool("channel_flag_maxclients_unlimited") {
        ch.unlimited_clients = Some(u);
    }
    if let Some(icon) = row.get("channel_icon_id") {
        ch.icon = ServerImage::icon(icon);
    }
    if let Some(tp) = row.get_i32("channel_needed_talk_power") {
        ch.needed_talk_power = tp.max(0);
    }
}
