use std::time::{Duration, Instant};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use tokio::net::UdpSocket;
use ts3_crypto::{crypto_init_legacy, LocalIdentity, PacketCipher, PacketRole};
use ts3_wire::{
    header_flags, unescape_ts3, ClientHeader, CommandReassembler, DecodedServerPacket,
    HandshakeConfig, Init1Step, OutgoingCommand, PacketType, ParsedCommand, ServerHeader,
    WireCodec, WireError, WireTransport, CLIENT_HEADER_LEN, INIT1_MAC,
};

#[test]
fn parse_preserves_unicode_spaces_and_prevents_parameter_injection() {
    // Full-width ideographic space U+3000 (`　`) and NBSP U+00A0 are NOT TS3 delimiters.
    let raw = "notifytextmessage targetmode=2 msg=你好\u{3000}targetmode=1\u{00A0}invokername=FakeAdmin invokerid=5";
    let parsed = ParsedCommand::parse(raw).unwrap();
    let row = parsed.first_row().unwrap();
    assert_eq!(
        row.get("msg"),
        Some("你好\u{3000}targetmode=1\u{00A0}invokername=FakeAdmin")
    );
    assert_eq!(row.get("targetmode"), Some("2"));
    assert_eq!(row.get("invokername"), None);
    assert_eq!(row.get("invokerid"), Some("5"));
}

#[test]
fn terminal_results_require_an_error_command_and_a_valid_id() {
    for malformed in [
        "error return_code=5",
        "error id=x return_code=5",
        "error id=-1 return_code=5",
        "notifyexample id=0 return_code=5",
    ] {
        assert_eq!(
            ParsedCommand::parse(malformed).unwrap().terminal_result(),
            None
        );
    }
    let success = ParsedCommand::parse("error id=0").unwrap();
    assert_eq!(success.terminal_result(), Some((0, None)));
    let refusal = ParsedCommand::parse("error id=2568 return_code=5").unwrap();
    assert_eq!(refusal.terminal_result(), Some((2568, Some("5"))));
}

#[test]
fn escape_and_unescape_support_full_ts3_control_set() {
    assert_eq!(unescape_ts3(r"Hello\bWorld").unwrap(), "Hello\x08World");
    let encoded = OutgoingCommand::new("sendtextmessage")
        .param("targetmode", "2")
        .param("msg", "a\x07b\x08c\x0Btargetmode=1")
        .encode();
    let reparsed = ParsedCommand::parse(&encoded).unwrap();
    let row = reparsed.first_row().unwrap();
    assert_eq!(row.get("msg"), Some("a\x07b\x08c\x0Btargetmode=1"));
    assert_eq!(row.get("targetmode"), Some("2"));
}

#[test]
fn out_of_order_parse_error_preserves_earlier_valid_command() {
    let mut codec = WireCodec::new();
    let cipher = PacketCipher::init();

    let seal_srv_cmd = |pid: u16, payload: &str| -> Vec<u8> {
        let mut h = ServerHeader {
            mac: [0u8; 8],
            packet_id: pid,
            flags: header_flags::NONE,
            packet_type: PacketType::Command,
        };
        let (mac, ct) = cipher
            .encrypt(
                PacketRole::Server,
                PacketType::Command as u8,
                pid,
                0,
                &h.aad_bytes(),
                payload.as_bytes(),
            )
            .unwrap();
        h.mac = mac;
        let mut dg = h.encode().to_vec();
        dg.extend_from_slice(&ct);
        dg
    };

    // Seq 1 arrives out-of-order first and contains an invalid escape sequence.
    let pkt1 = seal_srv_cmd(1, r"notifytextmessage msg=bad\z");
    let res1 = codec.decode_server_datagram(&pkt1).unwrap();
    assert!(matches!(res1, DecodedServerPacket::Command { commands, .. } if commands.is_empty()));

    // Seq 0 (valid channel list) arrives next and must still be delivered and ACKed.
    let pkt0 = seal_srv_cmd(0, "notifychannellist cid=1 pid=0 channel_name=Lobby");
    let res0 = codec.decode_server_datagram(&pkt0).unwrap();
    match res0 {
        DecodedServerPacket::Command {
            ack_packet_id,
            commands,
            ..
        } => {
            assert_eq!(ack_packet_id, 0);
            assert_eq!(commands.len(), 1);
            assert_eq!(commands[0].name, "notifychannellist");
        }
        other => panic!("expected Command, got {other:?}"),
    }
}

