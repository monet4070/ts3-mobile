use std::{net::SocketAddr, time::Duration};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, UdpSocket},
};
use ts3_crypto::{crypto_init_legacy, LocalIdentity, PacketCipher, PacketRole};
use ts3_session::{
    ChannelFileFailure, ControlStatus, CreateChannelRequest, DisconnectOutcome, KickClientRequest,
    KickScope, LivenessProbeResult, MoveClientRequest, OpusCodec, ServerConfig, TalkerGrantRequest,
    TextSendOutcome, TextTarget, Ts3SessionClient, VoiceSubmission,
};
use ts3_wire::{
    header_flags, ClientHeader, PacketType, ParsedCommand, ServerHeader, CLIENT_HEADER_LEN,
    INIT1_MAC,
};

const FLOOD_BATCH_SIZE: usize = 30;
const FLOOD_BATCHES: usize = 20;

#[derive(Clone, Copy)]
enum Scenario {
    QuotaFinBeforeUdp,
    DropOneCommandThenRecover,
    VoiceFloodThenUpdate,
    MismatchedQueryIds,
    PartialUploadTcpAbort,
    SlowListAndDelayedPlainAckLeave,
    StreamingDownloadAndUpload,
    StalledUploadAfterPayload,
    SaturatedEventsThenLeave,
    DelayedTextReply,
}

