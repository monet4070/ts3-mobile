use super::classify::{classify_wire_error, resolve_remote_addrs};
use super::*;
use crate::models::{DisconnectOutcome, ServerConfig, DEFAULT_DISCONNECT_REASON};
use std::net::SocketAddr;
use tokio::task::JoinSet;
use tokio::time::{timeout_at, Instant};
use ts3_crypto::LocalIdentity;
use ts3_wire::{HandshakeConfig, ParsedCommand, TransportEvent};

const HAPPY_EYEBALLS_STAGGER: Duration = Duration::from_millis(300);

fn cancelled() -> ConnectionStatus {
    ConnectionStatus {
        phase: ConnectionPhase::Disconnected,
        ..Default::default()
    }
}

fn handshake_config(
    addr: SocketAddr,
    config: &ServerConfig,
    identity: &LocalIdentity,
) -> HandshakeConfig {
    let mut hs = HandshakeConfig::new(addr, config.nickname.clone());
    // Bind HWID to this identity (matching Android's `client.setHWID(identity.uid.toBase64())`)
    // instead of reusing one shared default HWID across all devices and identities.
    hs.hwid = identity.uid();
    hs.server_password = config.password.clone();
    if let Some(cid) = config.default_channel_id {
        hs.default_channel = cid.to_string();
        hs.default_channel_password = config.channel_password.clone();
    }
    hs
}

async fn open_transport(
    config: &ServerConfig,
    identity: &LocalIdentity,
) -> Result<(WireTransport, ParsedCommand, mpsc::Receiver<TransportEvent>), ConnectionStatus> {
    let addrs = resolve_remote_addrs(&config.host, config.port)
        .await
        .map_err(|detail| ConnectionStatus {
            phase: ConnectionPhase::Error,
            detail: Some(detail),
            retryable: true,
            ..Default::default()
        })?;
    if addrs.len() == 1 {
        let hs = handshake_config(addrs[0], config, identity);
        return WireTransport::connect(hs, identity)
            .await
            .map_err(|err| classify_wire_error(&err));
    }

    let mut set = JoinSet::new();
    let mut pending = addrs.into_iter();
    let mut last_err: Option<WireError> = None;

    if let Some(first) = pending.next() {
        let hs = handshake_config(first, config, identity);
        let id = identity.clone();
        set.spawn(async move { WireTransport::connect(hs, &id).await });
    }

    while !set.is_empty() {
        let next_attempt = tokio::time::sleep(HAPPY_EYEBALLS_STAGGER);
        tokio::pin!(next_attempt);
        let next_is_available = pending.len() > 0;

        tokio::select! {
            biased;
            joined = set.join_next() => {
                match joined {
                    Some(Ok(Ok(conn))) => {
                        set.abort_all();
                        return Ok(conn);
                    }
                    Some(Ok(Err(err @ WireError::ServerRejected { .. }))) => {
                        // Never retry an explicit server refusal on sibling IPs.
                        set.abort_all();
                        return Err(classify_wire_error(&err));
                    }
                    Some(Ok(Err(err))) => {
                        last_err = Some(err);
                        if let Some(addr) = pending.next() {
                            let hs = handshake_config(addr, config, identity);
                            let id = identity.clone();
                            set.spawn(async move { WireTransport::connect(hs, &id).await });
                        }
                    }
                    Some(Err(_)) => {
                        last_err = Some(WireError::Closed);
                    }
                    None => break,
                }
            }
            _ = &mut next_attempt, if next_is_available => {
                if let Some(addr) = pending.next() {
                    let hs = handshake_config(addr, config, identity);
                    let id = identity.clone();
                    set.spawn(async move { WireTransport::connect(hs, &id).await });
                }
            }
        }
    }

    Err(classify_wire_error(&last_err.unwrap_or(WireError::Timeout)))
}

struct ConnectSessionGuard {
    session: Option<Arc<ActiveSession>>,
}

impl ConnectSessionGuard {
    fn new(session: Arc<ActiveSession>) -> Self {
        Self {
            session: Some(session),
        }
    }

    fn disarm(&mut self) {
        self.session = None;
    }
}

