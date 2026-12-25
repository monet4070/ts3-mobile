#[path = "../../ts3-session/tests/support/mod.rs"]
mod support;

use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};
use std::time::Duration;
use support::{start, Case};

use ts3_ffi::{
    client::{FfiSessionListener, FfiTransferProgressObserver, FfiTs3Client},
    identity::{
        generate_identity, generate_identity_async, improve_identity_security_async,
        inspect_identity,
    },
    types::{
        FfiConnectionStatus, FfiDisconnectOutcome, FfiKickClientRequest, FfiKickScope,
        FfiMoveClientRequest, FfiOwnPresence, FfiParticipant, FfiPokeEvent, FfiServerConfig,
        FfiServerImage, FfiSessionSnapshot, FfiTalkerGrantRequest, FfiTextMessageEvent,
        FfiTextTarget, FfiVoiceFrame,
    },
};

struct NoopListener;
impl FfiSessionListener for NoopListener {
    fn on_status_changed(&self, _: FfiConnectionStatus) {}
    fn on_snapshot_changed(&self, _: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, _: FfiVoiceFrame) {}
    fn on_text_message(&self, _: FfiTextMessageEvent) {}
    fn on_poke(&self, _: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _: i32) {}
    fn on_voice_packet_read_failure(&self, _: String) {}
}