async fn spawn_server(
    scenario: Scenario,
    observed: Option<tokio::sync::mpsc::UnboundedSender<String>>,
) -> SocketAddr {
    let udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let udp_addr = udp.local_addr().unwrap();
    let tcp = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let tcp_port = tcp.local_addr().unwrap().port();
    let (tcp_done_tx, mut tcp_done_rx) = tokio::sync::mpsc::unbounded_channel::<()>();
    let tcp_observed = observed.clone();

    tokio::spawn(async move {
        while let Ok((mut stream, _)) = tcp.accept().await {
            let done_tx = tcp_done_tx.clone();
            let tcp_observed = tcp_observed.clone();
            tokio::spawn(async move {
                let mut key = [0u8; 16];
                if stream.read_exact(&mut key).await.is_err() {
                    return;
                }
                match scenario {
                    Scenario::QuotaFinBeforeUdp => {
                        let mut data = Vec::new();
                        let _ = stream.read_to_end(&mut data).await;
                        // Close TCP first; UDP rejection arrives 15ms later.
                        let _ = stream.shutdown().await;
                        drop(stream);
                        let _ = done_tx.send(());
                    }
                    Scenario::PartialUploadTcpAbort => {
                        // Send unsolicited response bytes after 4 payload bytes to fail TCP transfer cleanly.
                        let mut partial = [0u8; 4];
                        let _ = stream.read_exact(&mut partial).await;
                        let _ = stream.write_all(b"ERR").await;
                        let _ = stream.shutdown().await;
                    }
                    Scenario::StalledUploadAfterPayload => {
                        let mut prefix = [0u8; 4];
                        if stream.read_exact(&mut prefix).await.is_ok() {
                            if let Some(tx) = &tcp_observed {
                                let _ = tx.send("TCP_PAYLOAD".into());
                            }
                        }
                        tokio::time::sleep(Duration::from_secs(5)).await;
                    }
                    Scenario::StreamingDownloadAndUpload => {
                        if &key == b"DL_STREAM_000001" {
                            let payload = vec![0x5Au8; 64 * 1024 + 123];
                            let _ = stream.write_all(&payload).await;
                            let _ = stream.shutdown().await;
                        } else if &key == b"UL_STREAM_000002" {
                            let mut received = Vec::new();
                            let _ = stream.read_to_end(&mut received).await;
                            assert_eq!(received.len(), 64 * 1024 + 77);
                            let _ = stream.shutdown().await;
                        }
                    }
                    _ => {}
                }
            });
        }
    });

    let server_id = LocalIdentity::generate(0).unwrap();
    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut srv_ack_id: u16 = 0;
        let mut srv_voice_id: u16 = 0;
        let mut last_peer: Option<SocketAddr> = None;
        let mut x = [0u8; 64];
        x[63] = 5;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        async fn send_cmd(
            sock: &UdpSocket,
            peer: SocketAddr,
            c: &PacketCipher,
            pid: &mut u16,
            cmd: &str,
        ) {
            let id = *pid;
            *pid = pid.wrapping_add(1);
            let mut h = ServerHeader {
                mac: [0; 8],
                packet_id: id,
                flags: 0,
                packet_type: PacketType::Command,
            };
            let (mac, ct) = c
                .encrypt(PacketRole::Server, 2, id, 0, &h.aad_bytes(), cmd.as_bytes())
                .unwrap();
            h.mac = mac;
            let mut dg = h.encode().to_vec();
            dg.extend_from_slice(&ct);
            let _ = sock.send_to(&dg, peer).await;
        }

        async fn send_ack(
            sock: &UdpSocket,
            peer: SocketAddr,
            c: &PacketCipher,
            pid: &mut u16,
            acked: u16,
        ) {
            let id = *pid;
            *pid = pid.wrapping_add(1);
            let mut h = ServerHeader {
                mac: [0; 8],
                packet_id: id,
                flags: 0,
                packet_type: PacketType::Ack,
            };
            let (mac, ct) = c
                .encrypt(
                    PacketRole::Server,
                    6,
                    id,
                    0,
                    &h.aad_bytes(),
                    &acked.to_be_bytes(),
                )
                .unwrap();
            h.mac = mac;
            let mut dg = h.encode().to_vec();
            dg.extend_from_slice(&ct);
            let _ = sock.send_to(&dg, peer).await;
        }

        loop {
            tokio::select! {
                Some(()) = tcp_done_rx.recv() => {
                    if let (Scenario::QuotaFinBeforeUdp, Some(peer)) = (scenario, last_peer) {
                        tokio::time::sleep(Duration::from_millis(15)).await;
                        send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "notifystatusfiletransfer serverftfid=7 status=2068").await;
                    }
                }
                res = udp.recv_from(&mut buf) => {
                    let Ok((len, peer)) = res else { break; };
                    last_peer = Some(peer);
                    let Ok(ch) = ClientHeader::decode(&buf[..len]) else { continue; };
                    let body = &buf[CLIENT_HEADER_LEN..len];
                    match ch.packet_type {
                        PacketType::Init1 => match body[4] {
                            0 => {
                                let rev = [body[12], body[11], body[10], body[9]];
                                let h = ServerHeader { mac: INIT1_MAC, packet_id: 101, flags: header_flags::UNENCRYPTED, packet_type: PacketType::Init1 };
                                let mut dg = h.encode().to_vec();
                                dg.push(1);
                                dg.extend_from_slice(&[0x11; 16]);
                                dg.extend_from_slice(&rev);
                                let _ = udp.send_to(&dg, peer).await;
                            }
                            2 => {
                                let h = ServerHeader { mac: INIT1_MAC, packet_id: 101, flags: header_flags::UNENCRYPTED, packet_type: PacketType::Init1 };
                                let mut dg = h.encode().to_vec();
                                dg.push(3);
                                dg.extend_from_slice(&x);
                                dg.extend_from_slice(&n);
                                dg.extend_from_slice(&1u32.to_be_bytes());
                                dg.extend_from_slice(&[0x22; 100]);
                                let _ = udp.send_to(&dg, peer).await;
                            }
                            4 => {
                                let cmd_str = std::str::from_utf8(&body[5 + 296..]).unwrap();
                                let parsed = ParsedCommand::parse(cmd_str).unwrap();
                                let row = parsed.first_row().unwrap();
                                let alpha: [u8; 10] = BASE64.decode(row.get("alpha").unwrap()).unwrap().try_into().unwrap();
                                let omega = BASE64.decode(row.get("omega").unwrap()).unwrap();
                                let beta = [0x77u8; 10];
                                let resp = format!("initivexpand alpha={} beta={} omega={}", BASE64.encode(alpha), BASE64.encode(beta), server_id.public_key_base64());
                                send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &resp).await;
                                cipher = PacketCipher::session(crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap());
                            }
                            _ => {}
                        },
                        PacketType::Command => {
                            let Ok(plain) = cipher.decrypt(PacketRole::Client, 2, ch.packet_id, 0, &ch.mac, &ch.aad_bytes(), body) else { continue; };
                            let parsed = ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                            let rc = parsed.first_row().and_then(|r| r.get("return_code")).map(str::to_owned);

                            if matches!(scenario, Scenario::DropOneCommandThenRecover) && parsed.name == "sendtextmessage" {
                                continue;
                            }

                            if matches!(scenario, Scenario::SlowListAndDelayedPlainAckLeave)
                                && parsed.name == "clientdisconnect"
                            {
                                // Simulate TS3 3.13.9 plaintext ACK + delayed `notifyclientleftview` > 1200ms.
                                let ah = ServerHeader {
                                    mac: cipher.fake_mac(),
                                    packet_id: srv_ack_id,
                                    flags: header_flags::UNENCRYPTED,
                                    packet_type: PacketType::Ack,
                                };
                                let mut adg = ah.encode().to_vec();
                                adg.extend_from_slice(&ch.packet_id.to_be_bytes());
                                let _ = udp.send_to(&adg, peer).await;
                                tokio::time::sleep(Duration::from_millis(1350)).await;
                                send_cmd(
                                    &udp,
                                    peer,
                                    &cipher,
                                    &mut srv_cmd_id,
                                    "notifyclientleftview clid=10 reasonid=8",
                                )
                                .await;
                                break;
                            }

                            send_ack(&udp, peer, &cipher, &mut srv_ack_id, ch.packet_id).await;
                            if let Some(tx) = &observed {
                                if parsed.name == "clientinit" {
                                    let hwid = parsed
                                        .first_row()
                                        .and_then(|r| r.get("hwid"))
                                        .unwrap_or("");
                                    let _ = tx.send(format!("clientinit:hwid={hwid}"));
                                } else {
                                    let _ = tx.send(parsed.name.clone());
                                }
                            }

                            let ok_reply = match rc {
                                Some(ref code) => format!("error id=0 msg=ok return_code={code}"),
                                None => "error id=0 msg=ok".to_string(),
                            };

                            match parsed.name.as_str() {
                                "clientinit" => {
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "initserver aclid=10 virtualserver_name=Audit").await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "notifychannellist cid=1 pid=0 channel_order=0 channel_name=Lobby").await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "notifycliententerview clid=10 ctid=1 client_nickname=Me client_type=0 client_unique_identifier=ME_UID|clid=11 ctid=1 client_nickname=Peer client_type=0 client_unique_identifier=PEER_UID").await;
                                }
                                "sendtextmessage"
                                    if matches!(scenario, Scenario::DelayedTextReply) =>
                                {
                                    tokio::time::sleep(Duration::from_secs(5)).await;
                                }
                                "sendtextmessage"
                                    if matches!(
                                        scenario,
                                        Scenario::SaturatedEventsThenLeave
                                    ) =>
                                {
                                    if parsed.first_row().and_then(|row| row.get("msg")) == Some("leave") {
                                        send_cmd(
                                            &udp,
                                            peer,
                                            &cipher,
                                            &mut srv_cmd_id,
                                            "notifyclientleftview clid=10 reasonid=8",
                                        )
                                        .await;
                                    } else {
                                        for index in 0..FLOOD_BATCH_SIZE {
                                            send_cmd(
                                                &udp,
                                                peer,
                                                &cipher,
                                                &mut srv_cmd_id,
                                                &format!("notifytextmessage targetmode=2 msg=spam{index}"),
                                            )
                                            .await;
                                        }
                                        send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                    }
                                }
                                "ftgetfilelist"
                                    if matches!(
                                        scenario,
                                        Scenario::SlowListAndDelayedPlainAckLeave
                                    ) =>
                                {
                                    let path = parsed
                                        .first_row()
                                        .and_then(|r| r.get("path"))
                                        .unwrap_or("/");
                                    if path == "/slow" {
                                        send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply)
                                            .await;
                                        tokio::time::sleep(Duration::from_millis(120)).await;
                                        send_cmd(
                                            &udp,
                                            peer,
                                            &cipher,
                                            &mut srv_cmd_id,
                                            "notifyfilelist cid=1 path=/slow name=slow.bin size=10 type=1",
                                        )
                                        .await;
                                        send_cmd(
                                            &udp,
                                            peer,
                                            &cipher,
                                            &mut srv_cmd_id,
                                            "notifyfilelistfinished cid=1 path=/slow",
                                        )
                                        .await;
                                    } else {
                                        send_cmd(
                                            &udp,
                                            peer,
                                            &cipher,
                                            &mut srv_cmd_id,
                                            &format!("notifyfilelist cid=1 path={path} name=fast.txt size=5 type=1"),
                                        )
                                        .await;
                                        send_cmd(
                                            &udp,
                                            peer,
                                            &cipher,
                                            &mut srv_cmd_id,
                                            &format!("notifyfilelistfinished cid=1 path={path}"),
                                        )
                                        .await;
                                        send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply)
                                            .await;
                                    }
                                }
                                "ftinitdownload"
                                    if matches!(scenario, Scenario::StreamingDownloadAndUpload) =>
                                {
                                    let id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                                    let size = 64 * 1024 + 123;
                                    let offer = format!(
                                        "notifystartdownload clientftfid={id} ftkey=DL_STREAM_000001 port={tcp_port} size={size} ip=127.0.0.1"
                                    );
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                }
                                "ftinitupload"
                                    if matches!(scenario, Scenario::StreamingDownloadAndUpload) =>
                                {
                                    let id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                                    let offer = format!(
                                        "notifystartupload clientftfid={id} serverftfid=12 seekpos=0 proto=1 ftkey=UL_STREAM_000002 port={tcp_port} ip=127.0.0.1"
                                    );
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                    send_cmd(
                                        &udp,
                                        peer,
                                        &cipher,
                                        &mut srv_cmd_id,
                                        "notifystatusfiletransfer serverftfid=12 status=2065",
                                    )
                                    .await;
                                }
                                "ftinitupload" => {
                                    let id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                                    let offer = format!("notifystartupload clientftfid={id} serverftfid=7 seekpos=0 proto=1 ftkey=UL_KEY_000000002 port={tcp_port} ip=127.0.0.1");
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                }
                                "clientinfo" if matches!(scenario, Scenario::MismatchedQueryIds) => {
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "clid=99 client_nickname=WrongUser").await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                }
                                "channelinfo" if matches!(scenario, Scenario::MismatchedQueryIds) => {
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "cid=99 channel_name=WrongRoom").await;
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                }
                                "channelgrouplist" if matches!(scenario, Scenario::VoiceFloodThenUpdate) => {
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                    for _ in 0..530 {
                                        let vpid = srv_voice_id;
                                        srv_voice_id = srv_voice_id.wrapping_add(1);
                                        let mut vh = ServerHeader { mac: [0; 8], packet_id: vpid, flags: 0, packet_type: PacketType::Voice };
                                        let vbody = [0, 1, 0, 11, 4, 0x78, 0x01, 0x02];
                                        let (vmac, vct) = cipher.encrypt(PacketRole::Server, 0, vpid, 0, &vh.aad_bytes(), &vbody).unwrap();
                                        vh.mac = vmac;
                                        let mut vdg = vh.encode().to_vec();
                                        vdg.extend_from_slice(&vct);
                                        let _ = udp.send_to(&vdg, peer).await;
                                    }
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "notifyclientupdated clid=11 client_nickname=PeerRenamed").await;
                                }
                                _ => {
                                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &ok_reply).await;
                                }
                            }
                        }
                        PacketType::Ping => {
                            let h = ServerHeader { mac: cipher.fake_mac(), packet_id: 0, flags: header_flags::UNENCRYPTED, packet_type: PacketType::Pong };
                            let mut dg = h.encode().to_vec();
                            dg.extend_from_slice(&ch.packet_id.to_be_bytes());
                            let _ = udp.send_to(&dg, peer).await;
                        }
                        _ => {}
                    }
                }
            }
        }
    });

    udp_addr
}