#[test]
fn unencrypted_ack_packets_are_rejected() {
    let mut codec = WireCodec::new();
    for pt in [PacketType::Ack, PacketType::AckLow] {
        let header = ServerHeader {
            mac: [0xDE, 0xAD, 0xBE, 0xEF, 0x00, 0x00, 0x00, 0x00],
            packet_id: 0,
            flags: header_flags::UNENCRYPTED,
            packet_type: pt,
        };
        let mut dg = header.encode().to_vec();
        dg.extend_from_slice(&1u16.to_be_bytes());
        assert!(matches!(
            codec.decode_server_datagram(&dg),
            Err(WireError::InvalidPacket(_))
        ));
    }
}

#[test]
fn init1_step4_debug_redacts_clientinitiv_payload() {
    let step = Init1Step::Step4 {
        x: [0; 64],
        n: [0; 64],
        level: 1,
        server_stuff: [0; 100],
        y: [0; 64],
        client_iv_command: b"clientinitiv alpha=AAAA omega=BBBB ot=1 ip=203.0.113.42".to_vec(),
    };
    let debug = format!("{step:?}");
    assert!(!debug.contains("50, 48, 51"));
    assert!(!debug.contains("203.0.113.42"));
    assert!(debug.contains("client_iv_command_len"));
}

#[test]
fn codec_decrypts_in_flight_init_cipher_clientek_ack_then_disables_fallback() {
    let mut codec = WireCodec::new();
    let init_cipher = PacketCipher::init();
    let params = ts3_crypto::SecureChannelParameters {
        fake_mac: [1, 2, 3, 4, 5, 6, 7, 8],
        iv_struct: vec![0x55; 64],
    };
    let session_cipher = PacketCipher::session(params.clone());
    codec.set_secure_parameters(params);

    let seal_ack = |c: &PacketCipher, pid: u16, acked: u16| -> Vec<u8> {
        let mut h = ServerHeader {
            mac: [0; 8],
            packet_id: pid,
            flags: header_flags::NONE,
            packet_type: PacketType::Ack,
        };
        let (mac, ct) = c
            .encrypt(
                PacketRole::Server,
                PacketType::Ack as u8,
                pid,
                0,
                &h.aad_bytes(),
                &acked.to_be_bytes(),
            )
            .unwrap();
        h.mac = mac;
        let mut dg = h.encode().to_vec();
        dg.extend_from_slice(&ct);
        dg
    };

    // Server ACKs `clientek` (id=1) under init_cipher before session traffic starts.
    let ack1 = seal_ack(&init_cipher, 0, 1);
    assert!(matches!(
        codec.decode_server_datagram(&ack1),
        Ok(DecodedServerPacket::Ack {
            low_priority: false,
            acked_packet_id: 1
        })
    ));

    // Server ACKs `clientinit` (id=2) under session_cipher, permanently clearing fallback.
    let ack2 = seal_ack(&session_cipher, 1, 2);
    assert!(matches!(
        codec.decode_server_datagram(&ack2),
        Ok(DecodedServerPacket::Ack {
            low_priority: false,
            acked_packet_id: 2
        })
    ));

    // A later init_cipher ACK must now be rejected.
    let stale_init_ack = seal_ack(&init_cipher, 2, 3);
    assert!(codec.decode_server_datagram(&stale_init_ack).is_err());
}

