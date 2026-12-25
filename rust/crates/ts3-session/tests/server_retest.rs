//! Optional integration probes against an isolated, disposable official TS3 loopback server.
//! Never run against production servers; all tests are `#[ignore]` by default.

use std::{
    net::Ipv4Addr,
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc,
    },
    time::{Duration, Instant},
};

use tokio::{net::UdpSocket, time::timeout};
use ts3_crypto::LocalIdentity;
use ts3_session::{
    ChannelFileFailure, ConnectionFailureCategory, ConnectionPhase, ControlStatus,
    CreateChannelRequest, DisconnectOutcome, KickClientRequest, KickScope, LivenessProbeResult,
    MoveClientRequest, OwnPresence, ServerConfig, SessionEvent, TalkPowerRequest,
    TalkerGrantRequest, TextNotSentReason, TextSendOutcome, Ts3SessionClient,
};
use ts3_wire::{header_flags, PacketType, ServerHeader};

const WAIT: Duration = Duration::from_secs(5);

#[derive(Default)]
struct WireAudit {
    total_server_packets: AtomicU64,
    encrypted_acks: AtomicU64,
    plaintext_acks: AtomicU64,
    plaintext_acks_after_cmd: AtomicU64,
    plaintext_acks_nonzero_mac: AtomicU64,
    ack_newprotocol: AtomicU64,
    server_commands: AtomicU64,
    server_commands_low: AtomicU64,
    server_pongs: AtomicU64,
    server_compressed: AtomicU64,
}

impl WireAudit {
    fn observe_server_datagram(&self, buf: &[u8]) {
        self.total_server_packets.fetch_add(1, Ordering::Relaxed);
        let Ok(hdr) = ServerHeader::decode(buf) else {
            return;
        };
        if hdr.flags & header_flags::COMPRESSED != 0 {
            self.server_compressed.fetch_add(1, Ordering::Relaxed);
        }
        match hdr.packet_type {
            PacketType::Ack | PacketType::AckLow => {
                if hdr.flags & header_flags::UNENCRYPTED != 0 {
                    self.plaintext_acks.fetch_add(1, Ordering::Relaxed);
                    if self.server_commands.load(Ordering::Relaxed) >= 2 {
                        self.plaintext_acks_after_cmd
                            .fetch_add(1, Ordering::Relaxed);
                    }
                    if hdr.mac != [0u8; 8] {
                        self.plaintext_acks_nonzero_mac
                            .fetch_add(1, Ordering::Relaxed);
                    }
                } else {
                    self.encrypted_acks.fetch_add(1, Ordering::Relaxed);
                }
                if hdr.flags & header_flags::NEW_PROTOCOL != 0 {
                    self.ack_newprotocol.fetch_add(1, Ordering::Relaxed);
                }
            }
            PacketType::Command => {
                self.server_commands.fetch_add(1, Ordering::Relaxed);
            }
            PacketType::CommandLow => {
                self.server_commands_low.fetch_add(1, Ordering::Relaxed);
            }
            PacketType::Pong => {
                self.server_pongs.fetch_add(1, Ordering::Relaxed);
            }
            _ => {}
        }
    }
}

async fn start_audit_proxy(server_port: u16) -> (u16, Arc<WireAudit>, tokio::task::JoinHandle<()>) {
    let local = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
    let proxy_port = local.local_addr().unwrap().port();
    let remote = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
    remote
        .connect((Ipv4Addr::LOCALHOST, server_port))
        .await
        .unwrap();
    let audit = Arc::new(WireAudit::default());
    let audit_bg = Arc::clone(&audit);
    let task = tokio::spawn(async move {
        let mut client_addr = None;
        let mut up_buf = vec![0u8; 2048];
        let mut down_buf = vec![0u8; 2048];
        loop {
            tokio::select! {
                res = local.recv_from(&mut up_buf) => {
                    let Ok((n, addr)) = res else { break };
                    if !addr.ip().is_loopback() {
                        continue;
                    }
                    client_addr = Some(addr);
                    if remote.send(&up_buf[..n]).await.is_err() {
                        break;
                    }
                }
                res = remote.recv(&mut down_buf) => {
                    let Ok(n) = res else { break };
                    audit_bg.observe_server_datagram(&down_buf[..n]);
                    if let Some(addr) = client_addr {
                        if local.send_to(&down_buf[..n], addr).await.is_err() {
                            break;
                        }
                    }
                }
            }
        }
    });
    (proxy_port, audit, task)
}