async fn connect_client(
    addr: SocketAddr,
) -> (
    Ts3SessionClient,
    tokio::sync::mpsc::Receiver<ts3_session::SessionEvent>,
) {
    let (client, events) = Ts3SessionClient::new();
    let cfg = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "AuditUser".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let ini = LocalIdentity::generate(0).unwrap().export_ini();
    client.connect(cfg, &ini).await.unwrap();
    (client, events)
}

#[tokio::test]
async fn upload_rejection_caught_when_tcp_fin_precedes_udp_status() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let addr = spawn_server(Scenario::QuotaFinBeforeUdp, Some(tx)).await;
    let (client, _events) = connect_client(addr).await;

    let res = client
        .upload_channel_file(
            1,
            "/up.bin",
            "",
            b"upload-payload-123",
            false,
            Duration::from_secs(1),
        )
        .await;
    assert_eq!(res, Err(ChannelFileFailure::QuotaExceeded));
    while let Ok(command) = rx.try_recv() {
        assert_ne!(command, "ftdeletefile");
    }
}

#[tokio::test]
async fn command_ack_timeout_ends_session_instead_of_deadlocking_command_turn() {
    let addr = spawn_server(Scenario::DropOneCommandThenRecover, None).await;
    let (client, _events) = connect_client(addr).await;

    let first = client
        .send_text_message(TextTarget::Channel, "dropped", Duration::from_millis(150))
        .await;
    assert_eq!(first, TextSendOutcome::Unknown);

    // Give the transport tick time to tear down on command_ack_timeout.
    tokio::time::sleep(Duration::from_millis(180)).await;
    assert!(!client.is_connected().await);
    assert_eq!(
        client.verify_liveness(Duration::from_millis(300)).await,
        LivenessProbeResult::TransportClosed
    );
}