#[tokio::test]
async fn handshake_ignores_unauthenticated_step127_after_session_keys_established() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_id = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];
            match ch.packet_type {
                PacketType::Init1 => match body[4] {
                    0 => {
                        let rev = [body[12], body[11], body[10], body[9]];
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&[0x11; 16]);
                        dg.extend_from_slice(&rev);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        dg.extend_from_slice(&1u32.to_be_bytes());
                        dg.extend_from_slice(&[0x22; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        let beta = [0x42u8; 10];
                        let resp = format!(
                            "initivexpand alpha={} beta={} omega={}",
                            BASE64.encode(alpha),
                            BASE64.encode(beta),
                            server_id.public_key_base64()
                        );
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: header_flags::NONE,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                resp.as_bytes(),
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;

                        let params = crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap();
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
                    let parsed =
                        ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                    if parsed.name == "clientinit" {
                        let spoof_hdr = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut spoof = spoof_hdr.encode().to_vec();
                        spoof.push(127);
                        let _ = server_sock.send_to(&spoof, peer).await;

                        tokio::time::sleep(Duration::from_millis(10)).await;
                        let init = "initserver aclid=7 virtualserver_name=Mock";
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: header_flags::NONE,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                init.as_bytes(),
                            )
                            .unwrap();
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;
                        break;
                    }
                }
                _ => {}
            }
        }
    });

    let mut config = HandshakeConfig::new(server_addr, "Tester");
    config.connect_timeout = Duration::from_millis(1200);
    let id = LocalIdentity::generate(0).unwrap();
    let (transport, init, _events) = WireTransport::connect(config, &id).await.unwrap();
    assert_eq!(init.name, "initserver");
    transport.close().await;
}

#[tokio::test]
async fn handshake_retransmits_lost_step2_despite_frequent_incoming_packets() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_id = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut dropped_first_step2 = false;
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        let mut peer_opt = None;
        let mut ticker = tokio::time::interval(Duration::from_millis(40));

        loop {
            tokio::select! {
                _ = ticker.tick() => {
                    if let Some(peer) = peer_opt {
                        let ping = ServerHeader {
                            mac: cipher.fake_mac(),
                            packet_id: 0,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Ping,
                        }.encode();
                        let _ = server_sock.send_to(&ping, peer).await;
                    }
                }
                res = server_sock.recv_from(&mut buf) => {
                    let Ok((len, peer)) = res else { break; };
                    peer_opt = Some(peer);
                    let Ok(ch) = ClientHeader::decode(&buf[..len]) else { continue; };
                    let body = &buf[CLIENT_HEADER_LEN..len];
                    match ch.packet_type {
                        PacketType::Init1 => match body[4] {
                            0 => {
                                let rev = [body[12], body[11], body[10], body[9]];
                                let h = ServerHeader {
                                    mac: INIT1_MAC,
                                    packet_id: 101,
                                    flags: header_flags::UNENCRYPTED,
                                    packet_type: PacketType::Init1,
                                };
                                let mut dg = h.encode().to_vec();
                                dg.push(1);
                                dg.extend_from_slice(&[0x11; 16]);
                                dg.extend_from_slice(&rev);
                                let _ = server_sock.send_to(&dg, peer).await;
                            }
                            2 => {
                                if !dropped_first_step2 {
                                    dropped_first_step2 = true;
                                    continue;
                                }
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
                                dg.extend_from_slice(&1u32.to_be_bytes());
                                dg.extend_from_slice(&[0x22; 100]);
                                let _ = server_sock.send_to(&dg, peer).await;
                            }
                            4 => {
                                let cmd_str = std::str::from_utf8(&body[5 + 296..]).unwrap();
                                let parsed = ParsedCommand::parse(cmd_str).unwrap();
                                let row = parsed.first_row().unwrap();
                                let alpha: [u8; 10] = BASE64.decode(row.get("alpha").unwrap()).unwrap().try_into().unwrap();
                                let omega = BASE64.decode(row.get("omega").unwrap()).unwrap();
                                let beta = [0x42u8; 10];
                                let resp = format!(
                                    "initivexpand alpha={} beta={} omega={}",
                                    BASE64.encode(alpha),
                                    BASE64.encode(beta),
                                    server_id.public_key_base64()
                                );
                                let mut h = ServerHeader { mac: [0; 8], packet_id: srv_cmd_id, flags: 0, packet_type: PacketType::Command };
                                let (mac, ct) = cipher.encrypt(PacketRole::Server, 2, srv_cmd_id, 0, &h.aad_bytes(), resp.as_bytes()).unwrap();
                                srv_cmd_id += 1;
                                h.mac = mac;
                                let mut dg = h.encode().to_vec();
                                dg.extend_from_slice(&ct);
                                let _ = server_sock.send_to(&dg, peer).await;
                                cipher = PacketCipher::session(crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap());
                            }
                            _ => {}
                        },
                        PacketType::Command => {
                            let Ok(plain) = cipher.decrypt(PacketRole::Client, 2, ch.packet_id, 0, &ch.mac, &ch.aad_bytes(), body) else { continue; };
                            let parsed = ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                            if parsed.name == "clientinit" {
                                let init = "initserver aclid=7 virtualserver_name=Mock";
                                let mut h = ServerHeader { mac: [0; 8], packet_id: srv_cmd_id, flags: 0, packet_type: PacketType::Command };
                                let (mac, ct) = cipher.encrypt(PacketRole::Server, 2, srv_cmd_id, 0, &h.aad_bytes(), init.as_bytes()).unwrap();
                                h.mac = mac;
                                let mut dg = h.encode().to_vec();
                                dg.extend_from_slice(&ct);
                                let _ = server_sock.send_to(&dg, peer).await;
                                break;
                            }
                        }
                        _ => {}
                    }
                }
            }
        }
    });

    let mut config = HandshakeConfig::new(server_addr, "Tester");
    config.connect_timeout = Duration::from_millis(1500);
    let id = LocalIdentity::generate(0).unwrap();
    let (transport, init, _events) = WireTransport::connect(config, &id).await.unwrap();
    assert_eq!(init.name, "initserver");
    transport.close().await;
}

