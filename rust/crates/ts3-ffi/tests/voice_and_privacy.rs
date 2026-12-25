#[path = "../../ts3-session/tests/support/mod.rs"]
mod support;
use std::sync::Arc;
use std::time::Duration;
use support::{start, Case};

use ts3_ffi::{
    client::{FfiSessionListener, FfiTs3Client},
    identity::{generate_identity, improve_identity_security},
    types::{
        FfiConnectionStatus, FfiOpusCodec, FfiPokeEvent, FfiServerConfig, FfiSessionSnapshot,
        FfiTextMessageEvent, FfiVoiceFrame,
    },
};

#[derive(Default)]
struct VoiceListener(Option<tokio::sync::mpsc::UnboundedSender<FfiVoiceFrame>>);

impl FfiSessionListener for VoiceListener {
    fn on_status_changed(&self, _status: FfiConnectionStatus) {}
    fn on_snapshot_changed(&self, _snapshot: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, frame: FfiVoiceFrame) {
        if let Some(tx) = &self.0 {
            tx.send(frame).unwrap();
        }
    }
    fn on_text_message(&self, _event: FfiTextMessageEvent) {}
    fn on_poke(&self, _event: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _target_channel_id: i32) {}
    fn on_voice_packet_read_failure(&self, _reason: String) {}
}

#[tokio::test]
async fn legacy_bundle_reaches_ffi_in_order_and_counts_as_one_datagram() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let client = connect_voice(
        start(Case::LegacyBundle, None).await,
        VoiceListener(Some(tx)),
    )
    .await;
    client.send_voice_frame(FfiOpusCodec::OpusVoice, vec![0x48, 1, 2]);
    for (sequence, data) in [
        (u16::MAX, vec![0x48, 1, 2]),
        (0, vec![0x48, 3, 4]),
        (1, vec![0x48, 5, 6]),
        (2, vec![]),
    ] {
        let frame = tokio::time::timeout(Duration::from_secs(2), rx.recv())
            .await
            .unwrap()
            .unwrap();
        assert_eq!((frame.client_id, frame.packet_id), (11, sequence));
        assert_eq!(frame.codec, FfiOpusCodec::OpusVoice);
        assert!(!frame.is_whisper);
        assert_eq!(frame.encoded_data, data);
    }
    let stats = client.transport_diagnostics();
    assert_eq!(stats.voice_packets_received, 2); // Bundle and end marker.
    assert_eq!(stats.voice_read_failures, 0);
    client.close().await;
}

async fn connect_voice(
    udp_addr: std::net::SocketAddr,
    listener: VoiceListener,
) -> Arc<FfiTs3Client> {
    let client = FfiTs3Client::new(Arc::new(listener));
    let cfg = FfiServerConfig {
        host: udp_addr.ip().to_string(),
        port: udp_addr.port(),
        nickname: "Review".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    client
        .connect(cfg, generate_identity(0).unwrap())
        .await
        .unwrap();
    client
}

#[tokio::test]
async fn ffi_burst_order() {
    let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
    let udp_addr = start(Case::Voice, Some(tx)).await;
    let client = connect_voice(udp_addr, VoiceListener::default()).await;
    let mut submitted = vec![];
    for i in 0..32u8 {
        client.send_voice_frame(FfiOpusCodec::OpusVoice, vec![i, 17, 34]);
        client.send_voice_end_marker(FfiOpusCodec::OpusVoice);
        submitted.extend([Some(i), None]);
        if i % 8 == 7 {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    }
    let mut received = vec![];
    for _ in 0..submitted.len() {
        received.push(
            tokio::time::timeout(Duration::from_secs(1), rx.recv())
                .await
                .unwrap()
                .unwrap(),
        );
    }
    received.sort_by_key(|(pid, _)| *pid);
    let wrong = received
        .iter()
        .zip(submitted.iter())
        .filter(|((_, actual), expected)| actual != *expected)
        .count();
    client.close().await;
    assert_eq!(
        client.try_send_voice_end_marker(FfiOpusCodec::OpusVoice),
        ts3_ffi::types::FfiVoiceSubmission::Closed
    );
    assert_eq!(wrong, 0);
}

#[test]
fn ffi_redaction() {
    let cfg = FfiServerConfig {
        host: "localhost".into(),
        port: 9987,
        nickname: "Review".into(),
        password: "SYNTHETIC_PASSWORD".into(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let patched = improve_identity_security(generate_identity(0).unwrap(), 1, None).unwrap();
    let identity_visible = format!("{patched:?}").contains("identity=");
    let password_visible = format!("{cfg:?}").contains("SYNTHETIC_PASSWORD");
    assert!(!identity_visible && !password_visible);
}

#[test]
fn credentials_are_redacted_across_ffi_session_and_wire_types() {
    use ts3_ffi::types::{FfiCreateChannelRequest, FfiMoveClientRequest};
    use ts3_session::{CreateChannelRequest, MoveClientRequest};
    use ts3_wire::{HandshakeConfig, OutgoingCommand, ParsedCommand, WireError};
    let sensitive = "example-sensitive-value";
    let create = FfiCreateChannelRequest {
        name: "Room".into(),
        parent_channel_id: 0,
        password: sensitive.into(),
        topic: String::new(),
        needed_talk_power: 0,
    };
    let move_client = FfiMoveClientRequest {
        client_id: 7,
        expected_uid: Some(sensitive.into()),
        target_channel_id: 2,
        channel_password: sensitive.into(),
    };
    let mut handshake = HandshakeConfig::new(([127, 0, 0, 1], 9987).into(), "Client");
    handshake.server_password = sensitive.into();
    handshake.default_channel_password = sensitive.into();
    let outgoing = OutgoingCommand::new("clientmove").param("cpw", sensitive);
    let incoming = ParsedCommand::parse(&format!("notifystartupload ftkey={sensitive}")).unwrap();
    let rejection = WireError::ServerRejected {
        error_id: 1,
        message: sensitive.into(),
        extra_message: Some(sensitive.into()),
        retry_after_seconds: Some(60),
    };
    let visible=format!("{create:?} {move_client:?} {handshake:?} {outgoing:?} {incoming:?} {rejection:?} {:?} {:?}",
        CreateChannelRequest::from(create.clone()),MoveClientRequest::from(move_client.clone()));
    assert!(!visible.contains(sensitive));
    assert!(!visible.contains(&handshake.remote_addr.to_string()));
}

#[test]
fn voice_debug_omits_audio_bytes_across_wire_session_and_ffi() {
    use ts3_session::{OpusCodec, SessionEvent, VoiceFrame};
    use ts3_wire::{IncomingVoicePacket, TransportEvent, VoiceCodec};
    let audio = vec![120, 203, 189, 147, 239];
    let wire = TransportEvent::Voice(IncomingVoicePacket {
        packet_id: 9,
        client_id: 11,
        codec: VoiceCodec::OpusVoice,
        codec_data: audio.clone(),
        is_whisper: true,
    });
    let frame = VoiceFrame {
        packet_id: 9,
        client_id: 11,
        codec: OpusCodec::OpusVoice,
        encoded_data: audio.clone(),
        is_whisper: true,
    };
    let ffi = FfiVoiceFrame::from(frame.clone());
    let event = SessionEvent::VoiceFrame(frame);
    for rendered in [
        format!("{wire:?}"),
        format!("{event:?}"),
        format!("{ffi:?}"),
    ] {
        assert!(!rendered.contains(&format!("{audio:?}")));
        assert!(rendered.contains("encoded_len: 5"));
    }
}