#[tokio::test]
async fn voice_flood_filling_event_channel_does_not_stall_commands_or_liveness() {
    let addr = spawn_server(Scenario::VoiceFloodThenUpdate, None).await;
    let (client, _events) = connect_client(addr).await;

    tokio::time::sleep(Duration::from_millis(120)).await;

    let probe = client.verify_liveness(Duration::from_millis(500)).await;
    assert_eq!(probe, LivenessProbeResult::ServerReplied);
}

#[tokio::test]
async fn client_info_and_channel_info_reject_mismatched_ids_and_validate_inputs() {
    let addr = spawn_server(Scenario::MismatchedQueryIds, None).await;
    let (client, _events) = connect_client(addr).await;

    let cinfo = client.client_info(11, Duration::from_secs(1)).await;
    assert!(cinfo.details.is_none());
    assert_eq!(cinfo.outcome.status, ControlStatus::Unknown);

    let chinfo = client.channel_info(1, Duration::from_secs(1)).await;
    assert!(chinfo.details.is_none());
    assert_eq!(chinfo.outcome.status, ControlStatus::Unknown);

    assert_eq!(
        client
            .join_channel(0, "", Duration::from_secs(1))
            .await
            .status,
        ControlStatus::NotSent
    );
    let huge_topic = CreateChannelRequest {
        name: "Temp".into(),
        parent_channel_id: 0,
        password: String::new(),
        topic: "x".repeat(2048),
        needed_talk_power: 0,
    };
    assert_eq!(
        client
            .create_temporary_channel(&huge_topic, Duration::from_secs(1))
            .await
            .status,
        ControlStatus::NotSent
    );
}