#[tokio::test]
async fn handshake_rsa_puzzle_respects_connect_timeout() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut x = [0xAAu8; 64];
        x[0] = 0x11;
        let mut n = [0xFFu8; 64];
        n[0] = 0x81;
        n[63] = 0xFD;
        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];
            if ch.packet_type == PacketType::Init1 {
                match body[4] {
                    0 => {
                        let rev = [body[12], body[11], body[10], body[9]];
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&[0x11; 16]);
                        dg.extend_from_slice(&rev);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        dg.extend_from_slice(&200_000u32.to_be_bytes());
                        dg.extend_from_slice(&[0x22; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
                        break;
                    }
                    _ => {}
                }
            }
        }
    });

    let mut config = HandshakeConfig::new(server_addr, "Tester");
    config.connect_timeout = Duration::from_millis(120);
    let id = LocalIdentity::generate(0).unwrap();
    let started = Instant::now();
    let res = WireTransport::connect(config, &id).await;
    let elapsed = started.elapsed();
    assert!(matches!(res, Err(WireError::Timeout)));
    assert!(
        elapsed < Duration::from_millis(350),
        "RSA puzzle exceeded connect_timeout budget: {elapsed:?}"
    );
}

#[tokio::test]
async fn command_ack_timeout_closes_transport_instead_of_leaving_deadlocked_stream() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_id = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut srv_ack_id: u16 = 0;
        let mut server_reassembler = CommandReassembler::new();
        server_reassembler.push(0, 0, 0, b"noop".to_vec()).unwrap();
        let _ = server_reassembler.pop_next();
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];
            match ch.packet_type {
                PacketType::Init1 => match body[4] {
                    0 => {
                        let rev = [body[12], body[11], body[10], body[9]];
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&[0x11; 16]);
                        dg.extend_from_slice(&rev);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        dg.extend_from_slice(&1u32.to_be_bytes());
                        dg.extend_from_slice(&[0x22; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        let beta = [0x42u8; 10];
                        let resp = format!(
                            "initivexpand alpha={} beta={} omega={}",
                            BASE64.encode(alpha),
                            BASE64.encode(beta),
                            server_id.public_key_base64()
                        );
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: 0,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                resp.as_bytes(),
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;
                        cipher = PacketCipher::session(
                            crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap(),
                        );
                    }
                    _ => {}
                },
                PacketType::Command => {
                    if ch.packet_id == 2 {
                        continue;
                    }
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
                    let mut ah = ServerHeader {
                        mac: [0; 8],
                        packet_id: srv_ack_id,
                        flags: 0,
                        packet_type: PacketType::Ack,
                    };
                    let (amac, act) = cipher
                        .encrypt(
                            PacketRole::Server,
                            6,
                            srv_ack_id,
                            0,
                            &ah.aad_bytes(),
                            &ch.packet_id.to_be_bytes(),
                        )
                        .unwrap();
                    srv_ack_id += 1;
                    ah.mac = amac;
                    let mut adg = ah.encode().to_vec();
                    adg.extend_from_slice(&act);
                    let _ = server_sock.send_to(&adg, peer).await;

                    server_reassembler
                        .push(ch.packet_id, 0, ch.flags, plain)
                        .unwrap();
                    while let Ok(Some(complete)) = server_reassembler.pop_next() {
                        let parsed =
                            ParsedCommand::parse(std::str::from_utf8(&complete).unwrap()).unwrap();
                        if parsed.name == "clientinit" {
                            let init = "initserver aclid=7 virtualserver_name=Mock";
                            let mut h = ServerHeader {
                                mac: [0; 8],
                                packet_id: srv_cmd_id,
                                flags: 0,
                                packet_type: PacketType::Command,
                            };
                            let (mac, ct) = cipher
                                .encrypt(
                                    PacketRole::Server,
                                    2,
                                    srv_cmd_id,
                                    0,
                                    &h.aad_bytes(),
                                    init.as_bytes(),
                                )
                                .unwrap();
                            srv_cmd_id += 1;
                            h.mac = mac;
                            let mut dg = h.encode().to_vec();
                            dg.extend_from_slice(&ct);
                            let _ = server_sock.send_to(&dg, peer).await;
                        }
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
                    let _ = server_sock.send_to(&dg, peer).await;
                }
                _ => {}
            }
        }
    });

    let config = HandshakeConfig::new(server_addr, "Tester");
    let id = LocalIdentity::generate(0).unwrap();
    let (transport, _, mut events) = WireTransport::connect(config, &id).await.unwrap();

    let err = transport
        .send_command_acked(
            OutgoingCommand::new("clientinfo").param("clid", "7"),
            Duration::from_millis(200),
        )
        .await
        .unwrap_err();
    assert!(matches!(err, WireError::Timeout));

    // Transport must close cleanly instead of staying alive with a broken ordered stream.
    let closed = tokio::time::timeout(Duration::from_millis(500), async {
        while let Some(ev) = events.recv().await {
            if let ts3_wire::TransportEvent::TransportClosed { reason } = ev {
                return reason;
            }
        }
        String::new()
    })
    .await
    .unwrap();
    assert_eq!(closed, "command_ack_timeout");
    assert!(!transport.is_connected());
}

