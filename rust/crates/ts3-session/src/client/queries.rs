use super::*;
use crate::models::{
    bounded_text, parse_group_id_list, ChannelDetails, ChannelInfoResult, ClientDetails,
    ClientInfoResult, ControlOutcome, ControlStatus,
};
impl Ts3SessionClient {
    pub async fn channel_info(&self, channel_id: i32, timeout: Duration) -> ChannelInfoResult {
        if channel_id <= 0 {
            return ChannelInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::NotSent,
                    error_code: None,
                },
                details: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ChannelInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::NotSent,
                    error_code: None,
                },
                details: None,
            };
        };
        let cmd = OutgoingCommand::new("channelinfo").param("cid", channel_id.to_string());
        let (send_outcome, rows) = execute_turn_command(&s, cmd, timeout).await;
        let outcome: ControlOutcome = send_outcome.into();
        if outcome.status != ControlStatus::Accepted {
            return ChannelInfoResult {
                outcome,
                details: None,
            };
        }
        let details = rows
            .first()
            .filter(|r| r.get("cid").is_none() || r.get_i32("cid") == Some(channel_id))
            .map(|r| ChannelDetails {
                id: channel_id,
                name: bounded_text(r.get("channel_name").unwrap_or(""), 512),
                topic: r.get("channel_topic").map(|t| bounded_text(t, 1024)),
                description: r
                    .get("channel_description")
                    .map(|d| bounded_text(d, 16 * 1024)),
                max_clients: r.get_i32("channel_maxclients").filter(|&v| v >= 0),
                unlimited_clients: r.get_bool("channel_flag_maxclients_unlimited"),
                needed_talk_power: r.get_i32("channel_needed_talk_power").filter(|&v| v >= 0),
            });
        if details.is_none() {
            ChannelInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::Unknown,
                    error_code: None,
                },
                details: None,
            }
        } else {
            ChannelInfoResult { outcome, details }
        }
    }

    pub async fn client_info(&self, client_id: i32, timeout: Duration) -> ClientInfoResult {
        if client_id <= 0 {
            return ClientInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::NotSent,
                    error_code: None,
                },
                details: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ClientInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::NotSent,
                    error_code: None,
                },
                details: None,
            };
        };
        let cmd = OutgoingCommand::new("clientinfo").param("clid", client_id.to_string());
        let (send_outcome, rows) =
            commands::execute_for_participant(&s, cmd, timeout, client_id, None).await;
        let outcome: ControlOutcome = send_outcome.into();
        if outcome.status != ControlStatus::Accepted {
            return ClientInfoResult {
                outcome,
                details: None,
            };
        }
        let details = rows
            .first()
            .filter(|r| r.get("clid").is_none() || r.get_i32("clid") == Some(client_id))
            .map(|r| ClientDetails {
                client_id,
                nickname: bounded_text(r.get("client_nickname").unwrap_or(""), 256),
                version: r
                    .get("client_version")
                    .map(|v| bounded_text(v, 256))
                    .filter(|v| !v.trim().is_empty()),
                platform: r
                    .get("client_platform")
                    .map(|v| bounded_text(v, 128))
                    .filter(|v| !v.trim().is_empty()),
                country: r
                    .get("client_country")
                    .map(|v| v.trim().to_ascii_uppercase())
                    .filter(|v| v.len() == 2 && v.bytes().all(|b| b.is_ascii_uppercase())),
                connected_time_ms: r.get_u64("connection_connected_time"),
                description: r
                    .get("client_description")
                    .map(|v| bounded_text(v, 512))
                    .filter(|v| !v.trim().is_empty()),
                away: r.get_bool("client_away").unwrap_or(false),
                away_message: r
                    .get("client_away_message")
                    .map(|v| bounded_text(v, 256))
                    .filter(|v| !v.trim().is_empty()),
                talk_power: r.get_i32("client_talk_power"),
                server_group_ids: parse_group_id_list(r.get("client_servergroups")),
                channel_group_id: r.get_i32("client_channel_group_id").filter(|&v| v > 0),
            });
        if details.is_none() {
            ClientInfoResult {
                outcome: ControlOutcome {
                    status: ControlStatus::Unknown,
                    error_code: None,
                },
                details: None,
            }
        } else {
            ClientInfoResult { outcome, details }
        }
    }
}

/// Some servers omit the virtual server UID in initserver. Query only the current
/// voice connection. An unavailable identity leaves channel restoration disabled.
pub(super) async fn resolve_server_uid(session: &ActiveSession) -> Option<crate::VirtualServerUid> {
    if !session.is_active() || session.snapshot_store.lock().await.server_uid().is_some() {
        return None;
    }
    let (result, rows) = execute_turn_command(
        session,
        OutgoingCommand::new("whoami"),
        Duration::from_millis(1_500),
    )
    .await;
    let [row] = rows.as_slice() else { return None };
    if result != TextSendOutcome::Accepted
        || !session.is_active()
        || row.get_i32("client_id") != Some(i32::from(session.transport.client_id()))
    {
        return None;
    }
    crate::VirtualServerUid::parse(row.get("virtualserver_unique_identifier")?)
}
