use super::*;
use crate::snapshot::AppliedNotification;
use std::sync::Weak;
use ts3_wire::{ParsedCommand, TransportEvent};

pub(super) async fn run(
    mut rx: mpsc::Receiver<TransportEvent>,
    session: Weak<ActiveSession>,
    tx: EventSink,
    generation: u64,
) {
    while let Some(event) = rx.recv().await {
        let Some(session) = session.upgrade() else {
            return;
        };
        // After detachment only the matching leave signal or transport closure matters.
        if *session.stopped.borrow()
            && !matches!(
                &event,
                TransportEvent::Command(cmd)
                    if cmd.name.eq_ignore_ascii_case("notifyclientleftview")
            )
            && !matches!(&event, TransportEvent::TransportClosed { .. })
        {
            continue;
        }
        match event {
            TransportEvent::Command(mut cmd) => {
                if session.file_replies.receive(&cmd) || session.commands.receive(&mut cmd) {
                    continue;
                }
                if let Some(reason) = apply(&session, &tx, generation, cmd).await {
                    end(&session, &tx, generation, reason, false).await;
                    return;
                }
            }
            TransportEvent::Voice(voice) => {
                if tx.capacity() <= SESSION_EVENT_CONTROL_RESERVE {
                    continue;
                }
                let codec = match voice.codec {
                    VoiceCodec::OpusVoice => OpusCodec::OpusVoice,
                    VoiceCodec::OpusMusic => OpusCodec::OpusMusic,
                    _ => {
                        tx.try_send_payload(
                            generation,
                            SessionEvent::VoicePacketReadFailure {
                                reason: "unsupported_codec".into(),
                            },
                        );
                        continue;
                    }
                };
                tx.try_send_payload(
                    generation,
                    SessionEvent::VoiceFrame(VoiceFrame {
                        client_id: i32::from(voice.client_id),
                        packet_id: voice.packet_id,
                        codec,
                        encoded_data: voice.codec_data,
                        is_whisper: voice.is_whisper,
                    }),
                );
            }
            TransportEvent::VoiceReadFailure { reason } => {
                tx.try_send_payload(
                    generation,
                    SessionEvent::VoicePacketReadFailure {
                        reason: reason.into(),
                    },
                );
            }
            TransportEvent::TransportClosed { reason } => {
                // Wake any in-flight `disconnect_bounded` waiter immediately if the
                // underlying UDP transport closed before `notifyclientleftview` arrived.
                let _ = session
                    .self_leave_tx
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner())
                    .take();
                end(&session, &tx, generation, reason, true).await;
                return;
            }
        }
    }
}

async fn apply(
    session: &ActiveSession,
    tx: &EventSink,
    generation: u64,
    cmd: ParsedCommand,
) -> Option<String> {
    let (applied, snap) = {
        let mut store = session.snapshot_store.lock().await;
        let applied = store.apply_command(&cmd);
        let snapshot = matches!(
            applied,
            AppliedNotification::SnapshotUpdated {
                self_left: false,
                ..
            }
        )
        .then(|| store.snapshot());
        // This signal belongs to this session and does not depend on room in the UI queue.
        if let Some(snap) = &snapshot {
            let current = snap.current_channel_id();
            session.own_channel.send_if_modified(|previous| {
                let changed = *previous != current;
                *previous = current;
                changed
            });
        }
        (applied, snapshot)
    };
    match applied {
        AppliedNotification::SnapshotUpdated {
            self_left: true, ..
        } => {
            if let Some(leave) = session
                .self_leave_tx
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .take()
            {
                let _ = leave.send(());
            }
            return Some("self_left".into());
        }
        _ if *session.stopped.borrow() => return None,
        AppliedNotification::SnapshotUpdated { own_moved_to, .. } => {
            if let Some(target_channel_id) = own_moved_to {
                // Critical lifecycle hint: protected reserve + wait, never silently dropped.
                tx.send_critical(
                    generation,
                    SessionEvent::OwnChannelMoved { target_channel_id },
                )
                .await;
            }
            if let Some(snapshot) = snap {
                // Snapshots are full-state views; never block command/file reply routing
                // if a slow consumer fills the reserved event backlog.
                tx.try_send_payload(generation, SessionEvent::SnapshotChanged(snapshot));
            }
        }
        AppliedNotification::TextMessage(msg) => {
            tx.try_send_payload(generation, SessionEvent::TextMessage(msg));
        }
        AppliedNotification::Poke(poke) => {
            tx.try_send_payload(generation, SessionEvent::Poke(poke));
        }
        AppliedNotification::Ignored => {}
    }
    None
}

async fn end(
    session: &ActiveSession,
    tx: &EventSink,
    generation: u64,
    reason: String,
    retryable: bool,
) {
    // A graceful disconnect already owns the final status and consumes the leave signal.
    if !session.stopped.send_replace(true) {
        session.commands.close();
        // Terminal status is held in the reserved control slots and sent to completion;
        // it must never be silently discarded by a 200 ms saturation timeout.
        tx.send_critical(
            generation,
            SessionEvent::StatusChanged(ConnectionStatus {
                phase: ConnectionPhase::Disconnected,
                detail: Some(reason),
                retryable,
                ..Default::default()
            }),
        )
        .await;
        session.transport.close().await;
    }
}