#[tokio::test]
async fn non_overwrite_upload_cleans_up_partial_file_after_tcp_failure() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let addr = spawn_server(Scenario::PartialUploadTcpAbort, Some(tx)).await;
    let (client, _events) = connect_client(addr).await;

    let payload = b"small-payload";
    let res = client
        .upload_channel_file(
            1,
            "/partial.bin",
            "",
            payload,
            false,
            Duration::from_secs(2),
        )
        .await;
    assert!(res.is_err());

    let mut commands = Vec::new();
    while let Ok(name) = rx.try_recv() {
        commands.push(name);
    }
    assert!(
        commands.iter().any(|n| n == "ftdeletefile"),
        "expected ftdeletefile cleanup after TCP failure, got {commands:?}"
    );
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn try_send_voice_frame_avoids_false_busy_under_concurrent_state_reads() {
    let addr = spawn_server(Scenario::MismatchedQueryIds, None).await;
    let (client, _events) = connect_client(addr).await;
    let client = std::sync::Arc::new(client);
    let stop = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));

    let mut readers = Vec::new();
    for _ in 0..3 {
        let c = client.clone();
        let s = stop.clone();
        readers.push(tokio::spawn(async move {
            while !s.load(std::sync::atomic::Ordering::Relaxed) {
                let _ = c.is_connected().await;
                let _ = c.current_snapshot().await;
            }
        }));
    }

    let mut busy_count = 0usize;
    for i in 0..200 {
        if client.try_send_voice_frame(OpusCodec::OpusVoice, vec![0x78, 1, 2])
            == VoiceSubmission::Busy
        {
            busy_count += 1;
        }
        if i % 32 == 31 {
            tokio::time::sleep(Duration::from_millis(2)).await;
        }
    }
    stop.store(true, std::sync::atomic::Ordering::Relaxed);
    for r in readers {
        let _ = r.await;
    }
    client.close().await;

    assert_eq!(busy_count, 0);
}

#[tokio::test]
async fn connect_sends_per_identity_hwid_and_moderation_enforces_expected_uid() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let addr = spawn_server(Scenario::MismatchedQueryIds, Some(tx)).await;
    let id1 = LocalIdentity::generate(0).unwrap();
    let id2 = LocalIdentity::generate(0).unwrap();
    assert_ne!(id1.uid(), id2.uid());

    let (client, _events) = Ts3SessionClient::new();
    let cfg = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "HwidOne".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    client
        .connect(cfg.clone(), &id1.export_ini())
        .await
        .unwrap();
    assert!(client.is_transport_connected_sync());
    assert!(client.transport_diagnostics().connected);

    // Mismatched expected_uid must block moderation & poke before anything enters the wire.
    let wrong = Some("WRONG_UID".to_string());
    assert_eq!(
        client
            .move_client(
                &MoveClientRequest {
                    client_id: 11,
                    expected_uid: wrong.clone(),
                    target_channel_id: 1,
                    channel_password: String::new(),
                },
                Duration::from_secs(1),
            )
            .await
            .status,
        ControlStatus::NotSent
    );
    assert_eq!(
        client
            .set_client_talker(
                &TalkerGrantRequest {
                    client_id: 11,
                    expected_uid: wrong.clone(),
                    grant: true,
                },
                Duration::from_secs(1),
            )
            .await
            .status,
        ControlStatus::NotSent
    );
    assert_eq!(
        client
            .kick_client(
                &KickClientRequest {
                    client_id: 11,
                    expected_uid: wrong.clone(),
                    scope: KickScope::Channel,
                    reason: String::new(),
                },
                Duration::from_secs(1),
            )
            .await
            .status,
        ControlStatus::NotSent
    );
    assert!(matches!(
        client
            .poke_client_checked(11, Some("WRONG_UID"), "hi", Duration::from_secs(1))
            .await,
        TextSendOutcome::NotSent { .. }
    ));

    let mut seen_hwids = Vec::new();
    while let Ok(item) = rx.try_recv() {
        assert!(!matches!(
            item.as_str(),
            "clientmove" | "clientedit" | "clientkick" | "clientpoke"
        ));
        if let Some(hwid) = item.strip_prefix("clientinit:hwid=") {
            seen_hwids.push(hwid.to_string());
        }
    }
    assert_eq!(seen_hwids, vec![id1.uid()]);
    client.close().await;
    assert!(!client.is_transport_connected_sync());

    let (tx2, mut rx2) = tokio::sync::mpsc::unbounded_channel();
    let addr2 = spawn_server(Scenario::MismatchedQueryIds, Some(tx2)).await;
    let (client2, _events2) = Ts3SessionClient::new();
    let mut cfg2 = cfg;
    cfg2.port = addr2.port();
    client2.connect(cfg2, &id2.export_ini()).await.unwrap();
    let mut seen2 = Vec::new();
    while let Ok(item) = rx2.try_recv() {
        if let Some(hwid) = item.strip_prefix("clientinit:hwid=") {
            seen2.push(hwid.to_string());
        }
    }
    assert_eq!(seen2, vec![id2.uid()]);
    client2.close().await;
}

