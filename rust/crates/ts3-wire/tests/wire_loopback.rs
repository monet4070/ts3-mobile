use std::{net::SocketAddr, time::Duration};

use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use tokio::net::UdpSocket;
use ts3_crypto::{
    crypto_init_legacy, LocalIdentity, PacketCipher, PacketRole, SecureChannelParameters,
};
use ts3_wire::{
    decode_server_voice_body, escape_ts3, fragment_command, header_flags, unescape_ts3,
    ClientHeader, CommandReassembler, HandshakeConfig, OutgoingCommand, PacketType, ParsedCommand,
    ServerHeader, TransportEvent, VoiceCodec, VoicePacketCounter, WireCodec, WireError,
    WireTransport, CLIENT_HEADER_LEN, INIT1_MAC,
};

#[test]
fn ts3_command_escape_unescape_and_multirow_parse() {
    let original = "Hello world / pipe|slash\\tab\tline\nreturn\rform\x0C";
    let escaped = escape_ts3(original);
    assert_eq!(
        escaped,
        "Hello\\sworld\\s\\/\\spipe\\pslash\\\\tab\\tline\\nreturn\\rform\\f"
    );
    assert_eq!(unescape_ts3(&escaped).unwrap(), original);

    let parsed = ParsedCommand::parse(
        "notifychannellist cid=1 pid=0 channel_name=Default\\sChannel|cid=2 pid=1 channel_name=Sub\\/Room",
    )
    .unwrap();
    assert_eq!(parsed.name, "notifychannellist");
    assert_eq!(parsed.rows.len(), 2);
    assert_eq!(parsed.rows[0].get("channel_name"), Some("Default Channel"));
    assert_eq!(parsed.rows[1].get("channel_name"), Some("Sub/Room"));
    assert_eq!(parsed.rows[1].get_i32("cid"), Some(2));
}

#[test]
fn command_fragmentation_and_out_of_order_reassembly() {
    let payload: Vec<u8> = (0..1200).map(|i| b'a' + (i % 26) as u8).collect();
    let fragments = fragment_command(&payload, header_flags::NEW_PROTOCOL);
    assert_eq!(fragments.len(), 3);
    assert_ne!(fragments[0].flags & header_flags::FRAGMENTED, 0);
    assert_eq!(fragments[1].flags & header_flags::FRAGMENTED, 0);
    assert_ne!(fragments[2].flags & header_flags::FRAGMENTED, 0);

    // Deliver fragments out of order (2, 0, 1) and verify exact reassembly.
    let mut reassembler = CommandReassembler::new();
    reassembler
        .push(2, 0, fragments[2].flags, fragments[2].payload.clone())
        .unwrap();
    assert!(reassembler.pop_next().unwrap().is_none());

    reassembler
        .push(0, 0, fragments[0].flags, fragments[0].payload.clone())
        .unwrap();
    assert!(reassembler.pop_next().unwrap().is_none());

    reassembler
        .push(1, 0, fragments[1].flags, fragments[1].payload.clone())
        .unwrap();
    let combined = reassembler.pop_next().unwrap().unwrap();
    assert_eq!(combined, payload);
}

