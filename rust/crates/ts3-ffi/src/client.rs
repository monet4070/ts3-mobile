use std::{sync::Arc, time::Duration};

use tokio::sync::watch;
use ts3_session::Ts3SessionClient;

use crate::types::{
    FfiDisconnectOutcome, FfiError, FfiLivenessProbeResult, FfiOpusCodec, FfiServerConfig,
    FfiSessionSnapshot, FfiTransportDiagnostics, FfiVoiceSubmission,
};

mod controls;
mod dispatcher;
mod files;
mod runtime;

use dispatcher::{dispatch_event, CallbackDispatcher};
pub(crate) use runtime::shared_runtime;
use runtime::{cancelled_connection_error, empty_snapshot, run_cancellable};
pub use runtime::{FfiSessionListener, FfiTransferProgressObserver};

#[derive(uniffi::Object)]
pub struct FfiTs3Client {
    inner: Arc<Ts3SessionClient>,
    dispatcher: Arc<CallbackDispatcher>,
    stop_events: watch::Sender<bool>,
}

impl Drop for FfiTs3Client {
    fn drop(&mut self) {
        self.inner.stop_active_sync();
        let _ = self.stop_events.send_replace(true);
        self.dispatcher.close();
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl FfiTs3Client {
    #[uniffi::constructor]
    pub fn new(listener: Arc<dyn FfiSessionListener>) -> Arc<Self> {
        let (client, mut events) = Ts3SessionClient::new_tagged();
        let dispatcher = CallbackDispatcher::new();
        let (stop_events, mut stop_rx) = watch::channel(false);

        let dispatcher_cb = Arc::clone(&dispatcher);
        shared_runtime().spawn_blocking(move || {
            while let Some(tagged) = dispatcher_cb.pop_blocking() {
                dispatch_event(&*listener, tagged.event);
            }
        });

        let dispatcher_fwd = Arc::clone(&dispatcher);
        shared_runtime().spawn(async move {
            loop {
                tokio::select! {
                    biased;
                    _ = stop_rx.wait_for(|&stopped| stopped) => break,
                    ev = events.recv() => {
                        let Some(ev) = ev else { break; };
                        dispatcher_fwd.push(ev);
                    }
                }
            }
            dispatcher_fwd.close();
        });

        Arc::new(Self {
            inner: Arc::new(client),
            dispatcher,
            stop_events,
        })
    }

    pub async fn connect(
        &self,
        config: FfiServerConfig,
        identity_material: String,
    ) -> Result<FfiSessionSnapshot, FfiError> {
        self.dispatcher.begin_connection();
        let inner = Arc::clone(&self.inner);
        let mut closed = self.stop_events.subscribe();
        let result = run_cancellable(
            async move {
                // close() releases the foreign listener permanently. Do not start a
                // listenerless connection, even if close raced a queued login.
                tokio::select! {
                    biased;
                    _ = closed.wait_for(|&stop| stop) => Err(cancelled_connection_error()),
                    result = inner.connect(config.into(), &identity_material) => {
                        result.map(Into::into).map_err(|status| FfiError::ConnectionFailed {
                            status: status.into(),
                        })
                    }
                }
            },
            || Err(cancelled_connection_error()),
        )
        .await;
        if result.is_err() {
            self.dispatcher.finish_connection_attempt();
        }
        result
    }

    pub async fn is_connected(&self) -> bool {
        let inner = Arc::clone(&self.inner);
        run_cancellable(async move { inner.is_connected().await }, || false).await
    }

    /// Synchronous non-blocking transport liveness check safe for UI status reads.
    pub fn is_transport_connected_sync(&self) -> bool {
        self.inner.is_transport_connected_sync()
    }

    /// Synchronous non-blocking transport telemetry snapshot (RTT, packet counters, IPv6).
    pub fn transport_diagnostics(&self) -> FfiTransportDiagnostics {
        self.inner.transport_diagnostics().into()
    }

    pub async fn current_snapshot(&self) -> FfiSessionSnapshot {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move { inner.current_snapshot().await.into() },
            empty_snapshot,
        )
        .await
    }

    /// Returns the immediate queue result. Empty frames end the current talkspurt.
    pub fn try_send_voice_frame(
        &self,
        codec: FfiOpusCodec,
        encoded_data: Vec<u8>,
    ) -> FfiVoiceSubmission {
        self.inner
            .try_send_voice_frame(codec.into(), encoded_data)
            .into()
    }

    pub fn try_send_voice_end_marker(&self, codec: FfiOpusCodec) -> FfiVoiceSubmission {
        self.try_send_voice_frame(codec, Vec::new())
    }

    /// Backwards-compatible best-effort submission. Use try_send_voice_frame for feedback.
    pub fn send_voice_frame(&self, codec: FfiOpusCodec, encoded_data: Vec<u8>) {
        self.try_send_voice_frame(codec, encoded_data);
    }

    pub fn send_voice_end_marker(&self, codec: FfiOpusCodec) {
        self.try_send_voice_end_marker(codec);
    }

    pub async fn verify_liveness(&self, timeout_ms: u64) -> FfiLivenessProbeResult {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .verify_liveness(Duration::from_millis(timeout_ms))
                    .await
                    .into()
            },
            || FfiLivenessProbeResult::Unconfirmed,
        )
        .await
    }

    pub async fn disconnect_bounded(
        &self,
        timeout_ms: u64,
        reason: Option<String>,
    ) -> FfiDisconnectOutcome {
        let inner = Arc::clone(&self.inner);
        run_cancellable(
            async move {
                inner
                    .disconnect_bounded(Duration::from_millis(timeout_ms), reason.as_deref())
                    .await
                    .into()
            },
            || FfiDisconnectOutcome::Failed,
        )
        .await
    }

    /// Tears down the active session and stops the foreign callback dispatcher,
    /// releasing the listener reference to break Swift ViewModel retain cycles.
    /// Permanently releases the listener. Use disconnect_bounded to reuse the client.
    pub async fn close(&self) {
        self.stop_events.send_replace(true);
        self.dispatcher.close();
        let inner = Arc::clone(&self.inner);
        let _ = shared_runtime()
            .spawn(async move { inner.close().await })
            .await;
    }
}