fn loopback_config(port: u16, nickname: &str) -> ServerConfig {
    ServerConfig {
        host: Ipv4Addr::LOCALHOST.to_string(),
        port,
        nickname: nickname.to_string(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    }
}

/// Minimal valid 1x1 PNG image used to exercise real TCP avatar upload/download/delete.
const SAMPLE_PNG: &[u8] = &[
    0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x02, 0x00, 0x00, 0x00, 0x90, 0x77, 0x53,
    0xde, 0x00, 0x00, 0x00, 0x0c, 0x49, 0x44, 0x41, 0x54, 0x08, 0xd7, 0x63, 0xf8, 0xcf, 0xc0, 0x00,
    0x00, 0x03, 0x01, 0x01, 0x00, 0x18, 0xdd, 0x8d, 0xb0, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4e,
    0x44, 0xae, 0x42, 0x60, 0x82,
];

#[tokio::test]
#[ignore = "requires an isolated, disposable IPv4 loopback server"]
async fn local_server_round3_audit() {
    let port: u16 = std::env::var("TS3_LOOPBACK_PORT").unwrap().parse().unwrap();

    // 1. Wire-header audit + keepalive RTT + queries/controls.
    let (proxy_port, audit, proxy_task) = start_audit_proxy(port).await;
    let id_a = LocalIdentity::generate(10).unwrap();
    let (client_a, mut events_a) = Ts3SessionClient::new();
    let snap_a = client_a
        .connect(
            loopback_config(proxy_port, "AuditAlpha"),
            &id_a.export_ini(),
        )
        .await
        .expect("AuditAlpha login failed");
    let own_id_a = snap_a.own_client_id.expect("missing own_client_id");
    let default_ch = snap_a
        .current_channel_id()
        .expect("missing default channel");
    assert!(client_a.is_transport_connected_sync());

    // Wait >1.3s so at least one Ping/Pong keepalive completes and records RTT.
    tokio::time::sleep(Duration::from_millis(1400)).await;
    assert_eq!(
        client_a.verify_liveness(WAIT).await,
        LivenessProbeResult::ServerReplied
    );
    let diag = client_a.transport_diagnostics();
    eprintln!("round3 diagnostics after keepalive: {diag:?}");
    assert!(diag.connected);
    assert!(diag.packets_sent > 0 && diag.packets_received > 0);
    assert!(!diag.remote_is_ipv6);
    assert!(
        diag.rtt_ms.is_some(),
        "expected keepalive RTT sample after 1.4s"
    );

    // Balance audit commands across client_a and client_b so neither Guest session exceeds
    // TS3 3.13.9's default 150-point per-client command anti-flood window (error 524).
    let ch_info = client_a.channel_info(default_ch, WAIT).await;
    assert_eq!(ch_info.outcome.status, ControlStatus::Accepted);
    assert!(ch_info.details.is_some());

    // 2. Dual-client UID-checked poke + real TCP avatar upload/download/delete.
    let id_b = LocalIdentity::generate(10).unwrap();
    let (client_b, mut events_b) = Ts3SessionClient::new();
    let snap_b = client_b
        .connect(loopback_config(port, "AuditBeta"), &id_b.export_ini())
        .await
        .expect("AuditBeta login failed");
    let own_id_b = snap_b.own_client_id.expect("missing own_client_id B");
    let uid_b = id_b.uid();
    tokio::time::sleep(Duration::from_millis(200)).await;
    while events_b.try_recv().is_ok() {}
    while events_a.try_recv().is_ok() {}

    let cl_info = client_b.client_info(own_id_a, WAIT).await;
    assert_eq!(cl_info.outcome.status, ControlStatus::Accepted);
    assert!(cl_info.details.is_some());

    let presence = OwnPresence {
        away: true,
        away_message: "retest".into(),
        input_muted: true,
        output_muted: false,
    };
    assert_eq!(
        client_b.update_presence(&presence, WAIT).await.status,
        ControlStatus::Accepted
    );

    // Mismatched expected_uid must be blocked locally before sending on wire.
    assert_eq!(
        client_a
            .poke_client_checked(own_id_b, Some("wrong-uid"), "nope", WAIT)
            .await,
        TextSendOutcome::NotSent {
            reason: TextNotSentReason::SessionChanged
        }
    );
    assert_eq!(
        client_a
            .poke_client_checked(own_id_b, Some(&uid_b), "uid-verified-poke", WAIT)
            .await,
        TextSendOutcome::Accepted
    );
    timeout(WAIT, async {
        while let Some(ev) = events_b.recv().await {
            if let SessionEvent::Poke(p) = ev {
                assert_eq!(p.invoker_id, own_id_a);
                assert_eq!(p.message, "uid-verified-poke");
                return;
            }
        }
        panic!("event stream closed before poke arrived");
    })
    .await
    .expect("poke not received by peer");

    // Real TCP file transfer (port 30033): own avatar upload -> peer download -> clear avatar.
    let uploaded_avatar = client_b
        .upload_own_avatar(SAMPLE_PNG, WAIT)
        .await
        .expect("upload_own_avatar failed on official 3.13.9");
    let downloaded_avatar = client_a
        .download_server_image(&uploaded_avatar, WAIT)
        .await
        .expect("download_server_image failed on official 3.13.9");
    assert_eq!(downloaded_avatar, SAMPLE_PNG);
    client_b
        .clear_own_avatar(WAIT)
        .await
        .expect("clear_own_avatar failed on official 3.13.9");
    eprintln!("real TCP avatar upload/download/delete verified byte-for-byte on official 3.13.9");

    // Channel file listing + default Guest permission boundary check.
    let list_res = client_b.list_channel_files(default_ch, "/", "", WAIT).await;
    assert_eq!(list_res, Ok(Vec::new()));
    let dir = std::env::temp_dir().join(format!(
        "ts3-retest-files-{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&dir).unwrap();
    let src = dir.join("sample.bin");
    std::fs::write(&src, b"ts3-rust-round3-streaming").unwrap();
    let up_res = client_b
        .upload_channel_file_from_path(default_ch, "/round3_probe.bin", "", &src, false, WAIT, None)
        .await;
    eprintln!("channel file list=Ok(0), guest streaming upload={up_res:?}");
    assert!(matches!(
        up_res,
        Ok(()) | Err(ChannelFileFailure::PermissionDenied)
    ));
    let _ = std::fs::remove_dir_all(&dir);

    // 3. Temporary channel + UID-checked moderation controls (Channel Admin on temp channel).
    let unique_suffix = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis()
        % 100_000;
    let create_req = CreateChannelRequest {
        name: format!("Round3Temp-{unique_suffix}"),
        parent_channel_id: 0,
        password: String::new(),
        topic: "audit".into(),
        needed_talk_power: 10,
    };
    let create_out = client_a.create_temporary_channel(&create_req, WAIT).await;
    assert_eq!(
        create_out.status,
        ControlStatus::Accepted,
        "create_temporary_channel failed: {create_out:?}"
    );
    tokio::time::sleep(Duration::from_millis(300)).await;
    let temp_ch_id = client_a
        .current_snapshot()
        .await
        .current_channel_id()
        .expect("missing temp channel id");
    assert_ne!(temp_ch_id, default_ch);

    // Client B joins A's temporary channel so A has Channel Admin permissions over B.
    assert_eq!(
        client_b.join_channel(temp_ch_id, "", WAIT).await.status,
        ControlStatus::Accepted
    );
    tokio::time::sleep(Duration::from_millis(300)).await;

    // B requests talk power inside moderated temp channel; A grants talker with expected_uid.
    let talk_req = TalkPowerRequest {
        requested: true,
        message: "may i speak".into(),
    };
    assert_eq!(
        client_b
            .update_talk_power_request(&talk_req, WAIT)
            .await
            .status,
        ControlStatus::Accepted
    );
    let wrong_grant = TalkerGrantRequest {
        client_id: own_id_b,
        expected_uid: Some("wrong-uid".into()),
        grant: true,
    };
    assert_eq!(
        client_a.set_client_talker(&wrong_grant, WAIT).await.status,
        ControlStatus::NotSent
    );
    let grant_req = TalkerGrantRequest {
        client_id: own_id_b,
        expected_uid: Some(uid_b.clone()),
        grant: true,
    };
    let grant_out = client_a.set_client_talker(&grant_req, WAIT).await;
    eprintln!("set_client_talker outcome in temp channel: {grant_out:?}");
    assert_eq!(grant_out.status, ControlStatus::Accepted);

    // Move B out of temp_ch with wrong expected_uid -> NotSent; kick B from channel -> Accepted.
    let wrong_move = MoveClientRequest {
        client_id: own_id_b,
        expected_uid: Some("wrong-uid".into()),
        target_channel_id: default_ch,
        channel_password: String::new(),
    };
    assert_eq!(
        client_a.move_client(&wrong_move, WAIT).await.status,
        ControlStatus::NotSent
    );
    let kick_req = KickClientRequest {
        client_id: own_id_b,
        expected_uid: Some(uid_b),
        scope: KickScope::Channel,
        reason: "round3 check".into(),
    };
    let kick_out = client_a.kick_client(&kick_req, WAIT).await;
    eprintln!("kick_client outcome in temp channel: {kick_out:?}");
    assert_eq!(kick_out.status, ControlStatus::Accepted);
    eprintln!(
        "temp channel + join + UID-checked talk-power/talker/move-guard/kick verified on official 3.13.9"
    );

    // 4. Measure bounded disconnect timing and verify clean ServerConfirmed (no command_ack_timeout).
    let disc_start = Instant::now();
    assert_eq!(
        client_a.disconnect_bounded(WAIT, Some("audit done")).await,
        DisconnectOutcome::ServerConfirmed
    );
    let disc_ms = disc_start.elapsed().as_millis();
    assert_eq!(
        client_b.disconnect_bounded(WAIT, Some("audit done")).await,
        DisconnectOutcome::ServerConfirmed
    );

    proxy_task.abort();
    eprintln!(
        "wire audit: total={}, encrypted_acks={}, plaintext_acks={}, plaintext_acks_after_cmd={}, plaintext_acks_nonzero_mac={}, ack_newproto={}, cmds={}, cmds_low={}, pongs={}, compressed={}, disconnect_ms={}",
        audit.total_server_packets.load(Ordering::Relaxed),
        audit.encrypted_acks.load(Ordering::Relaxed),
        audit.plaintext_acks.load(Ordering::Relaxed),
        audit.plaintext_acks_after_cmd.load(Ordering::Relaxed),
        audit.plaintext_acks_nonzero_mac.load(Ordering::Relaxed),
        audit.ack_newprotocol.load(Ordering::Relaxed),
        audit.server_commands.load(Ordering::Relaxed),
        audit.server_commands_low.load(Ordering::Relaxed),
        audit.server_pongs.load(Ordering::Relaxed),
        audit.server_compressed.load(Ordering::Relaxed),
        disc_ms,
    );
}

#[tokio::test]
#[ignore = "intentionally triggers official server flood ban (3329) on a disposable loopback server"]
async fn local_server_flood_ban_probe() {
    use ts3_wire::{HandshakeConfig, WireError, WireTransport};
    let port: u16 = std::env::var("TS3_LOOPBACK_PORT").unwrap().parse().unwrap();
    let mut saw_ban = None;
    for attempt in 1..=25 {
        let id = LocalIdentity::generate(10).unwrap();
        let (client, _events) = Ts3SessionClient::new();
        let nick = format!("Flood{attempt:02}");
        match client
            .connect(loopback_config(port, &nick), &id.export_ini())
            .await
        {
            Ok(_) => {
                let _ = client
                    .disconnect_bounded(Duration::from_secs(2), None)
                    .await;
            }
            Err(status) => {
                eprintln!("attempt {attempt} rejected with structured status: {status:?}");
                if status.server_error_code == Some(3329) {
                    assert_eq!(status.phase, ConnectionPhase::Error);
                    assert_eq!(status.category, ConnectionFailureCategory::Banned);
                    assert!(!status.retryable);
                    let mut hs = HandshakeConfig::new((Ipv4Addr::LOCALHOST, port).into(), "RawBan");
                    hs.hwid = id.uid();
                    if let Err(WireError::ServerRejected {
                        error_id,
                        message,
                        extra_message,
                        retry_after_seconds,
                    }) = WireTransport::connect(hs, &id).await
                    {
                        eprintln!(
                            "raw 3329 fields: error_id={error_id}, msg={message:?}, extra={extra_message:?}, parsed_retry={retry_after_seconds:?}"
                        );
                    }
                    saw_ban = Some((attempt, status));
                    break;
                }
            }
        }
    }
    assert!(
        saw_ban.is_some(),
        "expected 3329 flood ban within 25 rapid logins"
    );
    eprintln!("flood ban probe result: {saw_ban:?}");
}
