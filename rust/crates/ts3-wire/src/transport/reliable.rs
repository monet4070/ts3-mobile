use std::{
    collections::BTreeMap,
    sync::Arc,
    time::{Duration, Instant},
};

use super::{
    send_udp, stats::TransportStats, OutgoingCommand, PacketType, UdpSocket, WireCodec, WireError,
};
use crate::{handshake::COMMAND_RESEND_INTERVAL, ParsedCommand};
use tokio::sync::oneshot;

type Receipt = oneshot::Sender<Result<(), WireError>>;

struct PendingAck {
    datagram: Vec<u8>,
    last_sent: Instant,
    deadline: Instant,
    receipt: Option<Receipt>,
    return_code: Option<Arc<str>>,
}

pub(super) struct Reliable {
    pending: BTreeMap<(PacketType, u16), PendingAck>,
    echoes_return_code: bool,
    stats: Arc<TransportStats>,
}

impl Reliable {
    pub(super) fn new(stats: Arc<TransportStats>) -> Self {
        Self {
            pending: BTreeMap::new(),
            echoes_return_code: false,
            stats,
        }
    }

    pub(super) async fn send(
        &mut self,
        socket: &UdpSocket,
        codec: &mut WireCodec,
        command: OutgoingCommand,
        low_priority: bool,
        timeout: Duration,
        reply: Option<Receipt>,
    ) -> Result<(), &'static str> {
        let fragments = match codec.encode_command(&command, low_priority) {
            Ok(fragments) => fragments,
            Err(err) => {
                if let Some(reply) = reply {
                    let _ = reply.send(Err(err));
                }
                return Err("command_encode_failed");
            }
        };
        // send_command_acked has an explicit transport ACK contract. A business
        // response may retire retries only for session commands submitted without it.
        let return_code = if reply.is_none() {
            command.return_code().map(Arc::<str>::from)
        } else {
            None
        };
        let now = Instant::now();
        let deadline = now + timeout;
        let mut receipts = Vec::new();
        for fragment in fragments {
            let key = (fragment.packet_type, fragment.packet_id);
            if self.pending.contains_key(&key) {
                return Err("command_sequence_in_use");
            }
            if let Err(err) = send_udp(socket, &fragment.datagram, true, &self.stats).await {
                if let Some(reply) = reply {
                    let _ = reply.send(Err(err));
                }
                // Even a failed first send has consumed sequence numbers in the codec.
                return Err("command_send_failed");
            }
            let receipt = reply.as_ref().map(|_| {
                let (tx, rx) = oneshot::channel();
                receipts.push(rx);
                tx
            });
            self.pending.insert(
                key,
                PendingAck {
                    datagram: fragment.datagram,
                    last_sent: now,
                    deadline,
                    receipt,
                    return_code: return_code.clone(),
                },
            );
        }
        if let Some(reply) = reply {
            tokio::spawn(async move {
                for receipt in receipts {
                    if let Err(err) = receipt.await.unwrap_or(Err(WireError::Closed)) {
                        let _ = reply.send(Err(err));
                        return;
                    }
                }
                let _ = reply.send(Ok(()));
            });
        }
        Ok(())
    }

    pub(super) fn acknowledge(&mut self, low: bool, id: u16) {
        let kind = if low {
            PacketType::CommandLow
        } else {
            PacketType::Command
        };
        if let Some(receipt) = self.pending.remove(&(kind, id)).and_then(|p| p.receipt) {
            let _ = receipt.send(Ok(()));
        }
    }

    /// A matching authenticated terminal result proves the whole command reached
    /// the peer, including when a server sent a plaintext ACK we discarded.
    /// Legacy peers that never echo `return_code` may retire only the sole
    /// session-submitted command (never explicit `send_command_acked` waiters).
    pub(super) fn observe_authenticated_reply(&mut self, command: &ParsedCommand) {
        match command.terminal_result() {
            Some((_, Some(code))) => {
                self.echoes_return_code = true;
                self.pending
                    .retain(|_, p| p.return_code.as_deref() != Some(code));
            }
            Some((_, None)) if !self.echoes_return_code => {
                let mut only_code: Option<Arc<str>> = None;
                let mut multiple = false;
                for p in self.pending.values() {
                    if p.receipt.is_none() {
                        if let Some(code) = &p.return_code {
                            match &only_code {
                                None => only_code = Some(Arc::clone(code)),
                                Some(existing) if existing.as_ref() == code.as_ref() => {}
                                Some(_) => {
                                    multiple = true;
                                    break;
                                }
                            }
                        }
                    }
                }
                if !multiple {
                    if let Some(only) = only_code {
                        self.pending.retain(|_, p| {
                            !(p.receipt.is_none()
                                && p.return_code.as_deref() == Some(only.as_ref()))
                        });
                    }
                }
            }
            _ => {}
        }
    }

    pub(super) async fn retry(
        &mut self,
        socket: &UdpSocket,
        now: Instant,
    ) -> Result<(), &'static str> {
        for pending in self.pending.values_mut() {
            if now >= pending.deadline {
                if let Some(reply) = pending.receipt.take() {
                    let _ = reply.send(Err(WireError::Timeout));
                }
                return Err("command_ack_timeout");
            }
            if now.duration_since(pending.last_sent) >= COMMAND_RESEND_INTERVAL {
                send_udp(socket, &pending.datagram, true, &self.stats)
                    .await
                    .map_err(|_| "command_send_failed")?;
                self.stats.record_command_retransmit();
                pending.last_sent = now;
            }
        }
        Ok(())
    }
}
