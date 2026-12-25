mod support;

use std::{
    net::{IpAddr, Ipv4Addr, Ipv6Addr},
    time::Duration,
};
use ts3_crypto::LocalIdentity;
use ts3_session::{
    flatten_channels, is_channel_file_path, is_previewable_image_name, matches_transfer_peer,
    ControlStatus, DisconnectOutcome, LivenessProbeResult, OpusCodec, OwnPresence, ServerConfig,
    ServerImage, SessionEvent, TextSendOutcome, TextTarget, Ts3Channel, Ts3SessionClient,
};
#[test]
fn channel_tree_flattening_and_file_validation() {
    let channels = vec![
        Ts3Channel {
            id: 2,
            parent_id: 0,
            order_after_id: 1,
            name: "Second".into(),
            client_count: 0,
            has_password: false,
            is_default: false,
            topic: None,
            max_clients: None,
            unlimited_clients: None,
            icon: None,
            needed_talk_power: 0,
        },
        Ts3Channel {
            id: 1,
            parent_id: 0,
            order_after_id: 0,
            name: "First".into(),
            client_count: 0,
            has_password: false,
            is_default: true,
            topic: None,
            max_clients: None,
            unlimited_clients: None,
            icon: None,
            needed_talk_power: 0,
        },
        Ts3Channel {
            id: 3,
            parent_id: 1,
            order_after_id: 0,
            name: "Child".into(),
            client_count: 0,
            has_password: false,
            is_default: false,
            topic: None,
            max_clients: None,
            unlimited_clients: None,
            icon: None,
            needed_talk_power: 0,
        },
    ];
    let rows = flatten_channels(&channels);
    assert_eq!(rows.len(), 3);
    assert_eq!((rows[0].channel.id, rows[0].depth), (1, 0));
    assert_eq!((rows[1].channel.id, rows[1].depth), (3, 1));
    assert_eq!((rows[2].channel.id, rows[2].depth), (2, 0));

    assert!(is_channel_file_path("/", true));
    assert!(!is_channel_file_path("/", false));
    assert!(is_channel_file_path("/docs/report.png", false));
    assert!(!is_channel_file_path("/../etc/passwd", false));
    assert!(is_previewable_image_name("photo.WEBP"));
    assert!(!is_previewable_image_name("archive.zip"));

    let peer4 = IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1));
    assert!(matches_transfer_peer(None, peer4));
    assert!(matches_transfer_peer(Some("0.0.0.0"), peer4));
    assert!(matches_transfer_peer(Some("127.0.0.1"), peer4));
    assert!(!matches_transfer_peer(Some("10.0.0.2"), peer4));
    assert!(matches_transfer_peer(Some("::ffff:127.0.0.1"), peer4));

    let peer6 = IpAddr::V6(Ipv6Addr::LOCALHOST);
    assert!(matches_transfer_peer(Some("[::1]"), peer6));
    assert!(matches_transfer_peer(Some("::"), peer6));
    assert!(!matches_transfer_peer(Some("2001:db8::1"), peer6));

    // ServerImage icon & avatar validation
    assert_eq!(
        ServerImage::icon("-1").map(|i| i.remote_path()),
        Some("/icon_4294967295".to_string())
    );
    let uid = "TtRy1MiIkR5fuTdo/FGSvy0+Yrw=";
    let avatar = ServerImage::avatar_from_bytes(uid, b"fake-jpeg").unwrap();
    assert!(avatar.matches_version(b"fake-jpeg"));
    assert!(!avatar.matches_version(b"tampered"));
}

