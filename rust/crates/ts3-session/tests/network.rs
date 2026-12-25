#[path = "network/peer.rs"]
mod peer;
#[path = "network/relay.rs"]
mod relay;
mod support;
#[path = "network/weak.rs"]
mod weak;
use peer::{Peer, SILENCE, WAIT};
use relay::{Relay, Route};
use std::time::Duration;
use support::{start, Case};
use tokio::time::{interval, timeout, Instant, MissedTickBehavior};
use ts3_session::{SessionEvent, TextSendOutcome, TextTarget};

async fn confirm_private_message(from: &Peer, to: &mut Peer) {
    let target = TextTarget::Private {
        client_id: to.id,
        expected_uid: Some(to.uid.clone()),
    };
    const MESSAGE: &str = "loopback check";
    assert_eq!(
        from.client.send_text_message(target, MESSAGE, WAIT).await,
        TextSendOutcome::Accepted
    );
    timeout(WAIT, async {
        while let Some(ev) = to.events.recv().await {
            if let SessionEvent::TextMessage(msg) = ev {
                assert_eq!(msg.invoker_id, from.id);
                assert_eq!(msg.target_mode, 1);
                assert!(msg.invoker_uid == from.uid && msg.message == MESSAGE);
                return;
            }
        }
        panic!("event stream closed before private message");
    })
    .await
    .expect("no private delivery");
}

async fn duplex(a: &mut Peer, b: &mut Peer, frames: u32) {
    let (a_id, b_id) = (a.id, b.id);
    let mut timer = interval(Duration::from_millis(20));
    timer.set_missed_tick_behavior(MissedTickBehavior::Delay);
    let start = Instant::now();
    for index in 0..=frames {
        timer.tick().await;
        let payload = if index == frames { &[] } else { SILENCE };
        a.submit(payload);
        b.submit(payload);
        let packet_id = (index + 1) as u16;
        tokio::join!(
            a.receive(b_id, packet_id, payload),
            b.receive(a_id, packet_id, payload)
        );
    }
    eprintln!(
        "duplex verified per direction: {frames} frames and one marker, elapsed {:.2}s",
        start.elapsed().as_secs_f32()
    );
}

#[tokio::test]
#[ignore = "requires an isolated, disposable IPv4 loopback server"]
async fn local_server_duplex() {
    let port: u16 = std::env::var("TS3_LOOPBACK_PORT").unwrap().parse().unwrap();
    let seconds: u32 = std::env::var("TS3_SOAK_SECONDS").map_or(10, |s| s.parse().unwrap());
    assert!((1..=3600).contains(&seconds));
    let mut a = Peer::login(port, "AlphaOne").await;
    let mut b = Peer::login(port, "AlphaTwo").await;
    a.probe().await;
    b.probe().await;
    a.check_peer(&b).await;
    b.check_peer(&a).await;
    confirm_private_message(&a, &mut b).await;
    duplex(&mut a, &mut b, 50 * seconds).await;
    a.probe().await;
    b.probe().await;
    a.check_peer(&b).await;
    b.check_peer(&a).await;
    a.leave().await;
    b.leave().await;
}

async fn lose_command_and_rebind(relay: &Relay, peer: &Peer, budget: Duration) {
    relay.change(Route::LoseNextCommand).await;
    peer.probe().await;
    let recovery = relay.change(Route::Offline).await;
    assert_eq!((recovery.lost_commands, recovery.retried_commands), (1, 1));

    let start = Instant::now();
    let (result, outage) = tokio::join!(peer.client.verify_liveness(budget), async {
        tokio::time::sleep(Duration::from_millis(650)).await;
        relay.change(Route::NewPort).await
    });
    let resumed = relay.change(Route::Online).await;
    eprintln!(
        "port migration {result:?} after {:.2}s, discarded {} old-path datagrams",
        start.elapsed().as_secs_f32(),
        resumed.abandoned_replies
    );
    assert_eq!(result, ts3_session::LivenessProbeResult::ServerReplied);
    assert_eq!(
        peer.client.current_snapshot().await.own_client_id,
        Some(peer.id)
    );
    assert!(outage.lost_commands > 0);
    assert_eq!((resumed.port_changes, resumed.retried_commands), (1, 1));
}