#[tokio::test]
async fn cancelled_listing_recovers_and_plaintext_ack_disconnect_waits_full_budget() {
    let addr = spawn_server(Scenario::SlowListAndDelayedPlainAckLeave, None).await;
    let (client, _events) = connect_client(addr).await;

    // Abandon `/slow` before `notifyfilelistfinished` arrives.
    let timed_out = client
        .list_channel_files(1, "/slow", "", Duration::from_millis(50))
        .await;
    assert_eq!(timed_out, Err(ChannelFileFailure::TimedOut));

    // Sibling path `/fast` must still work immediately (no session-wide lockout).
    let fast = client
        .list_channel_files(1, "/fast", "", Duration::from_secs(1))
        .await
        .unwrap();
    assert_eq!(fast.len(), 1);
    assert_eq!(fast[0].name, "fast.txt");

    // Once `/slow`'s delayed finish notification drains, `/slow` works cleanly again.
    tokio::time::sleep(Duration::from_millis(160)).await;
    let slow = client
        .list_channel_files(1, "/slow", "", Duration::from_secs(1))
        .await
        .unwrap();
    assert_eq!(slow.len(), 1);
    assert_eq!(slow[0].name, "slow.bin");

    // Disconnect with plaintext ACK and 1350ms delayed `notifyclientleftview` must
    // still confirm cleanly within a 2500ms budget (not die at 1200ms).
    let outcome = client
        .disconnect_bounded(Duration::from_millis(2500), Some("bye"))
        .await;
    assert_eq!(outcome, DisconnectOutcome::ServerConfirmed);
    assert!(!client.is_transport_connected_sync());
}

#[tokio::test]
async fn streaming_download_and_upload_paths_report_progress_without_temp_leaks() {
    let addr = spawn_server(Scenario::StreamingDownloadAndUpload, None).await;
    let (client, _events) = connect_client(addr).await;

    let temp_dir = std::env::temp_dir().join(format!(
        "ts3-stream-test-{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&temp_dir).unwrap();
    let dl_path = temp_dir.join("downloaded.bin");
    let ul_path = temp_dir.join("upload.bin");
    std::fs::write(&ul_path, vec![0xA5u8; 64 * 1024 + 77]).unwrap();

    let dl_progress = std::sync::Arc::new(std::sync::Mutex::new(Vec::<(u64, u64)>::new()));
    let dl_progress_cb = dl_progress.clone();
    client
        .download_channel_file_to_path(
            1,
            "/big.bin",
            "",
            &dl_path,
            1024 * 1024,
            Duration::from_secs(3),
            Some(std::sync::Arc::new(move |done, total| {
                dl_progress_cb.lock().unwrap().push((done, total));
            })),
        )
        .await
        .unwrap();
    assert_eq!(
        std::fs::read(&dl_path).unwrap(),
        vec![0x5Au8; 64 * 1024 + 123]
    );
    assert_eq!(
        dl_progress.lock().unwrap().last().copied(),
        Some((64 * 1024 + 123, 64 * 1024 + 123))
    );

    let ul_progress = std::sync::Arc::new(std::sync::Mutex::new(Vec::<(u64, u64)>::new()));
    let ul_progress_cb = ul_progress.clone();
    client
        .upload_channel_file_from_path(
            1,
            "/uploaded.bin",
            "",
            &ul_path,
            false,
            Duration::from_secs(3),
            Some(std::sync::Arc::new(move |done, total| {
                ul_progress_cb.lock().unwrap().push((done, total));
            })),
        )
        .await
        .unwrap();
    assert_eq!(
        ul_progress.lock().unwrap().last().copied(),
        Some((64 * 1024 + 77, 64 * 1024 + 77))
    );

    // Ensure no leftover `.part` temp files remain in the staging directory.
    let leftover_parts = std::fs::read_dir(&temp_dir)
        .unwrap()
        .filter_map(Result::ok)
        .filter(|e| e.file_name().to_string_lossy().ends_with(".part"))
        .count();
    assert_eq!(leftover_parts, 0);

    let _ = std::fs::remove_dir_all(&temp_dir);
    client.close().await;
}

#[test]
fn happy_eyeballs_interleaves_address_families_deduplicates_and_caps() {
    use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
    let v6_a = SocketAddr::new(
        IpAddr::V6(Ipv6Addr::new(0x2001, 0xdb8, 0, 0, 0, 0, 0, 1)),
        9987,
    );
    let v6_b = SocketAddr::new(
        IpAddr::V6(Ipv6Addr::new(0x2001, 0xdb8, 0, 0, 0, 0, 0, 2)),
        9987,
    );
    let v4_a = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(192, 0, 2, 1)), 9987);
    let v4_b = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(192, 0, 2, 2)), 9987);

    let ordered = ts3_session::interleave_addrs([v6_a, v6_b, v6_a, v4_a, v4_b, v4_a]);
    assert_eq!(ordered, vec![v6_a, v4_a, v6_b, v4_b]);

    let v4_first = ts3_session::interleave_addrs([v4_a, v4_b, v6_a]);
    assert_eq!(v4_first, vec![v4_a, v6_a, v4_b]);
}

