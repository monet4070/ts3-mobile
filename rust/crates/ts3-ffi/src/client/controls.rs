use std::{sync::Arc, time::Duration};

use crate::types::{
    FfiChannelInfoResult, FfiClientInfoResult, FfiControlOutcome, FfiCreateChannelRequest,
    FfiKickClientRequest, FfiMoveClientRequest, FfiOwnPresence, FfiTalkPowerRequest,
    FfiTalkerGrantRequest, FfiTextSendOutcome, FfiTextTarget,
};

use super::{
    runtime::{run_cancellable, unknown_control},
    FfiTs3Client,
};

#[uniffi::export(async_runtime = "tokio")]
impl FfiTs3Client {
    pub async fn join_channel(
        &self,
        channel_id: i32,
        password: String,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .join_channel(channel_id, &password, Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn send_text_message(
        &self,
        target: FfiTextTarget,
        body: String,
        timeout_ms: u64,
    ) -> FfiTextSendOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .send_text_message(target.into(), &body, Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            || FfiTextSendOutcome::Unknown,
        )
        .await
    }

    pub async fn poke_client(
        &self,
        client_id: i32,
        reason: String,
        timeout_ms: u64,
    ) -> FfiTextSendOutcome {
        self.poke_client_checked(client_id, None, reason, timeout_ms)
            .await
    }

    pub async fn poke_client_checked(
        &self,
        client_id: i32,
        expected_uid: Option<String>,
        reason: String,
        timeout_ms: u64,
    ) -> FfiTextSendOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .poke_client_checked(
                        client_id,
                        expected_uid.as_deref(),
                        &reason,
                        Duration::from_millis(timeout_ms),
                    )
                    .await
                    .into()
            },
            || FfiTextSendOutcome::Unknown,
        )
        .await
    }

    pub async fn update_presence(
        &self,
        presence: FfiOwnPresence,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .update_presence(&presence.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn update_talk_power_request(
        &self,
        request: FfiTalkPowerRequest,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .update_talk_power_request(&request.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn channel_info(&self, channel_id: i32, timeout_ms: u64) -> FfiChannelInfoResult {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .channel_info(channel_id, Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            || FfiChannelInfoResult {
                outcome: unknown_control(),
                details: None,
            },
        )
        .await
    }

    pub async fn client_info(&self, client_id: i32, timeout_ms: u64) -> FfiClientInfoResult {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .client_info(client_id, Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            || FfiClientInfoResult {
                outcome: unknown_control(),
                details: None,
            },
        )
        .await
    }

    pub async fn move_client(
        &self,
        request: FfiMoveClientRequest,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .move_client(&request.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn set_client_talker(
        &self,
        request: FfiTalkerGrantRequest,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .set_client_talker(&request.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn kick_client(
        &self,
        request: FfiKickClientRequest,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .kick_client(&request.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }

    pub async fn create_temporary_channel(
        &self,
        request: FfiCreateChannelRequest,
        timeout_ms: u64,
    ) -> FfiControlOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .create_temporary_channel(&request.into(), Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            unknown_control,
        )
        .await
    }
}