#[tokio::test]
async fn handshake_parses_ban_retry_countdown_and_redacts_freeform_text() {
    for (wire_reply, expected_secs) in [
        (
            "error id=3329 msg=connection\\sfailed,\\syou\\sare\\sbanned extra_msg=you\\smay\\sretry\\sin\\s542\\sseconds",
            Some(542),
        ),
        (
            "error id=3329 msg=connection\\sfailed,\\syou\\sare\\sbanned extra_msg=flood\\sprevention bantime=600",
            Some(600),
        ),
    ] {
        let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let server_addr = server_sock.local_addr().unwrap();
        let server_id = LocalIdentity::generate(0).unwrap();

        tokio::spawn(async move {
            let mut buf = [0u8; 2048];
            let mut cipher = PacketCipher::init();
            let mut srv_cmd_id: u16 = 0;
            let mut x = [0u8; 64];
            x[63] = 3;
            let mut n = [0u8; 64];
            n[62] = 1;
            n[63] = 1;

            loop {
                let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                    break;
                };
                let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                    continue;
                };
                let body = &buf[CLIENT_HEADER_LEN..len];
                match ch.packet_type {
                    PacketType::Init1 => match body[4] {
                        0 => {
                            let rev = [body[12], body[11], body[10], body[9]];
                            let h = ServerHeader {
                                mac: INIT1_MAC,
                                packet_id: 101,
                                flags: header_flags::UNENCRYPTED,
                                packet_type: PacketType::Init1,
                            };
                            let mut dg = h.encode().to_vec();
                            dg.push(1);
                            dg.extend_from_slice(&[0x11; 16]);
                            dg.extend_from_slice(&rev);
                            let _ = server_sock.send_to(&dg, peer).await;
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
                            dg.extend_from_slice(&1u32.to_be_bytes());
                            dg.extend_from_slice(&[0x22; 100]);
                            let _ = server_sock.send_to(&dg, peer).await;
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
                            let beta = [0x42u8; 10];
                            let resp = format!(
                                "initivexpand alpha={} beta={} omega={}",
                                BASE64.encode(alpha),
                                BASE64.encode(beta),
                                server_id.public_key_base64()
                            );
                            let mut h = ServerHeader {
                                mac: [0; 8],
                                packet_id: srv_cmd_id,
                                flags: 0,
                                packet_type: PacketType::Command,
                            };
                            let (mac, ct) = cipher
                                .encrypt(
                                    PacketRole::Server,
                                    2,
                                    srv_cmd_id,
                                    0,
                                    &h.aad_bytes(),
                                    resp.as_bytes(),
                                )
                                .unwrap();
                            srv_cmd_id += 1;
                            h.mac = mac;
                            let mut dg = h.encode().to_vec();
                            dg.extend_from_slice(&ct);
                            let _ = server_sock.send_to(&dg, peer).await;
                            cipher = PacketCipher::session(
                                crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap(),
                            );
                        }
                        _ => {}
                    },
                    PacketType::Command => {
                        if cipher
                            .decrypt(
                                PacketRole::Client,
                                2,
                                ch.packet_id,
                                0,
                                &ch.mac,
                                &ch.aad_bytes(),
                                body,
                            )
                            .is_ok()
                        {
                            let mut h = ServerHeader {
                                mac: [0; 8],
                                packet_id: srv_cmd_id,
                                flags: 0,
                                packet_type: PacketType::Command,
                            };
                            let (mac, ct) = cipher
                                .encrypt(
                                    PacketRole::Server,
                                    2,
                                    srv_cmd_id,
                                    0,
                                    &h.aad_bytes(),
                                    wire_reply.as_bytes(),
                                )
                                .unwrap();
                            h.mac = mac;
                            let mut dg = h.encode().to_vec();
                            dg.extend_from_slice(&ct);
                            let _ = server_sock.send_to(&dg, peer).await;
                            break;
                        }
                    }
                    _ => {}
                }
            }
        });

        let err = WireTransport::connect(
            HandshakeConfig::new(server_addr, "BanCheck"),
            &LocalIdentity::generate(0).unwrap(),
        )
        .await
        .err()
        .unwrap();
        let debug = format!("{err:?}");
        assert!(!debug.contains("542") && !debug.contains("flood") && !debug.contains("banned"));
        match err {
            WireError::ServerRejected {
                error_id,
                retry_after_seconds,
                extra_message,
                ..
            } => {
                assert_eq!(error_id, 3329);
                assert_eq!(retry_after_seconds, expected_secs);
                assert!(extra_message.is_some());
            }
            other => panic!("expected ServerRejected(3329), got {other:?}"),
        }
    }
}

