use super::FfiSessionListener;
use std::{
    collections::VecDeque,
    sync::{Arc, Condvar, Mutex},
};
use ts3_session::{ConnectionPhase, GenerationEvent, SessionEvent};

const CALLBACK_QUEUE_CAPACITY: usize = 512;
const CALLBACK_CONTROL_RESERVE: usize = 128;
const CALLBACK_CRITICAL_OVERFLOW: usize = 64;

struct CallbackQueueState {
    queue: VecDeque<GenerationEvent>,
    generation: u64,
    awaiting_connection: bool,
    closed: bool,
}

/// Decouples synchronous foreign callbacks from Tokio's async I/O worker pool so a slow
/// or blocking Swift callback can never starve UDP I/O, timers, or sibling clients.
pub(super) struct CallbackDispatcher {
    state: Mutex<CallbackQueueState>,
    ready: Condvar,
}

fn is_voice_event(event: &SessionEvent) -> bool {
    matches!(
        event,
        SessionEvent::VoiceFrame(_) | SessionEvent::VoicePacketReadFailure { .. }
    )
}

fn is_critical_event(event: &SessionEvent) -> bool {
    matches!(
        event,
        SessionEvent::StatusChanged(_) | SessionEvent::OwnChannelMoved { .. }
    )
}

fn is_payload_event(event: &SessionEvent) -> bool {
    matches!(
        event,
        SessionEvent::VoiceFrame(_)
            | SessionEvent::VoicePacketReadFailure { .. }
            | SessionEvent::TextMessage(_)
            | SessionEvent::Poke(_)
            | SessionEvent::SnapshotChanged(_)
            | SessionEvent::OwnChannelMoved { .. }
    )
}

impl CallbackDispatcher {
    pub(super) fn new() -> Arc<Self> {
        Arc::new(Self {
            state: Mutex::new(CallbackQueueState {
                queue: VecDeque::with_capacity(64),
                generation: 0,
                awaiting_connection: false,
                closed: false,
            }),
            ready: Condvar::new(),
        })
    }

    /// Starts a new FFI connection attempt. Drops queued events from the previous
    /// generation and filters any late voice/text/poke/snapshot payloads until the
    /// new attempt emits its own lifecycle status event.
    pub(super) fn begin_connection(&self) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.awaiting_connection = true;
        state.queue.clear();
    }

    /// Clears an in-progress "awaiting new connection" state when `connect()` fails
    /// before emitting a lifecycle event (e.g. local validation error).
    pub(super) fn finish_connection_attempt(&self) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.awaiting_connection = false;
    }

    pub(super) fn push(&self, tagged: GenerationEvent) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.closed {
            return;
        }
        if state.awaiting_connection {
            match &tagged.event {
                SessionEvent::StatusChanged(status) => {
                    let old_terminal = status.phase == ConnectionPhase::Disconnected
                        && tagged.generation <= state.generation;
                    if old_terminal {
                        return;
                    }
                    state.generation = tagged.generation;
                    state.awaiting_connection = false;
                    let generation = state.generation;
                    state.queue.retain(|queued| queued.generation == generation);
                }
                _ if is_payload_event(&tagged.event) => return,
                _ => return,
            }
        } else if tagged.generation < state.generation {
            return;
        } else if tagged.generation > state.generation {
            state.generation = tagged.generation;
            let generation = state.generation;
            state.queue.retain(|queued| queued.generation == generation);
        } else if state
            .queue
            .iter()
            .any(|queued| queued.generation != state.generation)
        {
            let generation = state.generation;
            state.queue.retain(|queued| queued.generation == generation);
        }

        let event = tagged.event;
        if is_voice_event(&event)
            && state.queue.len() >= CALLBACK_QUEUE_CAPACITY - CALLBACK_CONTROL_RESERVE
        {
            return;
        }
        // Always coalesce snapshots so the UI converges to the newest session state
        // without bloating the queue or getting stuck on a stale snapshot.
        if matches!(event, SessionEvent::SnapshotChanged(_)) {
            state
                .queue
                .retain(|existing| !matches!(existing.event, SessionEvent::SnapshotChanged(_)));
        }

        if state.queue.len() >= CALLBACK_QUEUE_CAPACITY {
            if let Some(pos) = state
                .queue
                .iter()
                .position(|queued| is_voice_event(&queued.event))
            {
                state.queue.remove(pos);
            } else if let Some(pos) = state.queue.iter().position(|queued| {
                !is_critical_event(&queued.event)
                    && !matches!(queued.event, SessionEvent::SnapshotChanged(_))
            }) {
                state.queue.remove(pos);
            } else if !is_critical_event(&event) {
                return;
            } else if state.queue.len() >= CALLBACK_QUEUE_CAPACITY + CALLBACK_CRITICAL_OVERFLOW {
                state.queue.pop_front();
            }
        }
        let generation = state.generation;
        state.queue.push_back(GenerationEvent { generation, event });
        self.ready.notify_one();
    }

    pub(super) fn pop_blocking(&self) -> Option<GenerationEvent> {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        loop {
            if state.closed {
                return None;
            }
            if let Some(ev) = state.queue.pop_front() {
                return Some(ev);
            }
            state = self
                .ready
                .wait(state)
                .unwrap_or_else(|poisoned| poisoned.into_inner());
        }
    }

    pub(super) fn close(&self) {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.closed = true;
        state.queue.clear();
        self.ready.notify_all();
    }
}

