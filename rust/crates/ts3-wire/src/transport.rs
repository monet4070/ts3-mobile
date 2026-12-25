use std::{
    net::{IpAddr, SocketAddr},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::{Duration, Instant},
};

mod receive_history;
mod reliable;
mod stats;
mod voice;

use receive_history::{PendingPings, VoiceHistory};
pub use stats::TransportDiagnostics;
use stats::TransportStats;

use crate::handshake::run_handshake;
use crate::{
    codec::{DecodedServerPacket, WireCodec},
    error::WireError,
    escape::{OutgoingCommand, ParsedCommand},
    packet::{IncomingVoicePacket, PacketType, ServerHeader, VoiceCodec},
};
use tokio::{
    net::UdpSocket,
    sync::{mpsc, oneshot},
    task::JoinHandle,
};
use ts3_crypto::{generate_ephemeral_ed25519, LocalIdentity};

// Preserve the bundled TS3j version, platform and signature as one protocol profile.
// This label is visible to the server and does not describe the host OS.
const DEFAULT_CLIENT_VERSION: &str = "3.?.? [Build: 5680278000]";
const DEFAULT_CLIENT_PLATFORM: &str = "Windows";
const DEFAULT_CLIENT_VERSION_SIGN: &str =
    "DX5NIYLvfJEUjuIbCidnoeozxIDRRkpq3I9vVMBmE9L2qnekOoBzSenkzsg2lC9CMv8K5hkEzhr2TYUYSwUXCg==";
const DEFAULT_HWID: &str = "+LyYqbDqOvEEpN5pdAbF8/v5kZ0=";

const KEEPALIVE_PING_INTERVAL: Duration = Duration::from_secs(1);
const DEFAULT_WATCHDOG_TIMEOUT: Duration = Duration::from_secs(15);
const TRANSIENT_READ_BACKOFF: Duration = Duration::from_millis(100);
const EVENT_CHANNEL_CAPACITY: usize = 256;
/// Keep headroom in `event_tx` exclusively for control/command events so voice bursts
/// cannot saturate the channel and stall ACK/keepalive processing.
const EVENT_CONTROL_RESERVE: usize = 64;
const COMMAND_QUEUE_CAPACITY: usize = 128;
const VOICE_QUEUE_CAPACITY: usize = 256;

#[derive(Clone)]
pub struct HandshakeConfig {
    pub remote_addr: SocketAddr,
    pub nickname: String,
    pub server_password: String,
    pub default_channel: String,
    pub default_channel_password: String,
    pub client_version: String,
    pub client_platform: String,
    pub client_version_sign: String,
    pub hwid: String,
    pub connect_timeout: Duration,
    pub watchdog_timeout: Duration,
}

impl std::fmt::Debug for HandshakeConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("HandshakeConfig").finish_non_exhaustive()
    }
}

impl HandshakeConfig {
    pub fn new(remote_addr: SocketAddr, nickname: impl Into<String>) -> Self {
        Self {
            remote_addr,
            nickname: nickname.into(),
            server_password: String::new(),
            default_channel: String::new(),
            default_channel_password: String::new(),
            client_version: DEFAULT_CLIENT_VERSION.to_string(),
            client_platform: DEFAULT_CLIENT_PLATFORM.to_string(),
            client_version_sign: DEFAULT_CLIENT_VERSION_SIGN.to_string(),
            hwid: DEFAULT_HWID.to_string(),
            connect_timeout: Duration::from_secs(12),
            watchdog_timeout: DEFAULT_WATCHDOG_TIMEOUT,
        }
    }
}

