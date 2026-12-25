use std::{
    future::Future,
    sync::{Arc, Condvar, Mutex, OnceLock},
    time::{Duration, Instant},
};

use tokio::{
    runtime::{Builder, Runtime},
    task::JoinHandle,
};
use ts3_session::{ChannelFileFailure, TransferProgressCallback};

use crate::types::{
    FfiChannelFileFailure, FfiConnectionFailureCategory, FfiConnectionPhase, FfiConnectionStatus,
    FfiControlOutcome, FfiControlStatus, FfiError, FfiPokeEvent, FfiSessionSnapshot,
    FfiTextMessageEvent, FfiVoiceFrame,
};

pub(crate) fn shared_runtime() -> &'static Runtime {
    static RUNTIME: OnceLock<Runtime> = OnceLock::new();
    RUNTIME.get_or_init(|| {
        Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("ts3-core-rt")
            .enable_all()
            .build()
            .expect("failed to start ts3-core Tokio runtime")
    })
}

/// Aborts the Tokio task when the FFI future is dropped. The Swift build wires
/// task cancellation to this path for throwing and cancellable asynchronous methods.
struct AbortOnDrop<T>(JoinHandle<T>);

impl<T> Drop for AbortOnDrop<T> {
    fn drop(&mut self) {
        self.0.abort();
    }
}

pub(super) async fn run_cancellable<T, F>(fut: F, fallback: impl FnOnce() -> T) -> T
where
    T: Send + 'static,
    F: Future<Output = T> + Send + 'static,
{
    let mut handle = AbortOnDrop(shared_runtime().spawn(fut));
    match (&mut handle.0).await {
        Ok(value) => value,
        Err(_) => fallback(),
    }
}

pub(super) async fn run_file_op<T, F>(fut: F) -> Result<T, FfiError>
where
    T: Send + 'static,
    F: Future<Output = Result<T, ChannelFileFailure>> + Send + 'static,
{
    let mut handle = AbortOnDrop(shared_runtime().spawn(async move {
        fut.await.map_err(|reason| FfiError::FileOperationFailed {
            reason: reason.into(),
        })
    }));
    match (&mut handle.0).await {
        Ok(value) => value,
        Err(_) => Err(FfiError::FileOperationFailed {
            reason: FfiChannelFileFailure::SessionChanged,
        }),
    }
}

pub(super) fn unknown_control() -> FfiControlOutcome {
    FfiControlOutcome {
        status: FfiControlStatus::Unknown,
        error_code: None,
    }
}

pub(super) fn cancelled_connection_error() -> FfiError {
    FfiError::ConnectionFailed {
        status: FfiConnectionStatus {
            phase: FfiConnectionPhase::Disconnected,
            detail: None,
            retryable: false,
            category: FfiConnectionFailureCategory::Unclassified,
            server_error_code: None,
            retry_after_seconds: None,
        },
    }
}

#[uniffi::export(with_foreign)]
pub trait FfiTransferProgressObserver: Send + Sync {
    fn on_progress(&self, transferred_bytes: u64, total_bytes: u64);
}

struct ProgressState {
    latest: Option<(u64, u64)>,
    in_flight: bool,
    closed: bool,
}

/// Coalesces transfer progress and invokes the foreign observer on a dedicated
/// blocking worker rather than a shared Tokio I/O worker thread.
struct ProgressSink {
    observer: Arc<dyn FfiTransferProgressObserver>,
    state: Mutex<ProgressState>,
    ready: Condvar,
}

impl ProgressSink {
    fn report(&self, transferred: u64, total: u64) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.latest = Some((transferred, total));
        self.ready.notify_one();
    }

    fn run(&self) {
        loop {
            let next = {
                let mut state = self
                    .state
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                loop {
                    if let Some(next) = state.latest.take() {
                        state.in_flight = true;
                        break Some(next);
                    }
                    if state.closed {
                        break None;
                    }
                    state = self
                        .ready
                        .wait(state)
                        .unwrap_or_else(|poisoned| poisoned.into_inner());
                }
            };
            let Some((transferred, total)) = next else {
                return;
            };
            self.observer.on_progress(transferred, total);
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            state.in_flight = false;
            self.ready.notify_all();
        }
    }

    fn flush(&self, timeout: Duration) {
        let deadline = Instant::now() + timeout;
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        while state.latest.is_some() || state.in_flight {
            let now = Instant::now();
            if now >= deadline {
                return;
            }
            let (guard, wait) = self
                .ready
                .wait_timeout(state, deadline.saturating_duration_since(now))
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            state = guard;
            if wait.timed_out() {
                return;
            }
        }
    }

    fn close(&self) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.closed = true;
        self.ready.notify_all();
    }
}

/// Per-transfer bridge that keeps foreign progress callbacks off Tokio worker threads,
/// coalesces bursts to the latest `(transferred, total)`, and best-effort flushes the
/// final callback without letting a stalled observer block the operation indefinitely.
pub(super) struct ProgressBridge {
    sink: Option<Arc<ProgressSink>>,
}

impl ProgressBridge {
    pub(super) fn new(observer: Option<Arc<dyn FfiTransferProgressObserver>>) -> Self {
        let Some(observer) = observer else {
            return Self { sink: None };
        };
        let sink = Arc::new(ProgressSink {
            observer,
            state: Mutex::new(ProgressState {
                latest: None,
                in_flight: false,
                closed: false,
            }),
            ready: Condvar::new(),
        });
        let worker = Arc::clone(&sink);
        shared_runtime().spawn_blocking(move || worker.run());
        Self { sink: Some(sink) }
    }

    pub(super) fn callback(&self) -> Option<TransferProgressCallback> {
        let sink = self.sink.as_ref()?;
        let target = Arc::clone(sink);
        Some(Arc::new(move |transferred, total| {
            target.report(transferred, total);
        }))
    }

    pub(super) fn flush(&self) {
        if let Some(sink) = &self.sink {
            sink.flush(Duration::from_millis(250));
        }
    }
}

impl Drop for ProgressBridge {
    fn drop(&mut self) {
        if let Some(sink) = &self.sink {
            sink.close();
        }
    }
}

pub(super) fn empty_snapshot() -> FfiSessionSnapshot {
    ts3_session::SessionSnapshot::default().into()
}

#[uniffi::export(with_foreign)]
pub trait FfiSessionListener: Send + Sync {
    fn on_status_changed(&self, status: FfiConnectionStatus);
    fn on_snapshot_changed(&self, snapshot: FfiSessionSnapshot);
    fn on_voice_frame(&self, frame: FfiVoiceFrame);
    fn on_text_message(&self, event: FfiTextMessageEvent);
    fn on_poke(&self, event: FfiPokeEvent);
    fn on_own_channel_moved(&self, target_channel_id: i32);
    fn on_voice_packet_read_failure(&self, reason: String);
}