impl Drop for ConnectSessionGuard {
    fn drop(&mut self) {
        if let Some(session) = self.session.take() {
            session.stop();
            if let Ok(handle) = tokio::runtime::Handle::try_current() {
                handle.spawn(async move {
                    session.teardown().await;
                });
            }
        }
    }
}

impl Ts3SessionClient {
    async fn emit_status(&self, generation: u64, status: ConnectionStatus) {
        let Some(permit) = self.event_sink.reserve().await else {
            return;
        };
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.generation == generation {
            permit.send(generation, SessionEvent::StatusChanged(status));
        }
    }

    async fn emit_pre_connect_error(&self, status: ConnectionStatus) {
        let generation = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .generation;
        if !self.is_connected().await {
            self.event_sink
                .send_critical(generation, SessionEvent::StatusChanged(status))
                .await;
        }
    }

    pub async fn connect(
        &self,
        config: ServerConfig,
        identity_ini: &str,
    ) -> Result<SessionSnapshot, ConnectionStatus> {
        let config = config.normalized();
        if let Some(msg) = config.validation_error() {
            let status = ConnectionStatus {
                phase: ConnectionPhase::Error,
                detail: Some(msg.into()),
                ..Default::default()
            };
            self.emit_pre_connect_error(status.clone()).await;
            return Err(status);
        }
        let identity = match LocalIdentity::from_ini(identity_ini) {
            Ok(id) => id,
            Err(_) => {
                let status = ConnectionStatus {
                    phase: ConnectionPhase::Error,
                    detail: Some("Invalid identity material".into()),
                    ..Default::default()
                };
                self.emit_pre_connect_error(status.clone()).await;
                return Err(status);
            }
        };
        let (cancel, cancelled_rx) = oneshot::channel();
        let (generation, old) = {
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            let old = state.invalidate();
            self.set_voice_session(None);
            state.connecting = Some(cancel);
            (state.generation, old)
        };
        if let Some(old) = old {
            old.teardown().await;
        }
        tokio::select! {
            biased;
            _ = cancelled_rx => Err(cancelled()),
            result = self.connect_generation(generation, &config, &identity) => result,
        }
    }

    async fn connect_generation(
        &self,
        generation: u64,
        config: &ServerConfig,
        identity: &LocalIdentity,
    ) -> Result<SessionSnapshot, ConnectionStatus> {
        self.emit_status(
            generation,
            ConnectionStatus {
                phase: ConnectionPhase::Connecting,
                ..Default::default()
            },
        )
        .await;
        let (transport, init, rx) = match open_transport(config, identity).await {
            Ok(connection) => connection,
            Err(status) => {
                self.emit_status(generation, status.clone()).await;
                return Err(status);
            }
        };
        let mut store = SessionSnapshotStore::new();
        store.set_own_client_id(i32::from(transport.client_id()));
        store.apply_command(&init);
        let initial = store.snapshot();
        let session = Arc::new(ActiveSession {
            generation,
            transport,
            snapshot_store: Mutex::new(store),
            commands: CommandTurn::new(),
            file_replies: FileReplies::default(),
            self_leave_tx: SyncMutex::new(None),
            file_slot_lock: Arc::new(Mutex::new(())),
            next_ft_id: AtomicU32::new(1),
            own_uid: identity.uid(),
            stopped: watch::channel(false).0,
            own_channel: watch::channel(initial.current_channel_id()).0,
            event_task: OnceLock::new(),
        });
        let mut connect_guard = ConnectSessionGuard::new(session.clone());
        {
            // Reserve from the protected control slots outside the lock. Non-critical
            // producers never consume this reserve, so Connected+Snapshot cannot be
            // dropped by the old 200 ms timeout even under heavy event load.
            let connected_permit = self.event_sink.reserve().await;
            let snapshot_permit = if connected_permit.is_some() {
                self.event_sink.reserve().await
            } else {
                None
            };
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if state.generation != generation {
                return Err(cancelled());
            }
            state.session = Some(session.clone());
            self.set_voice_session(Some(session.clone()));
            if let (Some(connected), Some(snapshot)) = (connected_permit, snapshot_permit) {
                connected.send(
                    generation,
                    SessionEvent::StatusChanged(ConnectionStatus {
                        phase: ConnectionPhase::Connected,
                        ..Default::default()
                    }),
                );
                snapshot.send(generation, SessionEvent::SnapshotChanged(initial));
            }
            let task = tokio::spawn(events::run(
                rx,
                Arc::downgrade(&session),
                self.event_sink.clone(),
                generation,
            ));
            session.event_task.set(task.abort_handle()).unwrap();
        }
        for (name, secs) in [
            ("channelsubscribeall", 4),
            ("servergrouplist", 3),
            ("channelgrouplist", 3),
        ] {
            if !session.is_active() {
                return Err(cancelled());
            }
            // These are best-effort subscriptions. A rejected group query doesn't invalidate login.
            let _ = execute_turn_command(
                &session,
                OutgoingCommand::new(name),
                Duration::from_secs(secs),
            )
            .await;
        }
        let resolved_uid = queries::resolve_server_uid(&session).await;
        let snapshot = {
            let mut store = session.snapshot_store.lock().await;
            if let Some(uid) = &resolved_uid {
                store.set_server_uid(uid.as_str().to_owned());
            }
            let snapshot = store.snapshot();
            if resolved_uid.is_some() && session.is_active() {
                self.event_sink
                    .try_send_payload(generation, SessionEvent::SnapshotChanged(snapshot.clone()));
            }
            snapshot
        };
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.generation != generation || !session.is_active() {
            return Err(cancelled());
        }
        connect_guard.disarm();
        Ok(snapshot)
    }