/// Incoming events emitted by the async UDP transport loop after handshake completion.
#[derive(Debug)]
pub enum TransportEvent {
    Command(ParsedCommand),
    Voice(IncomingVoicePacket),
    VoiceReadFailure { reason: &'static str },
    TransportClosed { reason: String },
}

enum CommandRequest {
    ReliableCommand {
        command: OutgoingCommand,
        low_priority: bool,
        timeout: Duration,
        reply: Option<oneshot::Sender<Result<(), WireError>>>,
    },
    Shutdown,
}

struct VoiceOutbound {
    codec: VoiceCodec,
    data: Vec<u8>,
}

/// Connected async UDP transport handling reliable commands, voice transmission,
/// keepalive PING/PONG, and transient routing error tolerance.
pub struct WireTransport {
    remote_addr: SocketAddr,
    client_id: u16,
    connected: Arc<AtomicBool>,
    stats: Arc<TransportStats>,
    command_tx: mpsc::Sender<CommandRequest>,
    voice_tx: mpsc::Sender<VoiceOutbound>,
    io_task: std::sync::Mutex<Option<JoinHandle<()>>>,
}

impl Drop for WireTransport {
    fn drop(&mut self) {
        self.connected.store(false, Ordering::Release);
        if let Ok(mut guard) = self.io_task.lock() {
            if let Some(task) = guard.take() {
                task.abort();
            }
        }
    }
}

impl WireTransport {
    /// Performs the TeamSpeak `INIT1` and crypto handshake and spawns the
    /// background UDP I/O task. Returns `(transport, initserver_command, event_rx)`.
    pub async fn connect(
        config: HandshakeConfig,
        identity: &LocalIdentity,
    ) -> Result<(Self, ParsedCommand, mpsc::Receiver<TransportEvent>), WireError> {
        let bind_addr: SocketAddr = match config.remote_addr.ip() {
            IpAddr::V4(_) => ([0, 0, 0, 0], 0).into(),
            IpAddr::V6(_) => ([0u16; 8], 0).into(),
        };
        let socket = UdpSocket::bind(bind_addr).await?;
        socket.connect(config.remote_addr).await?;

        let mut codec = WireCodec::new();
        let deadline = Instant::now() + config.connect_timeout;

        let (initserver_cmd, early_commands) = run_handshake(
            &socket,
            &mut codec,
            &config,
            identity,
            deadline,
            generate_ephemeral_ed25519,
        )
        .await?;

        let client_id = initserver_cmd
            .first_row()
            .and_then(|r| r.get_u32("aclid"))
            .and_then(|v| u16::try_from(v).ok())
            .ok_or_else(|| WireError::Protocol("initserver missing valid aclid".into()))?;
        codec.set_client_id(client_id);

        let (event_tx, event_rx) = mpsc::channel(EVENT_CHANNEL_CAPACITY);

        let (command_tx, command_rx) = mpsc::channel(COMMAND_QUEUE_CAPACITY);
        let (voice_tx, voice_rx) = mpsc::channel(VOICE_QUEUE_CAPACITY);
        let connected = Arc::new(AtomicBool::new(true));
        let connected_bg = Arc::clone(&connected);
        let stats = Arc::new(TransportStats::new(config.remote_addr.is_ipv6()));
        let stats_bg = Arc::clone(&stats);
        let watchdog = config.watchdog_timeout;

        let io_task = tokio::spawn(async move {
            for cmd in early_commands {
                if event_tx.send(TransportEvent::Command(cmd)).await.is_err() {
                    connected_bg.store(false, Ordering::Release);
                    return;
                }
            }
            run_io_loop(IoLoopContext {
                socket,
                codec,
                command_rx,
                voice_rx,
                event_tx,
                connected: connected_bg,
                stats: stats_bg,
                watchdog_timeout: watchdog,
            })
            .await;
        });

        Ok((
            Self {
                remote_addr: config.remote_addr,
                client_id,
                connected,
                stats,
                command_tx,
                voice_tx,
                io_task: std::sync::Mutex::new(Some(io_task)),
            },
            initserver_cmd,
            event_rx,
        ))
    }

    pub fn remote_addr(&self) -> SocketAddr {
        self.remote_addr
    }

    pub fn client_id(&self) -> u16 {
        self.client_id
    }

    pub fn is_connected(&self) -> bool {
        self.connected.load(Ordering::Acquire)
    }

    pub fn diagnostics(&self) -> TransportDiagnostics {
        self.stats.snapshot()
    }

    /// Sends a reliable `COMMAND` and waits until all its fragments are ACKed by the server.
    pub async fn send_command_acked(
        &self,
        command: OutgoingCommand,
        timeout: Duration,
    ) -> Result<(), WireError> {
        let (reply_tx, reply_rx) = oneshot::channel();
        self.command_tx
            .send(CommandRequest::ReliableCommand {
                command,
                low_priority: false,
                timeout,
                reply: Some(reply_tx),
            })
            .await
            .map_err(|_| WireError::Closed)?;
        reply_rx.await.map_err(|_| WireError::Closed)?
    }