#[test]
fn snapshot_store_caps_entities_and_truncates_server_fields() {
    use ts3_session::{
        SessionSnapshotStore, MAX_SNAPSHOT_CHANNELS, MAX_SNAPSHOT_GROUPS, MAX_SNAPSHOT_PARTICIPANTS,
    };

    let mut store = SessionSnapshotStore::new();
    let mut row = String::from("notifychannellist cid=1 pid=0 channel_name=");
    row.push_str(&"n".repeat(600));
    for id in 2..=(MAX_SNAPSHOT_CHANNELS as i32 + 200) {
        row.push_str(&format!("|cid={id} pid=0 channel_name=c{id}"));
    }
    store.apply_command(&ParsedCommand::parse(&row).unwrap());
    let snap = store.snapshot();
    assert_eq!(snap.channels.len(), MAX_SNAPSHOT_CHANNELS);
    assert_eq!(snap.channels[0].name.len(), 512);

    let mut participant_commands = Vec::new();
    for batch in 0..10 {
        let mut participants = String::new();
        for offset in 0..1_000 {
            let id = batch * 1_000 + offset + 1;
            let nick = if id == 1 {
                "p".repeat(600)
            } else {
                format!("p{id}")
            };
            if participants.is_empty() {
                participants.push_str(&format!(
                    "notifycliententerview clid={id} ctid=1 client_nickname={nick}"
                ));
            } else {
                participants.push_str(&format!("|clid={id} client_nickname={nick}"));
            }
        }
        participant_commands.push(ParsedCommand::parse(&participants).unwrap());
    }
    for command in &participant_commands {
        store.apply_command(command);
    }
    let snap = store.snapshot();
    assert_eq!(snap.participants.len(), MAX_SNAPSHOT_PARTICIPANTS);
    assert_eq!(snap.participants[0].nickname.len(), 256);

    for batch in 0..2 {
        let mut groups = String::new();
        for offset in 0..600 {
            let id = batch * 600 + offset + 1;
            if groups.is_empty() {
                groups.push_str(&format!("notifyservergrouplist sgid={id} name=g{id}"));
            } else {
                groups.push_str(&format!("|sgid={id} name=g{id}"));
            }
        }
        store.apply_command(&ParsedCommand::parse(&groups).unwrap());
    }
    assert_eq!(store.snapshot().server_groups.len(), MAX_SNAPSHOT_GROUPS);
}

#[test]
fn flatten_channels_handles_deep_chains_and_cycles_without_recursion() {
    use ts3_session::{flatten_channels, Ts3Channel};

    fn channel(id: i32, parent: i32) -> Ts3Channel {
        Ts3Channel {
            id,
            parent_id: parent,
            order_after_id: 0,
            name: format!("c{id}"),
            client_count: 0,
            has_password: false,
            is_default: false,
            topic: None,
            max_clients: None,
            unlimited_clients: None,
            icon: None,
            needed_talk_power: 0,
        }
    }

    let deep: Vec<Ts3Channel> = (1..=20_000)
        .map(|id| channel(id, if id == 1 { 0 } else { id - 1 }))
        .collect();
    let flattened = flatten_channels(&deep);
    assert_eq!(flattened.len(), 20_000);
    assert_eq!(flattened[19_999].depth, 19_999);

    let cyclic = vec![channel(1, 2), channel(2, 1), channel(3, 3), channel(4, 0)];
    let flattened = flatten_channels(&cyclic);
    assert_eq!(flattened.len(), 4);
    let mut ids: Vec<i32> = flattened.iter().map(|row| row.channel.id).collect();
    ids.sort_unstable();
    assert_eq!(ids, vec![1, 2, 3, 4]);
}

#[tokio::test]
async fn cancelled_upload_cleans_up_payload_written_before_abort() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let addr = spawn_server(Scenario::StalledUploadAfterPayload, Some(tx)).await;
    let (client, _events) = connect_client(addr).await;
    let client = std::sync::Arc::new(client);
    let upload = tokio::spawn({
        let client = std::sync::Arc::clone(&client);
        async move {
            client
                .upload_channel_file(
                    1,
                    "/cancelled.bin",
                    "",
                    b"cancel-after-write-payload",
                    false,
                    Duration::from_secs(5),
                )
                .await
        }
    });

    let mut payload_seen = false;
    while let Ok(Some(message)) = tokio::time::timeout(Duration::from_secs(2), rx.recv()).await {
        if message == "TCP_PAYLOAD" {
            payload_seen = true;
            break;
        }
    }
    assert!(
        payload_seen,
        "mock TCP server never observed upload payload"
    );
    upload.abort();
    let _ = upload.await;

    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    let mut deleted = false;
    while let Ok(Some(message)) = tokio::time::timeout_at(deadline, rx.recv()).await {
        if message == "ftdeletefile" {
            deleted = true;
            break;
        }
    }
    assert!(
        deleted,
        "aborted upload did not issue bounded remote cleanup"
    );
    client.close().await;
}

