use crate::{
    models::{
        ConnectionFailureCategory, ConnectionPhase, ConnectionStatus, OpusCodec, PokeEvent,
        SessionDiagnostics, SessionSnapshot, TextMessageEvent, TextNotSentReason, TextSendOutcome,
        VoiceFrame,
    },
    snapshot::SessionSnapshotStore,
};
use std::{
    sync::{atomic::AtomicU32, Arc, Mutex as SyncMutex, OnceLock},
    time::Duration,
};
use tokio::sync::{mpsc, oneshot, watch, Mutex};
use ts3_wire::{OutgoingCommand, VoiceCodec, WireError, WireTransport};

mod classify;
mod commands;
mod controls;
mod events;
mod file_replies;
mod lifecycle;
mod queries;
mod replacement;
mod transfers;

pub use classify::interleave_addrs;

/// Generation-tagged event envelope used by FFI consumers to reject stale payloads
/// from a previous connection while preserving the public untagged API for tests.
#[derive(Debug, Clone)]
pub struct GenerationEvent {
    pub generation: u64,
    pub event: SessionEvent,
}
use commands::{execute_turn_command, CommandTurn};
use file_replies::FileReplies;

/// Events delivered from `Ts3SessionClient` to platform UI/audio layers (SwiftUI / Kotlin).
#[derive(Debug, Clone)]
pub enum SessionEvent {
    StatusChanged(ConnectionStatus),
    SnapshotChanged(SessionSnapshot),
    VoiceFrame(VoiceFrame),
    TextMessage(TextMessageEvent),
    Poke(PokeEvent),
    OwnChannelMoved { target_channel_id: i32 },
    VoicePacketReadFailure { reason: String },
}

struct ActiveSession {
    generation: u64,
    transport: WireTransport,
    snapshot_store: Mutex<SessionSnapshotStore>,
    commands: CommandTurn,
    file_replies: FileReplies,
    self_leave_tx: SyncMutex<Option<oneshot::Sender<()>>>,
    file_slot_lock: Arc<Mutex<()>>,
    next_ft_id: AtomicU32,
    own_uid: String,
    stopped: watch::Sender<bool>,
    own_channel: watch::Sender<Option<i32>>,
    event_task: OnceLock<tokio::task::AbortHandle>,
}

impl ActiveSession {
    fn is_active(&self) -> bool {
        !*self.stopped.borrow() && self.transport.is_connected()
    }

    fn stop(&self) {
        self.stopped.send_replace(true);
        self.commands.close();
    }

    async fn teardown(&self) {
        self.stop();
        if let Some(task) = self.event_task.get() {
            task.abort();
        }
        self.transport.close().await;
    }

    /// Non-blocking teardown used by `Ts3SessionClient::stop_active_sync`/FFI Drop.
    fn abort_sync(&self) {
        self.stop();
        if let Some(task) = self.event_task.get() {
            task.abort();
        }
        self.transport.abort_sync();
    }
}

#[derive(Default)]
struct Lifecycle {
    generation: u64,
    connecting: Option<oneshot::Sender<()>>,
    session: Option<Arc<ActiveSession>>,
}

impl Lifecycle {
    fn invalidate(&mut self) -> Option<Arc<ActiveSession>> {
        self.generation = self.generation.wrapping_add(1);
        self.connecting.take(); // Dropping the sender cancels DNS and handshake I/O.
        let old = self.session.take();
        if let Some(session) = &old {
            session.stop();
        }
        old
    }
}

pub(super) const SESSION_EVENT_CHANNEL_CAPACITY: usize = 512;
/// Reserve slots exclusively for control/state events so high-rate voice bursts cannot
/// fill `event_tx` and block `events::run` from routing command and file replies.
pub(super) const SESSION_EVENT_CONTROL_RESERVE: usize = 128;

#[derive(Clone)]
enum EventSink {
    Plain(mpsc::Sender<SessionEvent>),
    Tagged(mpsc::Sender<GenerationEvent>),
}

enum EventPermit<'a> {
    Plain(mpsc::Permit<'a, SessionEvent>),
    Tagged(mpsc::Permit<'a, GenerationEvent>),
}

impl EventPermit<'_> {
    fn send(self, generation: u64, event: SessionEvent) {
        match self {
            Self::Plain(permit) => permit.send(event),
            Self::Tagged(permit) => permit.send(GenerationEvent { generation, event }),
        }
    }
}

impl EventSink {
    fn capacity(&self) -> usize {
        match self {
            Self::Plain(tx) => tx.capacity(),
            Self::Tagged(tx) => tx.capacity(),
        }
    }

    fn try_send(&self, generation: u64, event: SessionEvent) -> bool {
        match self {
            Self::Plain(tx) => tx.try_send(event).is_ok(),
            Self::Tagged(tx) => tx.try_send(GenerationEvent { generation, event }).is_ok(),
        }
    }

    /// Non-critical payloads may never consume the reserved control-critical slots.
    fn try_send_payload(&self, generation: u64, event: SessionEvent) {
        if self.capacity() > SESSION_EVENT_CONTROL_RESERVE {
            let _ = self.try_send(generation, event);
        }
    }

    /// Guaranteed-delivery send for lifecycle-critical events. Waits for capacity
    /// instead of silently dropping on a 200 ms timeout.
    async fn send_critical(&self, generation: u64, event: SessionEvent) {
        match self {
            Self::Plain(tx) => {
                let _ = tx.send(event).await;
            }
            Self::Tagged(tx) => {
                let _ = tx.send(GenerationEvent { generation, event }).await;
            }
        }
    }

