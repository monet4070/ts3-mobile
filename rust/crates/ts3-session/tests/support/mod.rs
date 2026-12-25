use std::{net::SocketAddr, time::Duration};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, UdpSocket},
};
use ts3_crypto::{crypto_init_legacy, LocalIdentity, PacketCipher, PacketRole};
use ts3_wire::{
    header_flags, ClientHeader, PacketType, ParsedCommand, ServerHeader, CLIENT_HEADER_LEN,
    INIT1_MAC,
};

mod channels;
mod files;
mod tagged;
mod voice;

// Shared by session and UniFFI integration tests, which exercise different cases.
#[allow(dead_code)]
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Case {
    Normal,
    DelayedLogin,
    LateReply,
    Reassign,
    Kick,
    Reorder,
    Quota,
    Voice,
    Echo,
    LegacyBundle,
    VoiceBoundaries,
    VoiceCopies,
    VoiceFailures,
    Tagged,
    StaleTerminal,
    LoginRejection(i32),
    FloodBanRejection(u32),
    ChannelRoundTrip,
    IdentityReply(&'static str, i32),
    RepeatEntry,
    MoveBeforeReply,
    MoveAfterReply,
    MovePeerOnly,
    MoveDenied(i32),
    NoReply,
    LeaveWithoutAck,
    EarlyError(i32),
    StatusSuccess,
    MissingStatus,
    Replace,
    WrongLength,
    RenameDenied,
    InstallDenied,
    ConcurrentTarget,
    UnrelatedStatus,
}
type VoiceTx = tokio::sync::mpsc::UnboundedSender<(u16, Option<u8>)>;
#[allow(dead_code)]
pub async fn start(case: Case, voice_tx: Option<VoiceTx>) -> SocketAddr {
    start_observed(case, voice_tx, None).await
}

pub async fn start_observed(
    case: Case,
    voice_tx: Option<VoiceTx>,
    observed: Option<tokio::sync::mpsc::UnboundedSender<ParsedCommand>>,
) -> SocketAddr {
    let udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let udp_addr = udp.local_addr().unwrap();

    let tcp = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let tcp_port = tcp.local_addr().unwrap().port();

    // Background TCP file transfer server
    tokio::spawn(async move {
        while let Ok((mut stream, _)) = tcp.accept().await {
            tokio::spawn(async move {
                let mut key = [0u8; 16];
                if stream.read_exact(&mut key).await.is_err() {
                    return;
                }
                if &key == b"DL_KEY_000000001" {
                    let _ = stream.write_all(b"hello-from-ts3-file").await;
                    let _ = stream.shutdown().await;
                } else if &key == b"UL_KEY_000000002" {
                    let mut received = Vec::new();
                    let _ = stream.read_to_end(&mut received).await;
                    assert_eq!(received, b"upload-payload-123");
                    if matches!(case, Case::StatusSuccess | Case::MissingStatus) {
                        std::future::pending::<()>().await;
                    }
                    if case == Case::Quota {
                        tokio::time::sleep(Duration::from_millis(80)).await;
                    }
                    let _ = stream.shutdown().await;
                }
            });
        }
    });

    let server_identity = LocalIdentity::generate(0).unwrap();
    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut directory = files::Directory::new();
        let mut voice = voice::VoicePeer::default();
        let mut srv_ack_id: u16 = 0;
        let server_stuff16 = [0x11u8; 16];
        let server_stuff100 = [0x22u8; 100];
        let mut x = [0u8; 64];
        x[63] = 5;
        let mut n = [0u8; 64];
        n[62] = 0x01;
        n[63] = 0x01;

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
                mac: [0u8; 8],
                packet_id: id,
                flags: header_flags::NONE,
                packet_type: PacketType::Command,
            };
            let (mac, ct) = c
                .encrypt(PacketRole::Server, 2, id, 0, &h.aad_bytes(), cmd.as_bytes())
                .unwrap();
            h.mac = mac;
            let mut dg = h.encode().to_vec();
            dg.extend_from_slice(&ct);
            sock.send_to(&dg, peer).await.unwrap();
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
                mac: [0u8; 8],
                packet_id: id,
                flags: header_flags::NONE,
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
            sock.send_to(&dg, peer).await.unwrap();
        }

        loop {
            let Ok((len, peer)) = udp.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];

            match ch.packet_type {
                PacketType::Init1 => match body[4] {
                    0 => {
                        if case == Case::DelayedLogin {
                            tokio::time::sleep(Duration::from_millis(50)).await;
                        }
                        let mut rev = [0u8; 4];
                        for i in 0..4 {
                            rev[i] = body[9 + (3 - i)];
                        }
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&server_stuff16);
                        dg.extend_from_slice(&rev);
                        udp.send_to(&dg, peer).await.unwrap();
                    }
                    2 => {
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(3);
                        dg.extend_from_slice(&x);
                        dg.extend_from_slice(&n);
                        dg.extend_from_slice(&2u32.to_be_bytes());
                        dg.extend_from_slice(&server_stuff100);
                        udp.send_to(&dg, peer).await.unwrap();
                    }
                    4 => {
                        let cmd_str = std::str::from_utf8(&body[5 + 296..]).unwrap();
                        let parsed = ParsedCommand::parse(cmd_str).unwrap();
                        let row = parsed.first_row().unwrap();
                        let alpha: [u8; 10] = BASE64
                            .decode(row.get("alpha").unwrap())
                            .unwrap()
                            .try_into()
                            .unwrap();
                        let omega = BASE64.decode(row.get("omega").unwrap()).unwrap();
                        let beta = [0x77u8; 10];
                        let resp = format!(
                            "initivexpand alpha={} beta={} omega={}",
                            BASE64.encode(alpha),
                            BASE64.encode(beta),
                            server_identity.public_key_base64()
                        );
                        send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &resp).await;
                        let params =
                            crypto_init_legacy(&alpha, &beta, &omega, &server_identity).unwrap();
                        cipher = PacketCipher::session(params);
                    }
                    _ => {}
                },
                PacketType::Command => {
                    let Ok(plain) = cipher.decrypt(
                        PacketRole::Client,
                        2,
                        ch.packet_id,
                        0,
                        &ch.mac,
                        &ch.aad_bytes(),
                        body,
                    ) else {
                        continue;
                    };
                    let text = std::str::from_utf8(&plain).unwrap();
                    let parsed = ParsedCommand::parse(text).unwrap();
                    if matches!(case, Case::Tagged | Case::StaleTerminal)
                        && parsed.name != "clientinit"
                    {
                        // 3.13.9 can mark post-login ACKs as unencrypted. They are not evidence
                        // of delivery. An authenticated tagged terminal reply follows.
                        let mut dg = ServerHeader {
                            mac: cipher.fake_mac(),
                            packet_id: srv_ack_id,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Ack,
                        }
                        .encode()
                        .to_vec();
                        srv_ack_id = srv_ack_id.wrapping_add(1);
                        dg.extend(ch.packet_id.to_be_bytes());
                        udp.send_to(&dg, peer).await.unwrap();
                    } else if !(case == Case::LeaveWithoutAck && parsed.name == "clientdisconnect")
                    {
                        send_ack(&udp, peer, &cipher, &mut srv_ack_id, ch.packet_id).await;
                    }

                    if let Some(tx) = &observed {
                        let _ = tx.send(parsed.clone());
                    }
                    if matches!(case, Case::Tagged | Case::StaleTerminal)
                        && !matches!(parsed.name.as_str(), "clientinit" | "clientdisconnect")
                    {
                        for reply in tagged::replies(&parsed, case == Case::StaleTerminal) {
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &reply).await;
                        }
                        continue;
                    }
                    if let Some(replies) = channels::replies(case, &parsed) {
                        for (delay_ms, reply) in replies {
                            if delay_ms > 0 {
                                tokio::time::sleep(Duration::from_millis(delay_ms)).await;
                            }
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &reply).await;
                        }
                        continue;
                    }
                    if let Some(responses) = directory.respond(case, &parsed, tcp_port) {
                        for response in responses {
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &response).await;
                        }
                        continue;
                    }
                    const OK: &str = "error id=0 msg=ok";
                    const INIT: &str = "initserver aclid=10 virtualserver_name=Rust\\sTest\\sServer virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA=";
                    const CHANNELS:&str = "notifychannellist cid=1 pid=0 channel_order=0 channel_name=Lobby channel_flag_default=1|cid=2 pid=0 channel_order=1 channel_name=Squad";
                    const PEOPLE:&str = "notifycliententerview clid=10 ctid=1 client_nickname=Me client_type=0 client_unique_identifier=ME_UID|clid=11 ctid=1 client_nickname=Peer client_type=0 client_unique_identifier=PEER_UID|clid=99 ctid=1 client_nickname=QueryBot client_type=1";
                    match (case, parsed.name.as_str()) {
                        (Case::LoginRejection(code), "clientinit") => {
                            let reply = format!("error id={code} msg=synthetic-rejection");
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &reply).await;
                            break;
                        }
                        (Case::FloodBanRejection(secs), "clientinit") => {
                            let reply = format!(
                                "error id=3329 msg=connection\\sfailed,\\syou\\sare\\sbanned extra_msg=flood\\sprevention\\syou\\smay\\sretry\\sin\\s{secs}\\sseconds"
                            );
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &reply).await;
                            break;
                        }
                        (_, "clientinit") => {
                            if case == Case::Reorder {
                                let mut delayed = srv_cmd_id;
                                srv_cmd_id += 1;
                                send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, CHANNELS).await;
                                send_cmd(&udp, peer, &cipher, &mut delayed, INIT).await;
                            } else {
                                let init = if matches!(case, Case::IdentityReply(..)) {
                                    "initserver aclid=10 virtualserver_name=Local"
                                } else {
                                    INIT
                                };
                                send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, init).await;
                                send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, CHANNELS).await;
                            }
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, PEOPLE).await;
                            continue;
                        }
                        (_, "servergrouplist") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyservergrouplist sgid=6 name=Server\\sAdmin iconid=300",
                            )
                            .await;
                        }
                        (Case::NoReply, "sendtextmessage") => continue,
                        (Case::ChannelRoundTrip, "clientpoke") => {
                            for cid in [2, 1] {
                                send_cmd(
                                    &udp,
                                    peer,
                                    &cipher,
                                    &mut srv_cmd_id,
                                    &format!("notifyclientmoved clid=10 ctid={cid}"),
                                )
                                .await;
                            }
                        }
                        (Case::EarlyError(code), "ftinitupload") => {
                            let id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                &format!("notifystatusfiletransfer clientftfid={id} status={code}"),
                            )
                            .await;
                        }
                        (Case::LateReply, "sendtextmessage") => {
                            tokio::time::sleep(Duration::from_millis(130)).await;
                        }
                        (Case::LateReply, "clientpoke") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "error id=2568 msg=denied",
                            )
                            .await;
                            continue;
                        }
                        (Case::Reassign, "clientpoke") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyclientleftview clid=11 reasonid=8",
                            )
                            .await;
                            send_cmd(&udp,peer,&cipher,&mut srv_cmd_id,"notifycliententerview clid=11 ctid=1 client_nickname=Other client_type=0 client_unique_identifier=OTHER_UID").await;
                        }

                        (Case::Kick, "clientpoke") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyclientleftview clid=10 reasonid=5",
                            )
                            .await;
                        }
                        (
                            Case::Quota | Case::UnrelatedStatus | Case::StatusSuccess,
                            "ftinitupload",
                        ) => {
                            let id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                            let offer=format!("notifystartupload clientftfid={id} serverftfid=7 seekpos=0 proto=1 ftkey=UL_KEY_000000002 port={tcp_port} ip=127.0.0.1");
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, OK).await;
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                match case {
                                    Case::Quota=>"notifystatusfiletransfer serverftfid=7 status=2068",
                                    Case::StatusSuccess=>"notifystatusfiletransfer serverftfid=7 status=2065",
                                    _=>"notifystatusfiletransfer clientftfid=1 serverftfid=8 status=2068",
                                },
                            )
                            .await;
                            continue;
                        }
                        (_, "clientinfo") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "clid=11 client_nickname=Peer client_platform=iOS client_country=US client_talk_power=50",
                            )
                            .await;
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "error id=0 msg=ok")
                                .await;
                            continue;
                        }
                        (_, "ftgetfilelist") => {
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyfilelist cid=1 path=/ name=notes.txt size=19 type=1|name=images size=0 type=0",
                            )
                            .await;
                            send_cmd(
                                &udp,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyfilelistfinished cid=1 path=/",
                            )
                            .await;
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "error id=0 msg=ok")
                                .await;
                            continue;
                        }
                        (_, "ftinitdownload") => {
                            let ft_id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                            let offer = format!(
                                "notifystartdownload clientftfid={ft_id} ftkey=DL_KEY_000000001 port={tcp_port} size=19 ip=127.0.0.1"
                            );
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "error id=0 msg=ok")
                                .await;
                            continue;
                        }
                        (_, "ftinitupload") => {
                            let ft_id = parsed.first_row().unwrap().get("clientftfid").unwrap();
                            let offer = format!(
                                "notifystartupload clientftfid={ft_id} serverftfid=7 seekpos=0 ftkey=UL_KEY_000000002 port={tcp_port} ip=127.0.0.1"
                            );
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, &offer).await;
                            send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, "error id=0 msg=ok")
                                .await;
                            continue;
                        }
                        (_, "clientdisconnect") => {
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
                        _ => {}
                    }
                    send_cmd(&udp, peer, &cipher, &mut srv_cmd_id, OK).await;
                }
                PacketType::Voice => {
                    let plain = voice.read(&cipher, ch, body);
                    match case {
                        Case::Echo => voice.send(&udp, peer, &cipher, 0, &plain).await,
                        Case::LegacyBundle => voice.send_legacy_bundle(&udp, peer, &cipher).await,
                        Case::VoiceBoundaries => voice.send_boundaries(&udp, peer, &cipher).await,
                        Case::VoiceCopies => voice.send_copies(&udp, peer, &cipher).await,
                        Case::VoiceFailures => voice.send_failures(&udp, peer, &cipher).await,
                        _ => {}
                    }
                    if let Some(tx) = &voice_tx {
                        tx.send((ch.packet_id, plain.get(3).copied())).unwrap();
                    }
                }
                PacketType::Ping => {
                    let h = ServerHeader {
                        mac: cipher.fake_mac(),
                        packet_id: 0,
                        flags: header_flags::UNENCRYPTED,
                        packet_type: PacketType::Pong,
                    };
                    let mut dg = h.encode().to_vec();
                    dg.extend_from_slice(&ch.packet_id.to_be_bytes());
                    udp.send_to(&dg, peer).await.unwrap();
                }
                _ => {}
            }
        }
    });

    udp_addr
}