#[tokio::test]
async fn saturated_event_channel_still_delivers_connected_snapshot_and_terminal_disconnect() {
    use ts3_session::ConnectionPhase;

    let addr = spawn_server(Scenario::SaturatedEventsThenLeave, None).await;
    let (client, mut events) = connect_client(addr).await;
    // The initial snapshot can precede our own channel membership notification.
    tokio::time::timeout(Duration::from_secs(2), async {
        while client.current_snapshot().await.current_channel_id() != Some(1) {
            tokio::task::yield_now().await;
        }
    })
    .await
    .expect("mock server did not establish channel membership");

    // Keep the UI receiver stalled through all 600 messages. Each ordered reply
    // proves that the previous batch crossed UDP before sending the next one.
    for batch in 0..FLOOD_BATCHES {
        let before = events.len();
        let outcome = client
            .send_text_message(TextTarget::Channel, "flood", Duration::from_secs(2))
            .await;
        assert_eq!(outcome, TextSendOutcome::Accepted);
        if batch == 0 {
            assert!(events.len() >= before + FLOOD_BATCH_SIZE);
        }
        if batch == FLOOD_BATCHES - 1 {
            assert_eq!(events.len(), before, "payload queue never saturated");
        }
    }
    let _ = client
        .send_text_message(TextTarget::Channel, "leave", Duration::from_secs(2))
        .await;

    let mut saw_connected = false;
    let mut saw_snapshot = false;
    let mut saw_disconnected = false;
    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    while !saw_disconnected {
        let Ok(Some(event)) = tokio::time::timeout_at(deadline, events.recv()).await else {
            break;
        };
        match event {
            ts3_session::SessionEvent::StatusChanged(status) => {
                saw_connected |= status.phase == ConnectionPhase::Connected;
                saw_disconnected |= status.phase == ConnectionPhase::Disconnected;
            }
            ts3_session::SessionEvent::SnapshotChanged(_) => saw_snapshot = true,
            _ => {}
        }
    }
    assert!(saw_connected, "Connected status was dropped");
    assert!(saw_snapshot, "initial/session snapshot was dropped");
    assert!(saw_disconnected, "terminal Disconnected status was dropped");
}

#[tokio::test]
async fn stop_active_sync_closes_transport_and_invalidates_session() {
    let addr = spawn_server(Scenario::MismatchedQueryIds, None).await;
    let (client, _events) = connect_client(addr).await;
    assert!(client.is_transport_connected_sync());
    client.stop_active_sync();
    assert!(!client.is_transport_connected_sync());
    assert!(!client.is_connected().await);
    assert!(client.current_snapshot().await.channels.is_empty());
}

#[tokio::test]
async fn stop_active_sync_wakes_in_flight_command_waiter() {
    let addr = spawn_server(Scenario::DelayedTextReply, None).await;
    let (client, _events) = connect_client(addr).await;
    let client = std::sync::Arc::new(client);
    let caller = std::sync::Arc::clone(&client);
    let waiting = tokio::spawn(async move {
        caller
            .send_text_message(TextTarget::Channel, "slow", Duration::from_secs(5))
            .await
    });
    tokio::time::sleep(Duration::from_millis(40)).await;
    client.stop_active_sync();
    let outcome = tokio::time::timeout(Duration::from_millis(500), waiting)
        .await
        .expect("stop_active_sync did not wake in-flight command")
        .unwrap();
    assert!(matches!(
        outcome,
        TextSendOutcome::Unknown | TextSendOutcome::NotSent { .. }
    ));
    assert!(!client.is_transport_connected_sync());
}

async fn connect_with_full_event_queue() -> (
    Ts3SessionClient,
    tokio::sync::mpsc::Receiver<ts3_session::SessionEvent>,
) {
    let addr = spawn_server(Scenario::MismatchedQueryIds, None).await;
    let (client, events) = Ts3SessionClient::new();
    let cfg = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "ReviewFixture".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let mut invalid = cfg.clone();
    invalid.host.clear();
    let ini = LocalIdentity::generate(0).unwrap().export_ini();
    // Login emits Connecting, Connected and the initial snapshot.
    for _ in 0..events.max_capacity() - 3 {
        assert!(client.connect(invalid.clone(), &ini).await.is_err());
    }
    let result = tokio::time::timeout(Duration::from_secs(10), client.connect(cfg, &ini))
        .await
        .unwrap();
    assert!(result.is_ok());
    assert_eq!(events.len(), events.max_capacity());
    (client, events)
}

async fn bounded_leave(client: &Ts3SessionClient) {
    let outcome = tokio::time::timeout(
        Duration::from_millis(500),
        client.disconnect_bounded(Duration::from_millis(50), None),
    )
    .await
    .expect("disconnect exceeded its budget waiting for event capacity");
    assert_eq!(outcome, DisconnectOutcome::TimedOut);
    assert!(!client.is_transport_connected_sync());
}

#[tokio::test]
async fn bounded_disconnect_with_stalled_receiver() {
    let (client, _events) = connect_with_full_event_queue().await;
    bounded_leave(&client).await;
}

#[tokio::test]
async fn bounded_disconnect_delivers_terminal_status_to_slow_receiver() {
    let (client, mut events) = connect_with_full_event_queue().await;
    let consumer = async {
        tokio::time::sleep(Duration::from_millis(10)).await;
        events.recv().await.unwrap();
    };
    tokio::join!(bounded_leave(&client), consumer);
    let mut terminal = false;
    while let Ok(event) = events.try_recv() {
        if let ts3_session::SessionEvent::StatusChanged(status) = event {
            terminal = status.phase == ts3_session::ConnectionPhase::Disconnected;
        }
    }
    assert!(terminal);
}

#[tokio::test]
async fn bounded_disconnect_with_closed_receiver() {
    let addr = spawn_server(Scenario::MismatchedQueryIds, None).await;
    let (client, events) = connect_client(addr).await;
    drop(events);
    bounded_leave(&client).await;
}