#[tokio::test]
async fn full_session_lifecycle_commands_files_and_bounded_disconnect() {
    let udp_addr = support::start(support::Case::Normal, None).await;
    let id = LocalIdentity::generate(0).unwrap();
    let ini = id.export_ini();

    let (client, mut events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: udp_addr.ip().to_string(),
        port: udp_addr.port(),
        nickname: "SwiftUser".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };

    let snap = client.connect(config, &ini).await.unwrap();
    assert_eq!(snap.own_client_id, Some(10));
    assert_eq!(snap.server_name.as_deref(), Some("Rust Test Server"));
    assert_eq!(snap.channels.len(), 2);
    // ServerQuery bot (client_type=1) must be excluded.
    assert_eq!(snap.participants.len(), 2);
    assert_eq!(snap.current_channel_id(), Some(1));
    assert_eq!(snap.server_groups.len(), 1);

    // Drain initial events quickly so channel stays clean.
    while events.try_recv().is_ok() {}

    // Liveness probe
    assert_eq!(
        client.verify_liveness(Duration::from_secs(2)).await,
        LivenessProbeResult::ServerReplied
    );

    // Query `clientinfo` (verifying key=value-first query response rows!)
    let info = client.client_info(11, Duration::from_secs(2)).await;
    assert_eq!(info.outcome.status, ControlStatus::Accepted);
    let details = info.details.unwrap();
    assert_eq!(details.nickname, "Peer");
    assert_eq!(details.platform.as_deref(), Some("iOS"));
    assert_eq!(details.country.as_deref(), Some("US"));
    assert_eq!(details.talk_power, Some(50));

    // Text message & private UID mismatch rejection
    assert_eq!(
        client
            .send_text_message(TextTarget::Channel, "hi channel", Duration::from_secs(2))
            .await,
        TextSendOutcome::Accepted
    );
    assert!(matches!(
        client
            .send_text_message(
                TextTarget::Private {
                    client_id: 11,
                    expected_uid: Some("WRONG_UID".into()),
                },
                "hi peer",
                Duration::from_secs(2),
            )
            .await,
        TextSendOutcome::NotSent { .. }
    ));

    // Presence update & Opus voice send
    let pres = client
        .update_presence(
            &OwnPresence {
                away: true,
                away_message: "BRB".into(),
                input_muted: true,
                output_muted: false,
            },
            Duration::from_secs(2),
        )
        .await;
    assert_eq!(pres.status, ControlStatus::Accepted);
    assert!(
        client
            .send_voice_frame(OpusCodec::OpusVoice, vec![0x78, 1, 2, 3])
            .await
    );
    assert!(client.send_voice_end_marker(OpusCodec::OpusVoice).await);

    // Channel file listing + TCP download + TCP upload
    let entries = client
        .list_channel_files(1, "/", "", Duration::from_secs(3))
        .await
        .unwrap();
    assert_eq!(entries.len(), 2);
    assert_eq!(entries[0].name, "notes.txt");
    assert!(!entries[0].directory);
    assert!(entries[1].directory);

    let downloaded = client
        .download_channel_file(1, "/notes.txt", "", 1024, Duration::from_secs(3))
        .await
        .unwrap();
    assert_eq!(downloaded, b"hello-from-ts3-file");

    client
        .upload_channel_file(
            1,
            "/up.bin",
            "",
            b"upload-payload-123",
            false,
            Duration::from_secs(3),
        )
        .await
        .unwrap();

    // Bounded server-confirmed disconnect
    let outcome = client
        .disconnect_bounded(Duration::from_secs(2), Some("bye"))
        .await;
    assert_eq!(outcome, DisconnectOutcome::ServerConfirmed);
    assert!(!client.is_connected().await);
    assert_eq!(
        client
            .disconnect_bounded(Duration::from_secs(1), None)
            .await,
        DisconnectOutcome::NoActiveSession
    );

    // Confirm final disconnected status event was delivered.
    let mut saw_disconnected = false;
    while let Ok(ev) = events.try_recv() {
        if let SessionEvent::StatusChanged(s) = ev {
            if s.phase == ts3_session::ConnectionPhase::Disconnected {
                saw_disconnected = true;
            }
        }
    }
    assert!(saw_disconnected);
}