#[test]
fn issue36_voice_counter_rollover_and_legacy_opus_normalization() {
    let params = SecureChannelParameters {
        fake_mac: [0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88],
        iv_struct: vec![0xAA; 64],
    };
    let cipher = PacketCipher::session(params);
    let mut counter = VoicePacketCounter::new();

    // Helper to seal a server voice packet at a given (packet_id, generation).
    let seal = |pid: u16, gen: u32, payload: &[u8]| -> ([u8; 8], [u8; 3], Vec<u8>) {
        let header = ServerHeader {
            mac: [0u8; 8],
            packet_id: pid,
            flags: header_flags::NONE,
            packet_type: PacketType::Voice,
        };
        let aad = header.aad_bytes();
        let (mac, ct) = cipher
            .encrypt(PacketRole::Server, 0, pid, gen, &aad, payload)
            .unwrap();
        (mac, aad, ct)
    };

    // Normal packet near wrap boundary in generation 0.
    let (mac0, aad0, ct0) = seal(65_530, 0, b"\x00\x01\x00\x02\x04opus");
    let (g0, p0) = counter
        .decrypt(&cipher, 0, 65_530, &mac0, &aad0, &ct0)
        .unwrap();
    assert_eq!(g0, 0);
    counter.accept(65_530, g0, true);
    assert_eq!(p0, b"\x00\x01\x00\x02\x04opus");

    // Rollover into generation 1.
    let (mac1, aad1, ct1) = seal(5, 1, b"\x00\x02\x00\x02\x04next");
    let (g1, _) = counter.decrypt(&cipher, 0, 5, &mac1, &aad1, &ct1).unwrap();
    assert_eq!(g1, 1);
    counter.accept(5, g1, true);
    assert_eq!(counter.generation(), 1);

    // Late packet from generation 0 within 100-packet reorder window still decrypts without regressing generation.
    let (mac_late, aad_late, ct_late) = seal(65_532, 0, b"\x00\x03\x00\x02\x04late");
    let (g_late, _) = counter
        .decrypt(&cipher, 0, 65_532, &mac_late, &aad_late, &ct_late)
        .unwrap();
    assert_eq!(g_late, 0);
    counter.accept(65_532, g_late, true);
    assert_eq!(counter.generation(), 1);

    // Issue #36 legacy Opus 0x10 single-byte prefix normalization.
    // Flags = FRAGMENTED (0x10), without NEW_PROTOCOL (0x20):
    // Body = [pid=1, clid=7, codec=4(OpusVoice), prefix=0x01, toc=0x78 (mono 20ms hybrid code 0), payload...]
    let legacy_body = vec![0x00, 0x01, 0x00, 0x07, 4, 0x01, 0x78, 0xDE, 0xAD, 0xBE];
    let decoded = decode_server_voice_body(header_flags::FRAGMENTED, false, &legacy_body).unwrap();
    assert_eq!(decoded.codec, VoiceCodec::OpusVoice);
    assert_eq!(decoded.codec_data, vec![0x78, 0xDE, 0xAD, 0xBE]);

    // Valid CELT 2-frame VBR packet must NOT be stripped.
    // orig_toc = 0x82 (CELT_ONLY | TWO_VBR_FRAMES), first_len = 0x08 (8 bytes), second frame = 2 bytes.
    let mut celt_vbr = vec![0x00, 0x02, 0x00, 0x07, 4, 0x82, 0x08];
    celt_vbr.extend_from_slice(&[0xAA; 10]);
    let kept = decode_server_voice_body(header_flags::FRAGMENTED, false, &celt_vbr).unwrap();
    assert_eq!(kept.codec_data[0], 0x82);
}

#[test]
fn plaintext_voice_rejects_mismatched_session_marker() {
    let mut codec = WireCodec::new();
    codec.set_secure_parameters(SecureChannelParameters {
        fake_mac: [1, 2, 3, 4, 5, 6, 7, 8],
        iv_struct: vec![9; 20],
    });
    let bad_header = ServerHeader {
        mac: [9, 9, 9, 9, 9, 9, 9, 9],
        packet_id: 1,
        flags: header_flags::UNENCRYPTED,
        packet_type: PacketType::Voice,
    };
    let mut dg = bad_header.encode().to_vec();
    dg.extend_from_slice(&[0, 1, 0, 2, 4, 0x78, 0x01]);
    assert!(matches!(
        codec.decode_server_datagram(&dg),
        Err(WireError::InvalidPacket("voice session marker mismatch"))
    ));
}

