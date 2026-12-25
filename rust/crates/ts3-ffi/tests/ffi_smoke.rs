use std::sync::Arc;

use ts3_ffi::{
    client::{FfiSessionListener, FfiTs3Client},
    identity::{
        flatten_channel_tree, generate_identity, hash_ts3_password, improve_identity_security,
        inspect_identity, normalize_desktop_identity_ini,
    },
    types::{
        FfiChannel, FfiConnectionStatus, FfiDesktopIniError, FfiDisconnectOutcome, FfiError,
        FfiPokeEvent, FfiServerConfig, FfiSessionSnapshot, FfiTextMessageEvent, FfiVoiceFrame,
    },
};

struct NoopListener;

impl FfiSessionListener for NoopListener {
    fn on_status_changed(&self, _status: FfiConnectionStatus) {}
    fn on_snapshot_changed(&self, _snapshot: FfiSessionSnapshot) {}
    fn on_voice_frame(&self, _frame: FfiVoiceFrame) {}
    fn on_text_message(&self, _event: FfiTextMessageEvent) {}
    fn on_poke(&self, _event: FfiPokeEvent) {}
    fn on_own_channel_moved(&self, _target_channel_id: i32) {}
    fn on_voice_packet_read_failure(&self, _reason: String) {}
}

#[test]
fn ffi_identity_and_validation_surface() {
    let ini = generate_identity(8).unwrap();
    let summary = inspect_identity(ini.clone()).unwrap();
    assert!(summary.security_level >= 8);

    let improved = improve_identity_security(ini.clone(), 9, None).unwrap();
    assert!(improved.reached_target);
    assert_eq!(improved.summary.uid, summary.uid);

    let normalized = normalize_desktop_identity_ini(ini.into_bytes()).unwrap();
    assert!(normalized.starts_with("[Identity]\r\nidentity=\""));

    let backup_err =
        normalize_desktop_identity_ini(b"TS3M-ID-BACKUP\0\0data".to_vec()).unwrap_err();
    assert!(matches!(
        backup_err,
        FfiError::InvalidIdentity {
            desktop_error: Some(FfiDesktopIniError::BackupFileSelected)
        }
    ));

    assert_eq!(
        hash_ts3_password("s3cr3t-P@ss!中文".into()),
        "hDYlAP+ZyheX4XZ3YANsgoYZuos="
    );

    let rows = flatten_channel_tree(vec![FfiChannel {
        id: 1,
        parent_id: 0,
        order_after_id: 0,
        name: "Default".into(),
        client_count: 0,
        has_password: false,
        is_default: true,
        topic: None,
        max_clients: None,
        unlimited_clients: None,
        icon: None,
        needed_talk_power: 0,
    }]);
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].depth, 0);
}

#[tokio::test]
async fn ffi_client_rejects_invalid_config_and_reports_no_active_session() {
    let client = FfiTs3Client::new(Arc::new(NoopListener));
    assert!(!client.is_connected().await);
    assert_eq!(
        client.disconnect_bounded(500, None).await,
        FfiDisconnectOutcome::NoActiveSession
    );

    let ini = generate_identity(0).unwrap();
    let err = client
        .connect(
            FfiServerConfig {
                host: "".into(),
                port: 9987,
                nickname: "ab".into(),
                password: String::new(),
                default_channel_id: None,
                channel_password: String::new(),
            },
            ini,
        )
        .await
        .unwrap_err();
    assert!(matches!(err, FfiError::ConnectionFailed { .. }));
    client.close().await;
}
