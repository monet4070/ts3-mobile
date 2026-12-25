use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use std::{
    net::SocketAddr,
    time::{Duration, Instant},
};
use tokio::net::UdpSocket;
use ts3_crypto::{LocalIdentity, PacketCipher, PacketRole};
use ts3_wire::{
    header_flags, ClientHeader, CommandRow, DecodedServerPacket, EncodedReliableFragment,
    HandshakeConfig, Init1Step, OutgoingCommand, PacketType, ParsedCommand, ServerHeader,
    WireCodec, WireError, CLIENT_HEADER_LEN, INIT1_MAC,
};

// Exercise the private handshake engine without making key injection a public transport option.
#[path = "../src/datagram.rs"]
mod datagram;
#[path = "../src/handshake.rs"]
mod handshake;

#[tokio::test]
async fn modern_login_reaches_initserver_and_exchanges_an_encrypted_command() {
    let server_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let server_addr = server_sock.local_addr().unwrap();
    let server_identity = LocalIdentity::generate(0).unwrap();
    // The mock and caller share fresh, test-local ephemeral material. This verifies
    // protocol sequencing and the cipher transition, not independent server key derivation.
    let ephemeral = ts3_crypto::generate_ephemeral_ed25519();
    let server = tokio::spawn(async move {
        let mut buf = [0u8; 2048];
        let init_cipher = PacketCipher::init();
        let mut srv_cmd_id: u16 = 0;
        let mut srv_ack_id: u16 = 0;
        let beta54 = [0x33u8; 54];
        let mut x = [0u8; 64];
        x[63] = 2;
        let mut n = [0u8; 64];
        n[62] = 0x01;
        n[63] = 0x01;

        // Synthetic 1-block ephemeral license chain whose derived key is verifiable by client.
        let mut server_ephem_seed = [0u8; 32];
        for (i, b) in server_ephem_seed.iter_mut().enumerate() {
            *b = (i + 17) as u8;
        }
        let (ephem_pub, _) = ts3_crypto::ephemeral_ed25519_from_seed(server_ephem_seed);
        let mut license = Vec::new();
        license.push(1); // version 1
        license.push(0); // key type 0
        license.extend_from_slice(&ephem_pub);
        license.push(32); // Ephemeral block
        license.extend_from_slice(&100u32.to_be_bytes());
        license.extend_from_slice(&200u32.to_be_bytes());

        let server_proof = server_identity.sign_ecdsa_der(&license);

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
            let _ = sock.send_to(&dg, peer).await;
        }

        let mut client_omega = Vec::new();
        let mut session_cipher: Option<PacketCipher> = None;
        let mut alpha = [0u8; 10];
        let mut logged_in = false;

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
                        dg.extend_from_slice(&[0x12u8; 16]);
                        dg.extend_from_slice(&rev);
                        // A valid-looking Step1 prefix of an oversized packet must not win
                        // over the following complete Step1 with the expected server bytes.
                        let mut oversized = dg.clone();
                        oversized[12..28].fill(0x69);
                        oversized.resize(2049, 0);
                        server_sock.send_to(&oversized, peer).await.unwrap();
                        server_sock.send_to(&dg, peer).await.unwrap();
                    }
                    2 => {
                        assert_eq!(&body[5..21], &[0x12; 16]);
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
                        dg.extend_from_slice(&[0x34u8; 100]);
                        let _ = server_sock.send_to(&dg, peer).await;
                    }
                    4 => {
                        let cmd_str = std::str::from_utf8(&body[5 + 296..]).unwrap();
                        let parsed = ParsedCommand::parse(cmd_str).unwrap();
                        let row = parsed.first_row().unwrap();
                        alpha = BASE64
                            .decode(row.get("alpha").unwrap())
                            .unwrap()
                            .try_into()
                            .unwrap();
                        client_omega = BASE64.decode(row.get("omega").unwrap()).unwrap();

                        let resp = format!(
                            "initivexpand2 l={} beta={} omega={} ot=1 proof={}",
                            BASE64.encode(&license),
                            BASE64.encode(beta54),
                            server_identity.public_key_base64(),
                            BASE64.encode(&server_proof),
                        );
                        send_cmd(&server_sock, peer, &init_cipher, &mut srv_cmd_id, &resp).await;
                    }
                    _ => {}
                },
                PacketType::Command => {
                    if let Some(cipher) = &session_cipher {
                        let plain = cipher
                            .decrypt(
                                PacketRole::Client,
                                2,
                                ch.packet_id,
                                0,
                                &ch.mac,
                                &ch.aad_bytes(),
                                body,
                            )
                            .unwrap();
                        let cmd =
                            ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                        send_ack(&server_sock, peer, cipher, &mut srv_ack_id, ch.packet_id).await;
                        if !logged_in {
                            assert_eq!(cmd.name, "clientinit");
                            assert_eq!(ch.packet_id, 2);
                            assert_eq!(
                                cmd.first_row().unwrap().get("client_platform"),
                                Some("Windows")
                            );
                            assert_eq!(
                                cmd.first_row().unwrap().get("client_nickname"),
                                Some("ModernClient")
                            );
                            send_cmd(
                                &server_sock,
                                peer,
                                cipher,
                                &mut srv_cmd_id,
                                "initserver aclid=42 virtualserver_name=Modern",
                            )
                            .await;
                            logged_in = true;
                        } else {
                            assert_eq!(ch.client_id, 42);
                            assert_eq!(cmd.name, "channelsubscribeall");
                            send_cmd(
                                &server_sock,
                                peer,
                                cipher,
                                &mut srv_cmd_id,
                                "error id=0 msg=ok",
                            )
                            .await;
                            return;
                        }
                    } else {
                        // First command after initivexpand2 MUST be `clientek` under init_cipher!
                        let plain = init_cipher
                            .decrypt(
                                PacketRole::Client,
                                2,
                                ch.packet_id,
                                0,
                                &ch.mac,
                                &ch.aad_bytes(),
                                body,
                            )
                            .unwrap();
                        send_ack(
                            &server_sock,
                            peer,
                            &init_cipher,
                            &mut srv_ack_id,
                            ch.packet_id,
                        )
                        .await;
                        let parsed =
                            ParsedCommand::parse(std::str::from_utf8(&plain).unwrap()).unwrap();
                        assert_eq!(parsed.name, "clientek");
                        assert_eq!(ch.packet_id, 1);
                        let row = parsed.first_row().unwrap();
                        let ek_pub = BASE64.decode(row.get("ek").unwrap()).unwrap();
                        let ek_proof = BASE64.decode(row.get("proof").unwrap()).unwrap();
                        assert_eq!(ek_pub.len(), 32);
                        // Verify client's ECDSA proof over ek || beta54.
                        let mut proof_msg = [0u8; 86];
                        proof_msg[..32].copy_from_slice(&ek_pub);
                        proof_msg[32..86].copy_from_slice(&beta54);
                        ts3_crypto::verify_ecdsa_der(&client_omega, &proof_msg, &ek_proof).unwrap();
                        assert_eq!(ek_pub, ephemeral.0);
                        let params =
                            ts3_crypto::crypto_init2(&license, &alpha, &beta54, &ephemeral.1)
                                .unwrap();
                        session_cipher = Some(PacketCipher::session(params));
                    }
                }
                _ => {}
            }
        }
        panic!("mock server exited before receiving the subscription");
    });

    let socket = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    socket.connect(server_addr).await.unwrap();
    let identity = LocalIdentity::generate(0).unwrap();
    let config = HandshakeConfig::new(server_addr, "ModernClient");
    let mut codec = WireCodec::new();
    let (init, early) = handshake::run_handshake(
        &socket,
        &mut codec,
        &config,
        &identity,
        Instant::now() + Duration::from_secs(3),
        || ephemeral,
    )
    .await
    .unwrap();
    assert!(early.is_empty());
    assert_eq!(init.name, "initserver");
    assert_eq!(init.first_row().unwrap().get_i32("aclid"), Some(42));

    codec.set_client_id(42);
    for fragment in codec
        .encode_command(&OutgoingCommand::new("channelsubscribeall"), false)
        .unwrap()
    {
        socket.send(&fragment.datagram).await.unwrap();
    }
    tokio::time::timeout(Duration::from_secs(2), async {
        let mut buf = [0u8; 2048];
        loop {
            let len = socket.recv(&mut buf).await.unwrap();
            if let DecodedServerPacket::Command { commands, .. } =
                codec.decode_server_datagram(&buf[..len]).unwrap()
            {
                assert_eq!(commands[0].name, "error");
                assert_eq!(commands[0].first_row().unwrap().get_i32("id"), Some(0));
                break;
            }
        }
        server.await.unwrap();
    })
    .await
    .unwrap();
}