#[tokio::test]
async fn dropping_ffi_connect_future_cancels_connection_attempt() {
    let udp_addr = start(Case::DelayedLogin, None).await;
    let client = FfiTs3Client::new(Arc::new(NoopListener));
    let cfg = FfiServerConfig {
        host: udp_addr.ip().to_string(),
        port: udp_addr.port(),
        nickname: "CancelMe".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let ini = generate_identity(0).unwrap();

    let cancelled = tokio::time::timeout(Duration::from_millis(15), client.connect(cfg, ini)).await;
    assert!(cancelled.is_err());

    tokio::time::sleep(Duration::from_millis(200)).await;
    let connected = client.is_connected().await;
    client.close().await;
    assert!(!connected);
}

struct RetainCycleListener {
    held_client: Mutex<Option<Arc<FfiTs3Client>>>,
    dropped: Arc<AtomicBool>,
}

impl Drop for RetainCycleListener {
    fn drop(&mut self) {
        self.dropped.store(true, Ordering::Release);
    }
}

impl FfiSessionListener for RetainCycleListener {
    fn on_status_changed(&self, _: FfiConnectionStatus) {}
    fn on_snapshot_changed(&self, _: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, _: FfiVoiceFrame) {}
    fn on_text_message(&self, _: FfiTextMessageEvent) {}
    fn on_poke(&self, _: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _: i32) {}
    fn on_voice_packet_read_failure(&self, _: String) {}
}

#[tokio::test]
async fn close_releases_listener_task_and_breaks_viewmodel_retain_cycle() {
    let dropped = Arc::new(AtomicBool::new(false));
    {
        let listener = Arc::new(RetainCycleListener {
            held_client: Mutex::new(None),
            dropped: dropped.clone(),
        });
        let client = FfiTs3Client::new(listener.clone());
        *listener.held_client.lock().unwrap() = Some(client.clone());
        client.close().await;
        // Release the test's local strong ref inside the listener? No: closing must drop
        // the Rust-owned Arc<dyn FfiSessionListener>, leaving only our local `listener`
        // variable which drops at the end of this scope -> breaks the cycle completely!
    }
    let released = tokio::time::timeout(Duration::from_millis(500), async {
        while !dropped.load(Ordering::Acquire) {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    })
    .await;
    assert!(released.is_ok(), "listener was not released after close()");
}

#[test]
fn ffi_debug_formatting_redacts_pii_and_user_content() {
    let snap = FfiSessionSnapshot {
        channels: vec![],
        participants: vec![FfiParticipant {
            id: 11,
            channel_id: 1,
            nickname: "SECRET_NICK".into(),
            is_talking: false,
            is_input_muted: false,
            is_output_muted: false,
            unique_identifier: "SECRET_UID_12345678901234567".into(),
            is_away: true,
            away_message: "SECRET_AWAY_MSG".into(),
            avatar: Some(FfiServerImage::Avatar {
                encoded_uid: "SECRET_ENCODED_UID".into(),
                version: "0123456789abcdef0123456789abcdef".into(),
            }),
            is_priority_speaker: false,
            talk_power: 0,
            is_talker: false,
            talk_request: false,
            talk_request_message: "SECRET_TALK_REQ".into(),
            server_group_ids: vec![],
            channel_group_id: None,
        }],
        own_client_id: Some(10),
        current_channel_id: Some(1),
        server_name: Some("SECRET_SERVER".into()),
        server_icon: None,
        server_uid: Some("SECRET_SERVER_UID".into()),
        welcome_message: Some("SECRET_WELCOME".into()),
        server_groups: vec![],
        channel_groups: vec![],
    };
    let kick = FfiKickClientRequest {
        client_id: 11,
        expected_uid: Some("SECRET_EXPECTED_UID".into()),
        scope: FfiKickScope::Server,
        reason: "SECRET_KICK_REASON".into(),
    };
    let presence = FfiOwnPresence {
        away: true,
        away_message: "SECRET_PRESENCE_AWAY".into(),
        input_muted: false,
        output_muted: false,
    };
    let target = FfiTextTarget::Private {
        client_id: 11,
        expected_uid: Some("SECRET_EXPECTED_UID".into()),
    };

    let talker = FfiTalkerGrantRequest {
        client_id: 11,
        expected_uid: Some("SECRET_TALKER_UID".into()),
        grant: true,
    };
    let move_req = FfiMoveClientRequest {
        client_id: 11,
        expected_uid: Some("SECRET_MOVE_UID".into()),
        target_channel_id: 2,
        channel_password: "SECRET_MOVE_PASSWORD".into(),
    };
    let dumped = format!("{snap:?} {kick:?} {presence:?} {target:?} {talker:?} {move_req:?}");
    for secret in [
        "SECRET_NICK",
        "SECRET_UID_12345678901234567",
        "SECRET_AWAY_MSG",
        "SECRET_ENCODED_UID",
        "SECRET_KICK_REASON",
        "SECRET_PRESENCE_AWAY",
        "SECRET_EXPECTED_UID",
        "SECRET_TALKER_UID",
        "SECRET_MOVE_UID",
        "SECRET_MOVE_PASSWORD",
        "SECRET_SERVER",
        "SECRET_WELCOME",
    ] {
        assert!(!dumped.contains(secret), "Debug output leaked {secret}");
    }
}

struct BlockingListener {
    entered: Arc<std::sync::Barrier>,
    release: Arc<std::sync::Barrier>,
}

impl FfiSessionListener for BlockingListener {
    fn on_status_changed(&self, _status: FfiConnectionStatus) {
        self.entered.wait();
        self.release.wait();
    }
    fn on_snapshot_changed(&self, _: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, _: FfiVoiceFrame) {}
    fn on_text_message(&self, _: FfiTextMessageEvent) {}
    fn on_poke(&self, _: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _: i32) {}
    fn on_voice_packet_read_failure(&self, _: String) {}
}

#[tokio::test]
async fn blocking_foreign_callbacks_do_not_freeze_shared_tokio_runtime() {
    let entered = Arc::new(std::sync::Barrier::new(3));
    let release = Arc::new(std::sync::Barrier::new(3));

    let c1 = FfiTs3Client::new(Arc::new(BlockingListener {
        entered: entered.clone(),
        release: release.clone(),
    }));
    let c2 = FfiTs3Client::new(Arc::new(BlockingListener {
        entered: entered.clone(),
        release: release.clone(),
    }));
    let c3 = FfiTs3Client::new(Arc::new(NoopListener));

    let bad = FfiServerConfig {
        host: String::new(),
        port: 9987,
        nickname: "Bad".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let _ = c1.connect(bad.clone(), String::new()).await;
    let _ = c2.connect(bad, String::new()).await;

    let e_clone = entered.clone();
    tokio::task::spawn_blocking(move || e_clone.wait())
        .await
        .unwrap();

    let probe = tokio::time::timeout(Duration::from_millis(250), c3.is_connected()).await;

    let r_clone = release.clone();
    tokio::task::spawn_blocking(move || r_clone.wait())
        .await
        .unwrap();

    c1.close().await;
    c2.close().await;
    c3.close().await;
    assert_eq!(probe, Ok(false));
}

#[tokio::test]
async fn a_closed_client_cannot_reconnect_without_a_listener() {
    let server = start(Case::Normal, None).await;
    let client = FfiTs3Client::new(Arc::new(NoopListener));
    client.close().await;
    let config = FfiServerConfig {
        host: server.ip().to_string(),
        port: server.port(),
        nickname: "Closed".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let result = client.connect(config, generate_identity(0).unwrap()).await;
    assert!(result.is_err());
    assert!(!client.is_connected().await);
}

#[tokio::test]
async fn bounded_disconnect_keeps_the_client_reusable() {
    let client = FfiTs3Client::new(Arc::new(NoopListener));
    let identity = generate_identity(0).unwrap();
    for _ in 0..2 {
        let server = start(Case::Normal, None).await;
        let config = FfiServerConfig {
            host: server.ip().to_string(),
            port: server.port(),
            nickname: "Reconnect".into(),
            password: String::new(),
            channel_password: String::new(),
            default_channel_id: None,
        };
        client.connect(config, identity.clone()).await.unwrap();
        assert!(client.is_connected().await);
        assert_eq!(
            client.disconnect_bounded(1000, None).await,
            FfiDisconnectOutcome::ServerConfirmed
        );
        assert!(!client.is_connected().await);
    }
    client.close().await;
}

struct RecordingProgress(Mutex<Vec<(u64, u64)>>);

impl FfiTransferProgressObserver for RecordingProgress {
    fn on_progress(&self, transferred_bytes: u64, total_bytes: u64) {
        self.0
            .lock()
            .unwrap()
            .push((transferred_bytes, total_bytes));
    }
}

#[tokio::test]
async fn async_identity_helpers_work_and_stop_promptly_on_cancel() {
    let material = generate_identity_async(8).await.unwrap();
    let summary = inspect_identity(material.clone()).unwrap();
    assert!(summary.security_level >= 8);

    let improved = improve_identity_security_async(material.clone(), 9, None)
        .await
        .unwrap();
    assert!(improved.reached_target);
    assert_eq!(improved.summary.uid, summary.uid);

    // High target level must respect future cancellation promptly without hanging.
    let started = std::time::Instant::now();
    let timed_out = tokio::time::timeout(
        Duration::from_millis(30),
        improve_identity_security_async(material, 32, None),
    )
    .await;
    assert!(timed_out.is_err());
    assert!(started.elapsed() < Duration::from_millis(250));
}

#[tokio::test]
async fn ffi_sync_diagnostics_and_streaming_file_transfer_report_progress() {
    let server = start(Case::Normal, None).await;
    let client = FfiTs3Client::new(Arc::new(NoopListener));
    assert!(!client.is_transport_connected_sync());
    assert!(!client.transport_diagnostics().connected);

    let cfg = FfiServerConfig {
        host: server.ip().to_string(),
        port: server.port(),
        nickname: "StreamFfi".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    client
        .connect(cfg, generate_identity(0).unwrap())
        .await
        .unwrap();
    assert!(client.is_transport_connected_sync());
    assert!(client.transport_diagnostics().connected);

    let dir = std::env::temp_dir().join(format!(
        "ts3-ffi-stream-{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&dir).unwrap();
    let dl = dir.join("notes.txt");
    let ul = dir.join("up.bin");
    std::fs::write(&ul, b"upload-payload-123").unwrap();

    let dl_obs = Arc::new(RecordingProgress(Mutex::new(Vec::new())));
    client
        .download_channel_file_to_path(
            1,
            "/notes.txt".into(),
            String::new(),
            dl.to_string_lossy().into_owned(),
            1024,
            2000,
            Some(dl_obs.clone()),
        )
        .await
        .unwrap();
    assert_eq!(std::fs::read(&dl).unwrap(), b"hello-from-ts3-file");
    assert_eq!(dl_obs.0.lock().unwrap().last().copied(), Some((19, 19)));

    let ul_obs = Arc::new(RecordingProgress(Mutex::new(Vec::new())));
    client
        .upload_channel_file_from_path(
            1,
            "/up.bin".into(),
            String::new(),
            ul.to_string_lossy().into_owned(),
            false,
            2000,
            Some(ul_obs.clone()),
        )
        .await
        .unwrap();
    assert_eq!(ul_obs.0.lock().unwrap().last().copied(), Some((18, 18)));

    let _ = std::fs::remove_dir_all(&dir);
    client.close().await;
    assert!(!client.is_transport_connected_sync());
}

struct SnapshotAndStatusCollector {
    hold: Arc<std::sync::Barrier>,
    release: Arc<std::sync::Barrier>,
    armed: AtomicBool,
    phases: Mutex<Vec<ts3_ffi::types::FfiConnectionPhase>>,
    latest_channels: Mutex<Option<usize>>,
}

impl FfiSessionListener for SnapshotAndStatusCollector {
    fn on_status_changed(&self, status: FfiConnectionStatus) {
        self.phases.lock().unwrap().push(status.phase);
        if self.armed.swap(false, Ordering::AcqRel) {
            self.hold.wait();
            self.release.wait();
        }
    }
    fn on_snapshot_changed(&self, snapshot: FfiSessionSnapshot) {
        *self.latest_channels.lock().unwrap() = Some(snapshot.channels.len());
    }
    fn on_voice_frame(&self, _: FfiVoiceFrame) {}
    fn on_text_message(&self, _: FfiTextMessageEvent) {}
    fn on_poke(&self, _: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _: i32) {}
    fn on_voice_packet_read_failure(&self, _: String) {}
}

#[tokio::test]
async fn callback_dispatcher_preserves_status_transitions_and_latest_snapshot_under_backpressure() {
    use ts3_ffi::types::FfiConnectionPhase;
    let hold = Arc::new(std::sync::Barrier::new(2));
    let release = Arc::new(std::sync::Barrier::new(2));
    let collector = Arc::new(SnapshotAndStatusCollector {
        hold: hold.clone(),
        release: release.clone(),
        armed: AtomicBool::new(true),
        phases: Mutex::new(Vec::new()),
        latest_channels: Mutex::new(None),
    });
    let server = start(Case::Normal, None).await;
    let client = FfiTs3Client::new(collector.clone());
    let cfg = FfiServerConfig {
        host: server.ip().to_string(),
        port: server.port(),
        nickname: "Backpressure".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let connect_task = tokio::spawn({
        let client = client.clone();
        async move { client.connect(cfg, generate_identity(0).unwrap()).await }
    });
    tokio::task::spawn_blocking(move || hold.wait())
        .await
        .unwrap();
    // Wait until connection finishes while callback thread is still paused on Connecting.
    connect_task.await.unwrap().unwrap();
    let _ = client.disconnect_bounded(1000, None).await;
    tokio::task::spawn_blocking(move || release.wait())
        .await
        .unwrap();

    tokio::time::timeout(Duration::from_secs(1), async {
        loop {
            let done = collector
                .phases
                .lock()
                .unwrap()
                .contains(&FfiConnectionPhase::Disconnected);
            if done {
                break;
            }
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    })
    .await
    .unwrap();

    let phases = collector.phases.lock().unwrap().clone();
    assert!(phases.contains(&FfiConnectionPhase::Connecting));
    assert!(phases.contains(&FfiConnectionPhase::Connected));
    assert!(phases.contains(&FfiConnectionPhase::Disconnected));
    assert_eq!(*collector.latest_channels.lock().unwrap(), Some(2));
    client.close().await;
}

struct BlockingProgressObserver {
    entered: Arc<std::sync::Barrier>,
    release: Arc<std::sync::Barrier>,
    armed: AtomicBool,
}

impl FfiTransferProgressObserver for BlockingProgressObserver {
    fn on_progress(&self, _: u64, _: u64) {
        if self.armed.swap(false, Ordering::AcqRel) {
            self.entered.wait();
            self.release.wait();
        }
    }
}

#[tokio::test]
async fn blocking_progress_observers_do_not_freeze_shared_tokio_runtime() {
    let entered = Arc::new(std::sync::Barrier::new(3));
    let release = Arc::new(std::sync::Barrier::new(3));
    let mut servers = Vec::new();
    for _ in 0..3 {
        servers.push(start(Case::Normal, None).await);
    }
    let clients: Vec<Arc<FfiTs3Client>> = (0..3)
        .map(|_| FfiTs3Client::new(Arc::new(NoopListener)))
        .collect();
    for (client, server) in clients.iter().zip(servers.iter()) {
        let cfg = FfiServerConfig {
            host: server.ip().to_string(),
            port: server.port(),
            nickname: "Progress".into(),
            password: String::new(),
            default_channel_id: None,
            channel_password: String::new(),
        };
        client
            .connect(cfg, generate_identity(0).unwrap())
            .await
            .unwrap();
    }
    let dir = std::env::temp_dir().join(format!(
        "ts3-ffi-progress-{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&dir).unwrap();
    let mut downloads = Vec::new();
    for (index, client) in clients.iter().take(2).enumerate() {
        let observer = Arc::new(BlockingProgressObserver {
            entered: entered.clone(),
            release: release.clone(),
            armed: AtomicBool::new(true),
        });
        let client = Arc::clone(client);
        let destination = dir.join(format!("dl-{index}.bin"));
        let destination_text = destination.to_string_lossy().into_owned();
        downloads.push(tokio::spawn(async move {
            client
                .download_channel_file_to_path(
                    1,
                    "/notes.txt".into(),
                    String::new(),
                    destination_text,
                    1024,
                    2000,
                    Some(observer),
                )
                .await
        }));
    }
    let entered_wait = entered.clone();
    tokio::task::spawn_blocking(move || entered_wait.wait())
        .await
        .unwrap();
    let probe = tokio::time::timeout(Duration::from_millis(250), clients[2].is_connected()).await;
    let release_wait = release.clone();
    tokio::task::spawn_blocking(move || release_wait.wait())
        .await
        .unwrap();
    for download in downloads {
        download.await.unwrap().unwrap();
    }
    let _ = std::fs::remove_dir_all(&dir);
    for client in clients {
        client.close().await;
    }
    assert_eq!(probe, Ok(true));
}

struct DropFlagListener(Arc<AtomicBool>);

impl Drop for DropFlagListener {
    fn drop(&mut self) {
        self.0.store(true, Ordering::Release);
    }
}

impl FfiSessionListener for DropFlagListener {
    fn on_status_changed(&self, _: FfiConnectionStatus) {}
    fn on_snapshot_changed(&self, _: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, _: FfiVoiceFrame) {}
    fn on_text_message(&self, _: FfiTextMessageEvent) {}
    fn on_poke(&self, _: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _: i32) {}
    fn on_voice_packet_read_failure(&self, _: String) {}
}

#[tokio::test]
async fn dropping_ffi_client_releases_listener_and_stops_transport() {
    let dropped = Arc::new(AtomicBool::new(false));
    let server = start(Case::Normal, None).await;
    let client = FfiTs3Client::new(Arc::new(DropFlagListener(dropped.clone())));
    let cfg = FfiServerConfig {
        host: server.ip().to_string(),
        port: server.port(),
        nickname: "Drop".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    client
        .connect(cfg, generate_identity(0).unwrap())
        .await
        .unwrap();
    assert!(client.is_transport_connected_sync());
    drop(client);
    let released = tokio::time::timeout(Duration::from_millis(500), async {
        while !dropped.load(Ordering::Acquire) {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    })
    .await;
    assert!(
        released.is_ok(),
        "listener was not released on FfiTs3Client Drop"
    );
}