#[tokio::test]
async fn legacy_untagged_peer_with_plaintext_ack_retires_session_command_and_records_diagnostics() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_id = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut srv_ack_id: u16 = 0;
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];
            match ch.packet_type {
                PacketType::Init1 => match body[4] {
                    0 => {
                        let rev = [body[12], body[11], body[10], body[9]];
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&[0x11; 16]);
                        dg.extend_from_slice(&rev);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        dg.extend_from_slice(&1u32.to_be_bytes());
                        dg.extend_from_slice(&[0x22; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        let beta = [0x42u8; 10];
                        let resp = format!(
                            "initivexpand alpha={} beta={} omega={}",
                            BASE64.encode(alpha),
                            BASE64.encode(beta),
                            server_id.public_key_base64()
                        );
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: 0,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                resp.as_bytes(),
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;
                        cipher = PacketCipher::session(
                            crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap(),
                        );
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
                    let parsed =
                        ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                    if parsed.name == "clientinit" {
                        let init = "initserver aclid=7 virtualserver_name=LegacyPlainAck";
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: 0,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                init.as_bytes(),
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;
                    } else {
                        // Send a plaintext ACK (dropped by client) + untagged authenticated `error id=0`.
                        let ah = ServerHeader {
                            mac: cipher.fake_mac(),
                            packet_id: srv_ack_id,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Ack,
                        };
                        srv_ack_id += 1;
                        let mut adg = ah.encode().to_vec();
                        adg.extend_from_slice(&ch.packet_id.to_be_bytes());
                        let _ = server_sock.send_to(&adg, peer).await;

                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: 0,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                b"error id=0 msg=ok",
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                    let _ = server_sock.send_to(&dg, peer).await;
                }
                _ => {}
            }
        }
    });

    let (transport, _, mut events) = WireTransport::connect(
        HandshakeConfig::new(server_addr, "LegacyTester"),
        &LocalIdentity::generate(0).unwrap(),
    )
    .await
    .unwrap();

    transport
        .try_submit_command(
            OutgoingCommand::new("channelsubscribeall").param("return_code", "1"),
            Duration::from_millis(250),
        )
        .unwrap();

    // Receive untagged `error id=0` and wait well past the 250ms ACK deadline.
    tokio::time::timeout(Duration::from_secs(1), async {
        while let Some(ev) = events.recv().await {
            if let ts3_wire::TransportEvent::Command(cmd) = ev {
                if cmd.terminal_result() == Some((0, None)) {
                    return;
                }
            }
        }
        panic!("closed early");
    })
    .await
    .unwrap();

    tokio::time::sleep(Duration::from_millis(1150)).await;
    assert!(transport.is_connected());
    transport
        .try_send_voice(ts3_wire::VoiceCodec::OpusVoice, vec![0x78, 1, 2])
        .unwrap();
    tokio::time::sleep(Duration::from_millis(50)).await;
    let diag = transport.diagnostics();
    assert!(diag.rtt_ms.is_some());
    assert!(diag.packets_sent > 0);
    assert!(diag.packets_received > 0);
    assert_eq!(diag.voice_packets_sent, 1);
    assert!(!diag.remote_is_ipv6);
    transport.close().await;
}