    /// Queues a reliable command synchronously. Once accepted, the transport owns
    /// retransmission even when the caller stops waiting for the business reply.
    pub fn try_submit_command(
        &self,
        command: OutgoingCommand,
        timeout: Duration,
    ) -> Result<(), WireError> {
        if !self.is_connected() {
            return Err(WireError::Closed);
        }
        self.command_tx
            .try_send(CommandRequest::ReliableCommand {
                command,
                low_priority: false,
                timeout,
                reply: None,
            })
            .map_err(queue_error)
    }

    /// Enqueues a single encoded Opus voice frame (or empty end-of-talkspurt marker) without blocking.
    pub fn try_send_voice(&self, codec: VoiceCodec, data: Vec<u8>) -> Result<(), WireError> {
        if !self.is_connected() {
            return Err(WireError::Closed);
        }
        self.voice_tx
            .try_send(VoiceOutbound { codec, data })
            .map_err(queue_error)
    }

    /// Closes the underlying UDP transport and stops the background I/O loop promptly.
    pub async fn close(&self) {
        self.connected.store(false, Ordering::Release);
        let _ = self.command_tx.try_send(CommandRequest::Shutdown);
        let handle = self
            .io_task
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take();
        if let Some(handle) = handle {
            handle.abort();
            let _ = handle.await;
        }
    }

