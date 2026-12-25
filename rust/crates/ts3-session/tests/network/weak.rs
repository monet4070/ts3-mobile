use super::{start, Case, Peer, Relay, Route, SILENCE};
use std::time::Duration;
use tokio::time::timeout;
use ts3_crypto::LocalIdentity;
use ts3_wire::{HandshakeConfig, TransportEvent, WireTransport};

async fn check_impaired_downlink(blocks: usize) {
    let relay = Relay::start(start(Case::Echo, None).await.port()).await;
    let mut peer = Peer::login(relay.port, "WeakLink").await;
    relay.change(Route::ImpairedDownlink).await;
    for block in 0..blocks {
        for _ in 0..16 {
            peer.submit(SILENCE);
        }
        // Preserve the arrival order of distinct packets. Only the playback
        // buffer knows the playout deadline and can decide how long to wait.
        for offset in [1, 2, 3, 4, 5, 9, 10, 11, 12, 13, 14, 16, 15] {
            peer.receive(11, (block * 16 + offset) as u16, SILENCE)
                .await;
        }
        if (block + 1) % 1024 == 0 {
            peer.probe().await;
        }
    }
    peer.submit(&[]);
    peer.receive(11, (blocks * 16 + 1) as u16, &[]).await;
    let traffic = relay.change(Route::Online).await;
    assert_eq!(traffic.lost_voice, blocks * 3);
    assert_eq!(traffic.extra_voice, blocks * 2);
    assert_eq!(traffic.reordered_pairs, blocks);
    let stats = peer.client.transport_diagnostics();
    assert_eq!(stats.voice_read_failures, 0);
    // The transport counts valid datagrams, including copies, before delivery.
    assert_eq!(stats.voice_packets_received, (blocks * 15 + 1) as u64);
    peer.probe().await;
    peer.leave().await;
}

#[tokio::test]
async fn burst_loss_reordering_and_duplicates_preserve_distinct_voice() {
    check_impaired_downlink(4).await;
}

#[tokio::test]
#[ignore = "accelerated 131072-frame impaired UDP soak across two sequence wraps"]
async fn accelerated_impaired_voice_soak() {
    check_impaired_downlink(8192).await;
}

#[tokio::test]
async fn speech_continues_after_outage_and_port_change_without_resending_old_frames() {
    let relay = Relay::start(start(Case::Echo, None).await.port()).await;
    let mut peer = Peer::login(relay.port, "Speaking").await;
    peer.submit(SILENCE);
    peer.receive(11, 1, SILENCE).await;
    relay.change(Route::Offline).await;
    for _ in 0..10 {
        peer.submit(SILENCE);
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    // The relay, rather than a timer, confirms every lost packet before rebinding.
    timeout(Duration::from_secs(2), async {
        let mut lost = 0;
        while lost < 10 {
            lost += relay.change(Route::Offline).await.lost_voice;
            tokio::task::yield_now().await;
        }
        assert_eq!(lost, 10);
    })
    .await
    .expect("voice did not reach the disconnected relay");
    relay.change(Route::NewPort).await;
    for id in 12..=16 {
        peer.submit(SILENCE);
        peer.receive(11, id, SILENCE).await;
    }
    peer.submit(&[]);
    peer.receive(11, 17, &[]).await;
    peer.probe().await;
    assert_eq!(relay.change(Route::Online).await.port_changes, 1);
    let stats = peer.client.transport_diagnostics();
    assert_eq!(
        (stats.voice_packets_sent, stats.voice_packets_received),
        (17, 7)
    );
    assert_eq!(stats.voice_read_failures, 0);
    peer.leave().await;
}

#[tokio::test]
async fn repeated_old_pongs_cannot_keep_a_dead_path_alive() {
    let relay = Relay::start(start(Case::Normal, None).await.port()).await;
    relay.change(Route::RepeatFirstPong).await;
    let mut config = HandshakeConfig::new(([127, 0, 0, 1], relay.port).into(), "StalePong");
    config.watchdog_timeout = Duration::from_millis(1800);
    let (wire, _, mut events) =
        WireTransport::connect(config, &LocalIdentity::generate(0).unwrap())
            .await
            .unwrap();
    let reason = timeout(Duration::from_secs(5), async {
        while let Some(event) = events.recv().await {
            if let TransportEvent::TransportClosed { reason } = event {
                return reason;
            }
        }
        panic!("missing watchdog event");
    })
    .await
    .expect("a repeated PONG kept the transport alive");
    assert_eq!(reason, "watchdog_timeout");
    assert!(relay.change(Route::Online).await.stale_pongs > 0);
    assert!(wire.diagnostics().rtt_ms.is_some());
    assert!(!wire.is_connected());
    wire.close().await;
}