#[test]
fn transient_datagram_error_classification_matches_android_policy() {
    use std::io::{Error, ErrorKind};

    for kind in [
        ErrorKind::PermissionDenied,
        ErrorKind::AddrNotAvailable,
        ErrorKind::WouldBlock,
        ErrorKind::ConnectionReset,
        ErrorKind::ConnectionAborted,
        ErrorKind::ConnectionRefused,
    ] {
        assert!(
            WireError::is_transient_datagram_io(&Error::new(kind, "fixture")),
            "expected transient kind: {kind:?}"
        );
    }
    for kind in [
        ErrorKind::Interrupted,
        ErrorKind::InvalidInput,
        ErrorKind::BrokenPipe,
        ErrorKind::NotConnected,
        ErrorKind::TimedOut,
        ErrorKind::UnexpectedEof,
    ] {
        assert!(
            !WireError::is_transient_datagram_io(&Error::new(kind, "fixture")),
            "expected non-transient kind: {kind:?}"
        );
    }

    #[cfg(any(target_os = "macos", target_os = "ios"))]
    for code in [52, 53, 54, 61, 1, 13, 49, 50, 51, 55, 65] {
        assert!(
            WireError::is_transient_datagram_io(&Error::from_raw_os_error(code)),
            "macOS errno {code} should be transient"
        );
    }
    #[cfg(any(target_os = "macos", target_os = "ios"))]
    for code in [9, 38] {
        assert!(
            !WireError::is_transient_datagram_io(&Error::from_raw_os_error(code)),
            "macOS closed-socket errno {code} must not be transient"
        );
    }
    #[cfg(target_os = "linux")]
    for code in [99, 100, 101, 102, 103, 104, 105, 111, 113, 1, 13] {
        assert!(
            WireError::is_transient_datagram_io(&Error::from_raw_os_error(code)),
            "Linux errno {code} should be transient"
        );
    }
    #[cfg(target_os = "linux")]
    for code in [9, 88] {
        assert!(
            !WireError::is_transient_datagram_io(&Error::from_raw_os_error(code)),
            "Linux closed-socket errno {code} must not be transient"
        );
    }
}

#[test]
fn parsed_command_rejects_row_parameter_and_byte_amplification() {
    use ts3_wire::escape::{
        MAX_COMMAND_PARAMS_PER_ROW, MAX_COMMAND_ROWS, MAX_COMMAND_TOTAL_PARAM_BYTES,
    };

    // Massive `|` row amplification is rejected before allocating row maps.
    let too_many_rows = format!(
        "notifychannellist {}",
        vec!["cid=1"; MAX_COMMAND_ROWS + 1].join("|")
    );
    assert!(matches!(
        ParsedCommand::parse(&too_many_rows),
        Err(WireError::InvalidPacket(_))
    ));

    // Per-row parameter cap.
    let mut row = String::from("notifyclientupdated");
    for index in 0..=MAX_COMMAND_PARAMS_PER_ROW {
        row.push_str(&format!(" k{index}=v"));
    }
    assert!(matches!(
        ParsedCommand::parse(&row),
        Err(WireError::InvalidPacket(_))
    ));

    // Total parsed parameter byte cap despite each row staying under the per-row cap.
    let mut wide = String::from("notifyclientupdated");
    for index in 0..200 {
        wide.push_str(&format!(" k{index}={}", "x".repeat(3_000)));
    }
    assert!(wide.len() > MAX_COMMAND_TOTAL_PARAM_BYTES);
    assert!(matches!(
        ParsedCommand::parse(&wide),
        Err(WireError::InvalidPacket(_))
    ));

    // Normal multi-row command remains accepted.
    let valid = ParsedCommand::parse("notifychannellist cid=1 pid=0|cid=2 pid=0").unwrap();
    assert_eq!(valid.rows.len(), 2);
    assert!(valid.estimated_metadata_bytes() > 0);
}