#[tokio::test]
async fn relay_drops_speech_retries_commands_and_changes_port() {
    let relay = Relay::start(start(Case::Echo, None).await.port()).await;
    relay.change(Route::LoseNextCommand).await;
    let mut peer = Peer::login(relay.port, "RelayTest").await;
    let login = relay.change(Route::Online).await;
    assert_eq!((login.lost_commands, login.retried_commands), (1, 1));
    relay.change(Route::LoseEveryTenthVoice).await;
    for id in 1..=31 {
        peer.submit(SILENCE);
        if id % 10 != 0 {
            peer.receive(11, id, SILENCE).await;
        }
    }
    assert_eq!(relay.change(Route::Online).await.lost_voice, 3);
    lose_command_and_rebind(&relay, &peer, WAIT).await;
    peer.submit(SILENCE);
    peer.receive(11, 32, SILENCE).await;
    peer.submit(&[]);
    peer.receive(11, 33, &[]).await;
    peer.leave().await;
}

#[tokio::test]
async fn watchdog_ends_an_unreachable_transport() {
    use ts3_crypto::LocalIdentity;
    use ts3_wire::{HandshakeConfig, TransportEvent, WireTransport};
    let relay = Relay::start(start(Case::Normal, None).await.port()).await;
    let mut config = HandshakeConfig::new(([127, 0, 0, 1], relay.port).into(), "OfflineTest");
    config.watchdog_timeout = Duration::from_millis(1800);
    let (wire, _, mut events) =
        WireTransport::connect(config, &LocalIdentity::generate(0).unwrap())
            .await
            .unwrap();
    // Stay online beyond the timeout via the one-second keepalive, then cut both directions.
    tokio::time::sleep(Duration::from_millis(2100)).await;
    assert!(wire.is_connected());
    relay.change(Route::Offline).await;
    timeout(WAIT, async {
        while let Some(event) = events.recv().await {
            if let TransportEvent::TransportClosed { reason } = event {
                assert_eq!(reason, "watchdog_timeout");
                assert!(!wire.is_connected());
                return;
            }
        }
        panic!("missing watchdog event");
    })
    .await
    .unwrap();
    wire.close().await;
}

#[tokio::test]
#[ignore = "accelerated 16-bit rollover soak with a local UDP peer"]
async fn accelerated_voice_rollover() {
    let mut peer = Peer::login(start(Case::Echo, None).await.port(), "Rollover").await;
    for id in 1..=65_600 {
        peer.submit(SILENCE);
        peer.receive(11, id as u16, SILENCE).await;
    }
    peer.submit(&[]);
    peer.receive(11, 65, &[]).await;
    peer.probe().await;
    peer.leave().await;
}

#[tokio::test]
#[ignore = "requires an isolated, disposable IPv4 loopback server"]
async fn local_server_handoff() {
    // This is an observation window for the test. Production uses the caller's deadline.
    let budget_ms: u64 =
        std::env::var("TS3_HANDOFF_PROBE_MS").map_or(14_000, |s| s.parse().unwrap());
    assert!((1..=14_000).contains(&budget_ms));
    let port: u16 = std::env::var("TS3_LOOPBACK_PORT").unwrap().parse().unwrap();
    let relay = Relay::start(port).await;
    relay.change(Route::LoseNextCommand).await;
    let mut a = Peer::login(relay.port, "RelayOne").await;
    let initial = relay.change(Route::Online).await;
    assert_eq!((initial.lost_commands, initial.retried_commands), (1, 1));
    let mut b = Peer::login(port, "RelayTwo").await;
    let (a_id, b_id) = (a.id, b.id);
    a.probe().await;
    b.probe().await;
    a.check_peer(&b).await;
    b.check_peer(&a).await;

    relay.change(Route::LoseEveryTenthVoice).await;
    let mut clock = interval(Duration::from_millis(20));
    clock.set_missed_tick_behavior(MissedTickBehavior::Delay);
    for id in 1..=151 {
        if id == 101 {
            assert_eq!(relay.change(Route::Online).await.lost_voice, 10);
            lose_command_and_rebind(&relay, &a, Duration::from_millis(budget_ms)).await;
            clock.reset();
        }
        clock.tick().await;
        let payload = if id == 151 { &[] } else { SILENCE };
        a.submit(payload);
        b.submit(payload);
        a.receive(b_id, id, payload).await;
        if id > 100 || id % 10 != 0 {
            b.receive(a_id, id, payload).await;
        }
    }
    a.check_peer(&b).await;
    b.check_peer(&a).await;
    confirm_private_message(&a, &mut b).await;
    a.leave().await;
    b.leave().await;
}