pub(super) fn dispatch_event(listener: &dyn FfiSessionListener, ev: SessionEvent) {
    match ev {
        SessionEvent::StatusChanged(s) => listener.on_status_changed(s.into()),
        SessionEvent::SnapshotChanged(snap) => listener.on_snapshot_changed(snap.into()),
        SessionEvent::VoiceFrame(f) => listener.on_voice_frame(f.into()),
        SessionEvent::TextMessage(m) => listener.on_text_message(m.into()),
        SessionEvent::Poke(p) => listener.on_poke(p.into()),
        SessionEvent::OwnChannelMoved { target_channel_id } => {
            listener.on_own_channel_moved(target_channel_id)
        }
        SessionEvent::VoicePacketReadFailure { reason } => {
            listener.on_voice_packet_read_failure(reason)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tagged(generation: u64, event: SessionEvent) -> GenerationEvent {
        GenerationEvent { generation, event }
    }

    fn status(phase: ConnectionPhase) -> SessionEvent {
        SessionEvent::StatusChanged(ts3_session::ConnectionStatus {
            phase,
            ..Default::default()
        })
    }

    impl CallbackDispatcher {
        fn take_all_for_test(&self) -> Vec<GenerationEvent> {
            let mut state = self.state.lock().unwrap();
            state.queue.drain(..).collect()
        }
    }

    #[test]
    fn new_connection_filters_stale_generation_payloads() {
        let dispatcher = CallbackDispatcher::new();
        dispatcher.begin_connection();
        dispatcher.push(tagged(
            1,
            SessionEvent::TextMessage(ts3_session::TextMessageEvent {
                target_mode: 1,
                invoker_id: 2,
                invoker_name: "old".into(),
                invoker_uid: "uid".into(),
                target_client_id: None,
                message: "stale".into(),
            }),
        ));
        assert!(dispatcher.take_all_for_test().is_empty());

        dispatcher.push(tagged(2, status(ConnectionPhase::Connecting)));
        dispatcher.push(tagged(
            1,
            SessionEvent::Poke(ts3_session::PokeEvent {
                invoker_id: 2,
                invoker_name: "old".into(),
                invoker_uid: "uid".into(),
                message: "stale poke".into(),
            }),
        ));
        dispatcher.push(tagged(
            2,
            SessionEvent::Poke(ts3_session::PokeEvent {
                invoker_id: 3,
                invoker_name: "new".into(),
                invoker_uid: "new-uid".into(),
                message: "fresh".into(),
            }),
        ));

        let events = dispatcher.take_all_for_test();
        assert_eq!(events.len(), 2);
        assert!(matches!(events[0].event, SessionEvent::StatusChanged(_)));
        assert_eq!(events[0].generation, 2);
        assert!(matches!(&events[1].event, SessionEvent::Poke(p) if p.message == "fresh"));
    }

    #[test]
    fn critical_terminal_status_survives_saturated_queue() {
        let dispatcher = CallbackDispatcher::new();
        dispatcher.begin_connection();
        dispatcher.push(tagged(1, status(ConnectionPhase::Connecting)));
        for i in 0..CALLBACK_QUEUE_CAPACITY {
            dispatcher.push(tagged(
                1,
                SessionEvent::TextMessage(ts3_session::TextMessageEvent {
                    target_mode: 1,
                    invoker_id: i as i32,
                    invoker_name: "n".into(),
                    invoker_uid: "u".into(),
                    target_client_id: None,
                    message: "m".into(),
                }),
            ));
        }
        dispatcher.push(tagged(1, status(ConnectionPhase::Disconnected)));
        let events = dispatcher.take_all_for_test();
        assert!(
            events.iter().any(|event| matches!(
                event.event,
                SessionEvent::StatusChanged(ref status) if status.phase == ConnectionPhase::Disconnected
            )),
            "terminal status was dropped under saturation"
        );
    }
}
