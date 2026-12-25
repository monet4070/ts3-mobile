mod support;

use std::time::Duration;
use support::{start, Case};
use ts3_crypto::LocalIdentity;
use ts3_session::{
    ConnectionFailureCategory, ConnectionPhase, ConnectionStatus, ServerConfig, Ts3SessionClient,
};

async fn rejected(code: i32) -> ConnectionStatus {
    let addr = start(Case::LoginRejection(code), None).await;
    let (client, _events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "HandshakeTest".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let identity = LocalIdentity::generate(0).unwrap().export_ini();
    let status = tokio::time::timeout(Duration::from_secs(2), client.connect(config, &identity))
        .await
        .unwrap()
        .expect_err("unexpected login");
    assert_eq!(status.phase, ConnectionPhase::Error);
    assert!(!status.retryable);
    assert!(!client.is_connected().await);
    assert!(!status
        .detail
        .as_deref()
        .unwrap()
        .contains("synthetic-rejection"));
    status
}

#[tokio::test]
async fn a_ban_does_not_suggest_improving_identity_security() {
    let status = rejected(3329).await;
    assert_eq!(status.category, ConnectionFailureCategory::Banned);
    assert_eq!(status.server_error_code, Some(3329));
    let detail = status.detail.unwrap();
    assert!(detail.contains("3329") && detail.contains("banned"));
}

#[tokio::test]
async fn identity_validation_clone_password_full_and_version_have_distinct_categories() {
    assert_eq!(
        rejected(519).await.category,
        ConnectionFailureCategory::InsufficientIdentitySecurityLevel
    );
    assert_eq!(
        rejected(521).await.category,
        ConnectionFailureCategory::ClonesLimit
    );
    assert_eq!(
        rejected(520).await.category,
        ConnectionFailureCategory::InvalidPassword
    );
    assert_eq!(
        rejected(514).await.category,
        ConnectionFailureCategory::ServerFull
    );
    assert_eq!(
        rejected(513).await.category,
        ConnectionFailureCategory::InvalidNickname
    );
    assert_eq!(
        rejected(525).await.category,
        ConnectionFailureCategory::VersionRejected
    );
}

#[tokio::test]
async fn flood_ban_surfaces_retry_countdown_and_banned_category_without_leaking_raw_text() {
    let addr = start(Case::FloodBanRejection(120), None).await;
    let (client, _events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "FloodCheck".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let identity = LocalIdentity::generate(0).unwrap().export_ini();
    let status = tokio::time::timeout(Duration::from_secs(2), client.connect(config, &identity))
        .await
        .unwrap()
        .expect_err("expected ban refusal");
    assert_eq!(status.phase, ConnectionPhase::Error);
    assert!(!status.retryable);
    assert_eq!(status.category, ConnectionFailureCategory::Banned);
    assert_eq!(status.server_error_code, Some(3329));
    assert_eq!(status.retry_after_seconds, Some(120));
    let detail = status.detail.unwrap();
    assert!(detail.contains("3329") && detail.contains("banned") && detail.contains("120s"));
    assert!(!detail.contains("you may retry"));
}