    pub async fn close(&self) {
        let old = {
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            self.set_voice_session(None);
            state.invalidate()
        };
        if let Some(session) = old {
            session.teardown().await;
        }
    }

    /// A transport ACK alone never confirms our departure.
    pub async fn disconnect_bounded(
        &self,
        timeout: Duration,
        reason: Option<&str>,
    ) -> DisconnectOutcome {
        let deadline = Instant::now() + timeout;
        let (leave_tx, leave_rx) = oneshot::channel();
        let session = {
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            let Some(session) = state.session.as_ref().filter(|s| s.is_active()).cloned() else {
                self.set_voice_session(None);
                state.invalidate();
                return DisconnectOutcome::NoActiveSession;
            };
            *session
                .self_leave_tx
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(leave_tx);
            self.set_voice_session(None);
            state.invalidate();
            session
        };
        let cmd = OutgoingCommand::new("clientdisconnect")
            .param("reasonid", "8")
            .param("reasonmsg", reason.unwrap_or(DEFAULT_DISCONNECT_REASON));
        let remaining = deadline.saturating_duration_since(Instant::now());
        // Submit through the reliable resend queue for the full disconnect budget so a
        // server that sends plaintext ACKs cannot prematurely tear down the transport
        // before `notifyclientleftview` arrives.
        let (confirmed, failed) = if remaining.is_zero() {
            (false, false)
        } else if session
            .transport
            .try_submit_command(cmd, remaining)
            .is_err()
        {
            (false, true)
        } else {
            match timeout_at(deadline, leave_rx).await {
                Ok(Ok(())) => (true, false),
                Ok(Err(_)) => (false, true),
                Err(_) => (false, false),
            }
        };
        if timeout_at(deadline, session.teardown()).await.is_err() {
            session.abort_sync();
        }
        // An expired leave budget still permits immediate delivery. Never block
        // indefinitely or leave a detached sender racing the next generation.
        let terminal = SessionEvent::StatusChanged(cancelled());
        if Instant::now() >= deadline {
            self.event_sink.try_send(session.generation, terminal);
        } else if let Ok(Some(permit)) = timeout_at(deadline, self.event_sink.reserve()).await {
            permit.send(session.generation, terminal);
        }
        if confirmed {
            DisconnectOutcome::ServerConfirmed
        } else if failed {
            DisconnectOutcome::Failed
        } else {
            DisconnectOutcome::TimedOut
        }
    }
}
