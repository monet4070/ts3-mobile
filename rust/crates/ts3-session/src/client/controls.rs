use super::*;
use crate::models::{
    ControlOutcome, ControlStatus, CreateChannelRequest, KickClientRequest, LivenessProbeResult,
    MoveClientRequest, OwnPresence, TalkPowerRequest, TalkerGrantRequest,
};
use tokio::time::{timeout_at, Instant};
use ts3_crypto::hash_password;
impl Ts3SessionClient {
    pub async fn join_channel(
        &self,
        channel_id: i32,
        password: &str,
        timeout: Duration,
    ) -> ControlOutcome {
        if channel_id <= 0 {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let mut cmd = OutgoingCommand::new("clientmove")
            .param("clid", s.transport.client_id().to_string())
            .param("cid", channel_id.to_string());
        if !password.is_empty() {
            cmd = cmd.param("cpw", hash_password(password));
        }
        // Either the notification or the terminal may arrive first. Never infer membership
        // from a successful terminal alone, and never retry an ambiguous move.
        let mut channel = s.own_channel.subscribe();
        let mut stopped = s.stopped.subscribe();
        let deadline = Instant::now() + timeout;
        let result = execute_turn_command(&s, cmd, timeout).await.0;
        if result != TextSendOutcome::Accepted {
            return result.into();
        }
        let until = deadline.min(Instant::now() + Duration::from_secs(1));
        let confirmed = tokio::select! {
            biased;
            _ = stopped.wait_for(|stopped| *stopped) => false,
            result = timeout_at(until, channel.wait_for(|id| *id == Some(channel_id))) =>
                matches!(result, Ok(Ok(_))),
        };
        if confirmed && s.is_active() && *s.own_channel.borrow() == Some(channel_id) {
            result.into()
        } else {
            TextSendOutcome::Unknown.into()
        }
    }

    pub async fn update_presence(
        &self,
        presence: &OwnPresence,
        timeout: Duration,
    ) -> ControlOutcome {
        if !presence.is_valid() {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let away_msg = if presence.away {
            presence.away_message.as_str()
        } else {
            ""
        };
        let cmd = OutgoingCommand::new("clientupdate")
            .param("client_away", if presence.away { "1" } else { "0" })
            .param("client_away_message", away_msg)
            .param(
                "client_input_muted",
                if presence.input_muted { "1" } else { "0" },
            )
            .param(
                "client_output_muted",
                if presence.output_muted { "1" } else { "0" },
            );
        execute_turn_command(&s, cmd, timeout).await.0.into()
    }

    pub async fn update_talk_power_request(
        &self,
        request: &TalkPowerRequest,
        timeout: Duration,
    ) -> ControlOutcome {
        if !request.is_valid() {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let msg = if request.requested {
            request.message.as_str()
        } else {
            ""
        };
        let cmd = OutgoingCommand::new("clientupdate")
            .param(
                "client_talk_request",
                if request.requested { "1" } else { "0" },
            )
            .param("client_talk_request_msg", msg);
        execute_turn_command(&s, cmd, timeout).await.0.into()
    }

    pub async fn move_client(&self, req: &MoveClientRequest, timeout: Duration) -> ControlOutcome {
        if req.client_id <= 0 || req.target_channel_id <= 0 {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let mut cmd = OutgoingCommand::new("clientmove")
            .param("clid", req.client_id.to_string())
            .param("cid", req.target_channel_id.to_string());
        if !req.channel_password.is_empty() {
            cmd = cmd.param("cpw", hash_password(&req.channel_password));
        }
        commands::execute_for_participant(
            &s,
            cmd,
            timeout,
            req.client_id,
            req.expected_uid.as_deref(),
        )
        .await
        .0
        .into()
    }

    pub async fn set_client_talker(
        &self,
        req: &TalkerGrantRequest,
        timeout: Duration,
    ) -> ControlOutcome {
        if req.client_id <= 0 {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let cmd = OutgoingCommand::new("clientedit")
            .param("clid", req.client_id.to_string())
            .param("client_is_talker", if req.grant { "1" } else { "0" });
        commands::execute_for_participant(
            &s,
            cmd,
            timeout,
            req.client_id,
            req.expected_uid.as_deref(),
        )
        .await
        .0
        .into()
    }

    pub async fn kick_client(&self, req: &KickClientRequest, timeout: Duration) -> ControlOutcome {
        if req.client_id <= 0 || req.reason.len() > 80 {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let mut cmd = OutgoingCommand::new("clientkick")
            .param("clid", req.client_id.to_string())
            .param("reasonid", req.scope.wire_reason_id().to_string());
        if !req.reason.is_empty() {
            cmd = cmd.param("reasonmsg", &req.reason);
        }
        commands::execute_for_participant(
            &s,
            cmd,
            timeout,
            req.client_id,
            req.expected_uid.as_deref(),
        )
        .await
        .0
        .into()
    }

    pub async fn create_temporary_channel(
        &self,
        req: &CreateChannelRequest,
        timeout: Duration,
    ) -> ControlOutcome {
        let name = req.name.trim();
        if name.is_empty()
            || name.len() > 40
            || req.topic.len() > crate::models::MAX_TEXT_INPUT_BYTES
        {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        }
        let Some(s) = self.active_session().await else {
            return ControlOutcome {
                status: ControlStatus::NotSent,
                error_code: None,
            };
        };
        let mut cmd = OutgoingCommand::new("channelcreate")
            .param("channel_name", name)
            .param("channel_flag_permanent", "0")
            .param("channel_flag_semi_permanent", "0");
        if req.parent_channel_id > 0 {
            cmd = cmd.param("cpid", req.parent_channel_id.to_string());
        }
        if !req.password.is_empty() {
            cmd = cmd.param("channel_password", hash_password(&req.password));
        }
        if !req.topic.is_empty() {
            cmd = cmd.param("channel_topic", &req.topic);
        }
        if req.needed_talk_power > 0 {
            cmd = cmd.param(
                "channel_needed_talk_power",
                req.needed_talk_power.to_string(),
            );
        }
        execute_turn_command(&s, cmd, timeout).await.0.into()
    }

    /// Read-only transport liveness probe (`clientinfo clid=self`) used after network handoffs.
    pub async fn verify_liveness(&self, timeout: Duration) -> LivenessProbeResult {
        let Some(s) = self.active_session().await else {
            return LivenessProbeResult::TransportClosed;
        };
        let cmd =
            OutgoingCommand::new("clientinfo").param("clid", s.transport.client_id().to_string());
        let (outcome, _) = execute_turn_command(&s, cmd, timeout).await;
        if !s.transport.is_connected() {
            return LivenessProbeResult::TransportClosed;
        }
        match outcome {
            TextSendOutcome::Accepted | TextSendOutcome::Rejected { .. } => {
                LivenessProbeResult::ServerReplied
            }
            TextSendOutcome::NotSent { .. } => LivenessProbeResult::NotSubmitted,
            TextSendOutcome::Unknown => LivenessProbeResult::Unconfirmed,
        }
    }
}