    async fn reserve(&self) -> Option<EventPermit<'_>> {
        match self {
            Self::Plain(tx) => tx.reserve().await.ok().map(EventPermit::Plain),
            Self::Tagged(tx) => tx.reserve().await.ok().map(EventPermit::Tagged),
        }
    }
}

pub struct Ts3SessionClient {
    state: SyncMutex<Lifecycle>,
    /// Dedicated read-mostly voice handle so real-time `try_send_voice_frame` never
    /// contends with `state` lock holders (`is_connected`, `current_snapshot`, commands).
    voice_session: std::sync::RwLock<Option<Arc<ActiveSession>>>,
    event_sink: EventSink,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VoiceSubmission {
    Queued,
    Busy,
    Closed,
}

impl Ts3SessionClient {
    pub fn new() -> (Self, mpsc::Receiver<SessionEvent>) {
        let (event_tx, event_rx) = mpsc::channel(SESSION_EVENT_CHANNEL_CAPACITY);
        (Self::with_event_sink(EventSink::Plain(event_tx)), event_rx)
    }

    /// Creates a client whose events carry the connection generation so FFI layers can
    /// drop stale payloads across reconnects. Public untagged `new()` remains compatible.
    pub fn new_tagged() -> (Self, mpsc::Receiver<GenerationEvent>) {
        let (event_tx, event_rx) = mpsc::channel(SESSION_EVENT_CHANNEL_CAPACITY);
        (Self::with_event_sink(EventSink::Tagged(event_tx)), event_rx)
    }

    fn with_event_sink(event_sink: EventSink) -> Self {
        Self {
            state: SyncMutex::new(Lifecycle::default()),
            voice_session: std::sync::RwLock::new(None),
            event_sink,
        }
    }

    fn set_voice_session(&self, session: Option<Arc<ActiveSession>>) {
        let mut guard = self
            .voice_session
            .write()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *guard = session;
    }

    /// Synchronously invalidates the lifecycle, stops/aborts every active session, closes
    /// the UDP transport, and wakes in-flight command waiters. Used by FFI drop paths so a
    /// discarded client cannot leave a ghost transport or background event task alive.
    pub fn stop_active_sync(&self) {
        let (old, voice) = {
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            let old = state.invalidate();
            let voice = self
                .voice_session
                .write()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .take();
            (old, voice)
        };
        if let Some(session) = old {
            session.abort_sync();
        }
        if let Some(session) = voice {
            session.abort_sync();
        }
    }

    async fn active_session(&self) -> Option<Arc<ActiveSession>> {
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.session.as_ref().filter(|s| s.is_active()).cloned()
    }

    pub async fn is_connected(&self) -> bool {
        self.active_session().await.is_some()
    }

    /// Non-blocking transport-level connection check safe for UI status indicators and
    /// audio paths without acquiring the async lifecycle mutex.
    pub fn is_transport_connected_sync(&self) -> bool {
        let guard = self
            .voice_session
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.as_ref().is_some_and(|s| s.is_active())
    }

    /// Non-blocking transport telemetry snapshot (RTT, packet counters, address family).
    pub fn transport_diagnostics(&self) -> SessionDiagnostics {
        let guard = self
            .voice_session
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(session) = guard.as_ref().filter(|s| s.is_active()) else {
            return SessionDiagnostics::default();
        };
        let d = session.transport.diagnostics();
        SessionDiagnostics {
            connected: true,
            rtt_ms: d.rtt_ms,
            packets_sent: d.packets_sent,
            packets_received: d.packets_received,
            command_retransmits: d.command_retransmits,
            voice_packets_sent: d.voice_packets_sent,
            voice_packets_received: d.voice_packets_received,
            voice_read_failures: d.voice_read_failures,
            remote_is_ipv6: d.remote_is_ipv6,
        }
    }

    pub async fn current_snapshot(&self) -> SessionSnapshot {
        match self.active_session().await {
            Some(s) => s.snapshot_store.lock().await.snapshot(),
            None => SessionSnapshot::default(),
        }
    }

    /// Frames and markers take the same bounded FIFO, bound to the session at submission.
    pub fn try_send_voice_frame(&self, codec: OpusCodec, encoded_data: Vec<u8>) -> VoiceSubmission {
        let session = {
            let guard = self
                .voice_session
                .read()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            guard.as_ref().filter(|s| s.is_active()).cloned()
        };
        let Some(s) = session else {
            return VoiceSubmission::Closed;
        };
        let wire_codec = match codec {
            OpusCodec::OpusVoice => VoiceCodec::OpusVoice,
            OpusCodec::OpusMusic => VoiceCodec::OpusMusic,
        };
        match s.transport.try_send_voice(wire_codec, encoded_data) {
            Ok(()) => VoiceSubmission::Queued,
            Err(WireError::Io(err)) if err.kind() == std::io::ErrorKind::WouldBlock => {
                VoiceSubmission::Busy
            }
            Err(_) => VoiceSubmission::Closed,
        }
    }

    pub async fn send_voice_frame(&self, codec: OpusCodec, encoded_data: Vec<u8>) -> bool {
        self.try_send_voice_frame(codec, encoded_data) == VoiceSubmission::Queued
    }

    pub async fn send_voice_end_marker(&self, codec: OpusCodec) -> bool {
        self.send_voice_frame(codec, Vec::new()).await
    }
}