/// Spins up a real local mock TeamSpeak UDP server implementing the 5-step INIT1 + legacy ECDH
/// handshake, reliable command ACKs, `clientinfo`, and bidirectional voice packets.
async fn spawn_mock_ts3_server(reject_error_id: Option<(i32, &'static str)>) -> SocketAddr {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_identity = LocalIdentity::generate(0).unwrap();

    tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let mut cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut srv_ack_id: u16 = 0;
        let mut srv_voice_id: u16 = 0;
        let server_stuff16 = [0x5Au8; 16];
        let server_stuff100 = [0xA5u8; 100];
        let mut x = [0u8; 64];
        x[63] = 3;
        let mut n = [0u8; 64];
        n[62] = 0x01;
        n[63] = 0x01;
        let level: u32 = 4;

        async fn send_srv_cmd(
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
            let aad = h.aad_bytes();
            let (mac, ct) = c
                .encrypt(PacketRole::Server, 2, id, 0, &aad, cmd.as_bytes())
                .unwrap();
            h.mac = mac;
            let mut dg = h.encode().to_vec();
            dg.extend_from_slice(&ct);
            let _ = sock.send_to(&dg, peer).await;
        }

        async fn send_srv_ack(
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
            let aad = h.aad_bytes();
            let (mac, ct) = c
                .encrypt(PacketRole::Server, 6, id, 0, &aad, &acked.to_be_bytes())
                .unwrap();
            h.mac = mac;
            let mut dg = h.encode().to_vec();
            dg.extend_from_slice(&ct);
            let _ = sock.send_to(&dg, peer).await;
        }

        loop {
            let Ok((len, peer)) = server_sock.recv_from(&mut buf).await else {
                break;
            };
            let Ok(ch) = ClientHeader::decode(&buf[..len]) else {
                continue;
            };
            let body = &buf[CLIENT_HEADER_LEN..len];

            match ch.packet_type {
                PacketType::Init1 => {
                    // Client INIT1 body: [4B version][1B step][...]
                    let step = body[4];
                    match step {
                        0 => {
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
                            dg.extend_from_slice(&level.to_be_bytes());
                            dg.extend_from_slice(&server_stuff100);
                            let _ = server_sock.send_to(&dg, peer).await;
                        }
                        4 => {
                            let cmd_str = std::str::from_utf8(&body[5 + 296..]).unwrap();
                            let parsed = ParsedCommand::parse(cmd_str).unwrap();
                            assert_eq!(parsed.name, "clientinitiv");
                            let row = parsed.first_row().unwrap();
                            let client_alpha: [u8; 10] = BASE64
                                .decode(row.get("alpha").unwrap())
                                .unwrap()
                                .try_into()
                                .unwrap();
                            let client_omega = BASE64.decode(row.get("omega").unwrap()).unwrap();
                            let beta = [0x42u8; 10];

                            let resp = format!(
                                "initivexpand alpha={} beta={} omega={}",
                                BASE64.encode(client_alpha),
                                BASE64.encode(beta),
                                server_identity.public_key_base64()
                            );
                            send_srv_cmd(&server_sock, peer, &cipher, &mut srv_cmd_id, &resp).await;

                            // Server derives exact same legacy ECDH shared secret with client omega.
                            let params = crypto_init_legacy(
                                &client_alpha,
                                &beta,
                                &client_omega,
                                &server_identity,
                            )
                            .unwrap();
                            cipher = PacketCipher::session(params);
                        }
                        _ => {}
                    }
                }
                PacketType::Command => {
                    let aad = ch.aad_bytes();
                    let Ok(plain) =
                        cipher.decrypt(PacketRole::Client, 2, ch.packet_id, 0, &ch.mac, &aad, body)
                    else {
                        continue;
                    };
                    send_srv_ack(&server_sock, peer, &cipher, &mut srv_ack_id, ch.packet_id).await;
                    let text = std::str::from_utf8(&plain).unwrap();
                    let parsed = ParsedCommand::parse(text).unwrap();
                    match parsed.name.as_str() {
                        "clientinit" => {
                            if let Some((err_id, msg)) = reject_error_id {
                                let err_cmd = format!("error id={err_id} msg={msg}");
                                send_srv_cmd(
                                    &server_sock,
                                    peer,
                                    &cipher,
                                    &mut srv_cmd_id,
                                    &err_cmd,
                                )
                                .await;
                            } else {
                                let initserver = "initserver aclid=7 virtualserver_name=Mock\\sTS3 virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA= virtualserver_welcomemessage=Welcome\\sRust";
                                send_srv_cmd(
                                    &server_sock,
                                    peer,
                                    &cipher,
                                    &mut srv_cmd_id,
                                    initserver,
                                )
                                .await;

                                // Also send an encrypted server Opus voice frame right after initserver.
                                let vpid = srv_voice_id;
                                srv_voice_id = srv_voice_id.wrapping_add(1);
                                let mut vh = ServerHeader {
                                    mac: [0u8; 8],
                                    packet_id: vpid,
                                    flags: header_flags::NONE,
                                    packet_type: PacketType::Voice,
                                };
                                let vbody = [0, 0, 0, 9, 4, 0x78, 0x11, 0x22, 0x33];
                                let (vmac, vct) = cipher
                                    .encrypt(
                                        PacketRole::Server,
                                        0,
                                        vpid,
                                        0,
                                        &vh.aad_bytes(),
                                        &vbody,
                                    )
                                    .unwrap();
                                vh.mac = vmac;
                                let mut vdg = vh.encode().to_vec();
                                vdg.extend_from_slice(&vct);
                                let _ = server_sock.send_to(&vdg, peer).await;
                            }
                        }
                        "clientinfo" => {
                            send_srv_cmd(
                                &server_sock,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "error id=0 msg=ok",
                            )
                            .await;
                        }
                        "clientdisconnect" => {
                            send_srv_cmd(
                                &server_sock,
                                peer,
                                &cipher,
                                &mut srv_cmd_id,
                                "notifyclientleftview clid=7 reasonid=8",
                            )
                            .await;
                            break;
                        }
                        _ => {}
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

    server_addr
}

#[tokio::test]
async fn wire_transport_completes_full_handshake_commands_and_voice() {
    let addr = spawn_mock_ts3_server(None).await;
    let identity = LocalIdentity::generate(0).unwrap();
    let config = HandshakeConfig::new(addr, "RustTester");

    let (transport, initserver, mut events) =
        WireTransport::connect(config, &identity).await.unwrap();
    assert_eq!(transport.client_id(), 7);
    assert_eq!(
        initserver
            .first_row()
            .unwrap()
            .get("virtualserver_welcomemessage"),
        Some("Welcome Rust")
    );

    // Receive server Opus voice packet.
    let mut got_voice = false;
    let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
    while tokio::time::Instant::now() < deadline {
        if let Ok(Some(TransportEvent::Voice(v))) =
            tokio::time::timeout(Duration::from_millis(200), events.recv()).await
        {
            assert_eq!(v.client_id, 9);
            assert_eq!(v.codec, VoiceCodec::OpusVoice);
            assert_eq!(v.codec_data, vec![0x78, 0x11, 0x22, 0x33]);
            got_voice = true;
            break;
        }
    }
    assert!(got_voice, "expected encrypted voice frame from mock server");

    // Send outgoing Opus frame + reliable `clientinfo` command and confirm ACK + reply.
    transport
        .try_send_voice(VoiceCodec::OpusVoice, vec![0x78, 0xAA, 0xBB])
        .unwrap();
    transport
        .send_command_acked(
            OutgoingCommand::new("clientinfo").param("clid", "7"),
            Duration::from_secs(2),
        )
        .await
        .unwrap();

    let reply = tokio::time::timeout(Duration::from_secs(2), async {
        loop {
            if let Some(TransportEvent::Command(cmd)) = events.recv().await {
                if cmd.name == "error" {
                    return cmd;
                }
            }
        }
    })
    .await
    .unwrap();
    assert_eq!(reply.first_row().unwrap().get_i32("id"), Some(0));

    transport.close().await;
    assert!(!transport.is_connected());
}

#[tokio::test]
async fn wire_transport_reports_handshake_server_rejection() {
    let addr =
        spawn_mock_ts3_server(Some((521, "too\\smany\\sclones\\salready\\sconnected"))).await;
    let identity = LocalIdentity::generate(0).unwrap();
    let config = HandshakeConfig::new(addr, "CloneClient");

    let err = WireTransport::connect(config, &identity)
        .await
        .err()
        .unwrap();
    match err {
        WireError::ServerRejected {
            error_id, message, ..
        } => {
            assert_eq!(error_id, 521);
            assert!(message.contains("clones"));
        }
        other => panic!("expected ServerRejected(521), got {other:?}"),
    }
}

#[test]
fn compressed_fragmented_server_command_reassembles_and_decompresses() {
    // Real TS3j QuickLZ level-1 compressed payload of a multi-row notifychannellist command.
    let qlz_hex = "476d000000c9000000000000926e6f746966796368616e6e656c6c697374206369643d312070f17b302055e75f6f200020b5726465723d28606e616d653d44656661756c745c7343e478207c635b32706b1531675a807b155c54000080733275e233706b1532605a1d6c5c7333";
    let compressed: Vec<u8> = (0..qlz_hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&qlz_hex[i..i + 2], 16).unwrap())
        .collect();

    let mid = compressed.len() / 2;
    let mut reassembler = CommandReassembler::new();
    // First fragment carries both FRAGMENTED and COMPRESSED flags; last fragment toggles FRAGMENTED.
    reassembler
        .push(
            0,
            0,
            header_flags::FRAGMENTED | header_flags::COMPRESSED,
            compressed[..mid].to_vec(),
        )
        .unwrap();
    assert!(reassembler.pop_next().unwrap().is_none());

    reassembler
        .push(1, 0, header_flags::FRAGMENTED, compressed[mid..].to_vec())
        .unwrap();
    let plain = reassembler.pop_next().unwrap().unwrap();
    let cmd = ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
    assert_eq!(cmd.name, "notifychannellist");
    assert_eq!(cmd.rows.len(), 3);
    assert_eq!(cmd.rows[0].get("channel_name"), Some("Default Channel"));
    assert_eq!(cmd.rows[2].get("channel_name"), Some("Default Channel 3"));
}
