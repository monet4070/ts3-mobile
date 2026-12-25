mod support;

use std::time::Duration;
use support::{start, Case};
use tokio::time::timeout;
use ts3_crypto::LocalIdentity;
use ts3_session::{
    LivenessProbeResult, OpusCodec, ServerConfig, SessionEvent, Ts3SessionClient, VoiceFrame,
    VoicePacketReadFailureReason, VoiceSubmission,
};

async fn receive(case: Case) -> (Ts3SessionClient, Vec<VoiceFrame>, Vec<u64>) {
    let addr = start(case, None).await;
    let (client, mut events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "VoiceRegression".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    client
        .connect(config, &LocalIdentity::generate(0).unwrap().export_ini())
        .await
        .unwrap();
    assert_eq!(
        client.try_send_voice_frame(OpusCodec::OpusVoice, vec![0x78, 1, 2]),
        VoiceSubmission::Queued
    );
    let mut frames = Vec::new();
    let mut failures = Vec::new();
    timeout(Duration::from_secs(3), async {
        loop {
            match events.recv().await.expect("session ended before marker") {
                SessionEvent::VoiceFrame(frame) => {
                    let end = frame.encoded_data.is_empty();
                    frames.push(frame);
                    if end {
                        break;
                    }
                }
                SessionEvent::VoicePacketReadFailure { reason } => {
                    failures.push(
                        VoicePacketReadFailureReason::from_wire_reason(&reason).diagnostic_code(),
                    );
                }
                _ => {}
            }
        }
    })
    .await
    .expect("missing voice marker");
    assert_eq!(
        client.verify_liveness(Duration::from_secs(2)).await,
        LivenessProbeResult::ServerReplied
    );
    (client, frames, failures)
}

#[tokio::test]
async fn complete_large_bundles_survive_plain_and_encrypted_udp_including_wrap_and_trailer() {
    let (client, frames, failures) = receive(Case::VoiceBoundaries).await;
    assert!(failures.is_empty(), "unexpected failure codes {failures:?}");
    assert_eq!(frames.len(), 15);
    for group in frames[..14].chunks_exact(7) {
        for (segments, width) in [(&group[..3], 176), (&group[3..], 1276)] {
            for (offset, frame) in segments.iter().enumerate() {
                assert_eq!(frame.client_id, 11);
                assert_eq!(frame.packet_id, 65534u16.wrapping_add(offset as u16));
                assert_eq!(frame.encoded_data.len(), width);
                assert_eq!(frame.encoded_data[0], 0x78);
                assert!(frame.encoded_data[1..]
                    .iter()
                    .all(|&b| b == offset as u8 + 1));
            }
        }
    }
    assert_eq!(frames[14].packet_id, 2);
    let stats = client.transport_diagnostics();
    assert_eq!(
        (stats.voice_packets_received, stats.voice_read_failures),
        (5, 0)
    );
    client.close().await;
}

#[tokio::test]
async fn duplicate_bundle_is_not_expanded_twice_and_plain_reordering_survives() {
    let (client, frames, failures) = receive(Case::VoiceCopies).await;
    assert!(failures.is_empty());
    let ids: Vec<_> = frames.iter().map(|frame| frame.packet_id).collect();
    assert_eq!(ids, [65535, 0, 1, 3, 2, 4]);
    assert_eq!(frames[3].encoded_data, [0x78, 3, 4]);
    assert_eq!(frames[4].encoded_data, [0x78, 1, 2]);
    let stats = client.transport_diagnostics();
    assert_eq!(
        (stats.voice_packets_received, stats.voice_read_failures),
        (7, 0)
    );
    client.close().await;
}

#[tokio::test]
async fn malformed_or_clipped_packets_do_not_reach_audio_or_disrupt_later_commands() {
    let (client, frames, failures) = receive(Case::VoiceFailures).await;
    assert_eq!(failures, [5, 1, 3, 3, 3, 3, 3, 4]);
    assert_eq!(frames.len(), 2);
    assert_eq!(frames[0].packet_id, 9);
    assert_eq!(frames[0].encoded_data, [0x78, 1, 2]);
    assert_eq!(frames[1].packet_id, 10);
    let stats = client.transport_diagnostics();
    // Unsupported codec is a session rejection after successful wire decoding.
    assert_eq!(
        (stats.voice_packets_received, stats.voice_read_failures),
        (3, 7)
    );
    client.close().await;
}