    /// Synchronously stops the UDP I/O task and closes the socket without waiting.
    /// Used by FFI `Drop`/`stop_active_sync` so dropping a client cannot leave a
    /// background ghost connection alive.
    pub fn abort_sync(&self) {
        self.connected.store(false, Ordering::Release);
        let _ = self.command_tx.try_send(CommandRequest::Shutdown);
        let handle = self
            .io_task
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take();
        if let Some(handle) = handle {
            handle.abort();
        }
    }
}

fn queue_error<T>(err: mpsc::error::TrySendError<T>) -> WireError {
    match err {
        mpsc::error::TrySendError::Closed(_) => WireError::Closed,
        mpsc::error::TrySendError::Full(_) => WireError::Io(std::io::ErrorKind::WouldBlock.into()),
    }
}

struct IoLoopContext {
    socket: UdpSocket,
    codec: WireCodec,
    command_rx: mpsc::Receiver<CommandRequest>,
    voice_rx: mpsc::Receiver<VoiceOutbound>,
    event_tx: mpsc::Sender<TransportEvent>,
    connected: Arc<AtomicBool>,
    stats: Arc<TransportStats>,
    watchdog_timeout: Duration,
}

async fn run_io_loop(ctx: IoLoopContext) {
    let IoLoopContext {
        socket,
        mut codec,
        mut command_rx,
        mut voice_rx,
        event_tx,
        connected,
        stats,
        watchdog_timeout,
    } = ctx;
    let mut recv_buf = crate::datagram::receive_buffer(crate::packet::MAX_BUNDLE_DATAGRAM);
    let mut reliable = reliable::Reliable::new(Arc::clone(&stats));
    let mut pending_pings = PendingPings::default();
    let mut recent_voice = VoiceHistory::default();
    let mut last_server_activity = Instant::now();
    let mut last_ping_sent = Instant::now();
    let mut tick = tokio::time::interval(Duration::from_millis(100));
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    let close_reason = 'io: loop {
        if !connected.load(Ordering::Acquire) {
            break 'io "closed".to_string();
        }
        tokio::select! {
            recv_res = socket.recv(&mut recv_buf) => {
                match recv_res {
                    Ok(len) => {
                        stats.record_received();
                        let Ok((header, body)) = ServerHeader::split_datagram(&recv_buf[..len]) else {
                            continue;
                        };
                        match codec.decode_server_packet(header, body) {
                            Ok(DecodedServerPacket::Command { packet_type, ack_packet_id, commands }) => {
                                last_server_activity = Instant::now();
                                if let Ok(ack) = codec.encode_ack(ack_packet_id, packet_type == PacketType::CommandLow) {
                                    let _ = send_udp(&socket, &ack, true, &stats).await;
                                }
                                for cmd in commands {
                                    reliable.observe_authenticated_reply(&cmd);
                                    if event_tx.send(TransportEvent::Command(cmd)).await.is_err() {
                                        break 'io "event_receiver_dropped".to_string();
                                    }
                                }
                            }
                            Ok(DecodedServerPacket::Voice(voice)) => {
                                stats.record_voice_received();
                                let now = Instant::now();
                                if recent_voice.is_new(&recv_buf[..len], now) {
                                    last_server_activity = now;
                                    voice::dispatch(voice, header.flags, &event_tx);
                                }
                            }
                            Ok(DecodedServerPacket::Ping { packet_id }) => {
                                last_server_activity = Instant::now();
                                let pong = codec.encode_pong(packet_id);
                                let _ = send_udp(&socket, &pong, true, &stats).await;
                            }
                            Ok(DecodedServerPacket::Pong { acked_ping_id }) => {
                                let now = Instant::now();
                                if let Some(rtt) = pending_pings.acknowledge(acked_ping_id, now) {
                                    last_server_activity = now;
                                    stats.set_rtt_ms(u32::try_from(rtt.as_millis()).unwrap_or(u32::MAX - 1));
                                }
                            }
                            Ok(DecodedServerPacket::Ack { low_priority, acked_packet_id }) => {
                                last_server_activity = Instant::now();
                                reliable.acknowledge(low_priority, acked_packet_id);
                            }
                            Ok(DecodedServerPacket::Init1(_)) => {}
                            Err(WireError::Protocol(reason)) => {
                                break 'io format!("protocol error: {reason}");
                            }
                            Err(err) if header.packet_type.is_voice() => {
                                voice::report_failure(&err, &event_tx, &stats);
                            }
                            Err(_) => continue,
                        }
                    }
                    Err(io_err) => {
                        if WireError::is_transient_datagram_io(&io_err) {
                            tokio::time::sleep(TRANSIENT_READ_BACKOFF).await;
                        } else {
                            break 'io format!("udp read error: {io_err}");
                        }
                    }
                }
            }
            req = command_rx.recv() => {
                match req {
                    Some(CommandRequest::ReliableCommand { command, low_priority, timeout, reply }) => {
                        if let Err(reason) = reliable.send(
                            &socket, &mut codec, command, low_priority, timeout, reply
                        ).await {
                            break 'io reason.to_string();
                        }
                    }
                    Some(CommandRequest::Shutdown) | None => {
                        break 'io "closed".to_string();
                    }
                }
            }
            voice = voice_rx.recv() => {
                if let Some(VoiceOutbound { codec: voice_codec, data }) = voice {
                    if let Ok(dg) = codec.encode_voice(voice_codec, &data) {
                        if send_udp(&socket, &dg, true, &stats).await.is_ok() {
                            stats.record_voice_sent();
                        }
                    }
                }
            }
            _ = tick.tick() => {
                let now = Instant::now();
                if now.duration_since(last_server_activity) >= watchdog_timeout {
                    break 'io "watchdog_timeout".to_string();
                }

                if let Err(reason) = reliable.retry(&socket, now).await {
                    break 'io reason.to_string();
                }

                if now.duration_since(last_ping_sent) >= KEEPALIVE_PING_INTERVAL {
                    let (pid, ping) = codec.encode_ping();
                    if send_udp(&socket, &ping, true, &stats).await.is_ok() {
                        pending_pings.sent(pid, now);
                    }
                    last_ping_sent = now;
                }
            }
        }
    };

    connected.store(false, Ordering::Release);
    drop(reliable); // Wake any remaining ACK waiters before publishing closure.
    let _ = event_tx
        .send(TransportEvent::TransportClosed {
            reason: close_reason,
        })
        .await;
}

async fn send_udp(
    socket: &UdpSocket,
    datagram: &[u8],
    tolerate_transient: bool,
    stats: &TransportStats,
) -> Result<(), WireError> {
    match socket.send(datagram).await {
        Ok(_) => {
            stats.record_sent();
            Ok(())
        }
        Err(err) if tolerate_transient && WireError::is_transient_datagram_io(&err) => Ok(()),
        Err(err) => Err(WireError::Io(err)),
    }
}