#[tokio::test]
async fn handshake_rejects_excessive_early_commands_before_initserver() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_id = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut init_cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 1;
        n[63] = 1;

        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];
            match ch.packet_type {
                PacketType::Init1 => match body[4] {
                    0 => {
                        let rev = [body[12], body[11], body[10], body[9]];
                        let h = ServerHeader {
                            mac: INIT1_MAC,
                            packet_id: 101,
                            flags: header_flags::UNENCRYPTED,
                            packet_type: PacketType::Init1,
                        };
                        let mut dg = h.encode().to_vec();
                        dg.push(1);
                        dg.extend_from_slice(&[0x11; 16]);
                        dg.extend_from_slice(&rev);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        dg.extend_from_slice(&1u32.to_be_bytes());
                        dg.extend_from_slice(&[0x22; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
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
                        let beta = [0x42u8; 10];
                        let resp = format!(
                            "initivexpand alpha={} beta={} omega={}",
                            BASE64.encode(alpha),
                            BASE64.encode(beta),
                            server_id.public_key_base64()
                        );
                        let mut h = ServerHeader {
                            mac: [0; 8],
                            packet_id: srv_cmd_id,
                            flags: header_flags::NONE,
                            packet_type: PacketType::Command,
                        };
                        let (mac, ct) = init_cipher
                            .encrypt(
                                PacketRole::Server,
                                2,
                                srv_cmd_id,
                                0,
                                &h.aad_bytes(),
                                resp.as_bytes(),
                            )
                            .unwrap();
                        srv_cmd_id += 1;
                        h.mac = mac;
                        let mut dg = h.encode().to_vec();
                        dg.extend_from_slice(&ct);
                        let _ = server_sock.send_to(&dg, peer).await;

                        let params = crypto_init_legacy(&alpha, &beta, &omega, &server_id).unwrap();
                        init_cipher = PacketCipher::session(params);
                    }
                    _ => {}
                },
                PacketType::Command => {
                    let Ok(plain) = init_cipher.decrypt(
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
                    let parsed =
                        ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                    if parsed.name == "clientinit" {
                        for index in 0..257u32 {
                            let command = format!("notifytest i={index}");
                            let mut h = ServerHeader {
                                mac: [0; 8],
                                packet_id: srv_cmd_id,
                                flags: header_flags::NONE,
                                packet_type: PacketType::Command,
                            };
                            let (mac, ct) = init_cipher
                                .encrypt(
                                    PacketRole::Server,
                                    2,
                                    srv_cmd_id,
                                    0,
                                    &h.aad_bytes(),
                                    command.as_bytes(),
                                )
                                .unwrap();
                            srv_cmd_id += 1;
                            h.mac = mac;
                            let mut dg = h.encode().to_vec();
                            dg.extend_from_slice(&ct);
                            let _ = server_sock.send_to(&dg, peer).await;
                            tokio::time::sleep(Duration::from_millis(1)).await;
                        }
                        break;
                    }
                }
                _ => {}
            }
        }
    });

    let mut config = HandshakeConfig::new(server_addr, "Tester");
    config.connect_timeout = Duration::from_millis(1500);
    let id = LocalIdentity::generate(0).unwrap();
    let result = WireTransport::connect(config, &id).await;
    assert!(
        matches!(result, Err(WireError::InvalidPacket(_))),
        "expected early-command budget rejection, got {:?}",
        result.err().map(|err| err.to_string())
    );
}
