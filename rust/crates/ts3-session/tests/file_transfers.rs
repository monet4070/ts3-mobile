mod support;

use std::time::Duration;
use support::Case;
use ts3_crypto::LocalIdentity;
use ts3_session::{ChannelFileFailure as Failure, ServerConfig, Ts3SessionClient};

const BUDGET: Duration = Duration::from_secs(1);
const PAYLOAD: &[u8] = b"upload-payload-123";

async fn connect(
    case: Case,
) -> (
    Ts3SessionClient,
    tokio::sync::mpsc::UnboundedReceiver<ts3_wire::ParsedCommand>,
) {
    let (tx, rx) = tokio::sync::mpsc::unbounded_channel();
    let peer = support::start_observed(case, None, Some(tx)).await;
    let (client, _events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: peer.ip().to_string(),
        port: peer.port(),
        nickname: "Upload".into(),
        password: String::new(),
        channel_password: String::new(),
        default_channel_id: None,
    };
    client
        .connect(config, &LocalIdentity::generate(0).unwrap().export_ini())
        .await
        .unwrap();
    (client, rx)
}

#[tokio::test]
async fn pre_offer_status_uses_client_id_and_maps_rejections() {
    for (code, failure) in [
        (2050, Failure::AlreadyExists),
        (2062, Failure::TimedOut),
        (2069, Failure::QuotaExceeded),
        (2052, Failure::Rejected),
        (2568, Failure::PermissionDenied),
        (2065, Failure::InvalidResponse),
    ] {
        let (client, _) = connect(Case::EarlyError(code)).await;
        assert_eq!(
            client
                .upload_channel_file(1, "/up.bin", "", PAYLOAD, false, BUDGET)
                .await,
            Err(failure)
        );
        client.close().await;
    }
}

#[tokio::test]
async fn status_uses_server_id_and_success_can_complete_without_eof() {
    for case in [Case::UnrelatedStatus, Case::StatusSuccess] {
        let (client, _) = connect(case).await;
        client
            .upload_channel_file(1, "/up.bin", "", PAYLOAD, false, BUDGET)
            .await
            .unwrap();
        client.close().await;
    }
}

#[tokio::test]
async fn closing_during_tcp_completion_interrupts_the_old_upload() {
    let (client, mut trace) = connect(Case::MissingStatus).await;
    let (result, _) = tokio::join!(
        client.upload_channel_file(1, "/up.bin", "", PAYLOAD, false, BUDGET),
        async {
            while let Some(command) = trace.recv().await {
                if command.name == "ftinitupload" {
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(25)).await;
            client.close().await;
        }
    );
    assert_eq!(result, Err(Failure::SessionChanged));
}

#[tokio::test]
async fn replacement_verifies_length_restores_or_preserves_the_backup() {
    for (case, outcome, target, backup) in [
        (Case::Replace, Ok(()), PAYLOAD.len() as u64, false),
        (Case::WrongLength, Err(Failure::InvalidResponse), 19, false),
        (
            Case::RenameDenied,
            Err(Failure::PermissionDenied),
            19,
            false,
        ),
        (
            Case::InstallDenied,
            Err(Failure::PermissionDenied),
            19,
            false,
        ),
        (
            Case::ConcurrentTarget,
            Err(Failure::ReplacementUnconfirmed),
            99,
            true,
        ),
    ] {
        let (client, mut trace) = connect(case).await;
        assert_eq!(
            client
                .upload_channel_file(1, "/notes.txt", "", PAYLOAD, true, BUDGET)
                .await,
            outcome
        );
        let entries = client.list_channel_files(1, "/", "", BUDGET).await.unwrap();
        assert_eq!(
            entries.iter().find(|e| e.name == "notes.txt").unwrap().size,
            target
        );
        assert_eq!(
            entries
                .iter()
                .any(|e| e.name.starts_with(".ts3m-backup-") && e.size == 19),
            backup
        );
        assert!(!entries.iter().any(|e| e.name.starts_with(".ts3m-upload-")));
        let mut staged = false;
        while let Ok(cmd) = trace.try_recv() {
            let row = cmd.first_row().unwrap();
            if cmd.name == "ftinitupload" {
                staged = true;
                assert_eq!(row.get("overwrite"), Some("0"));
                assert!(row.get("name").unwrap().starts_with("/.ts3m-upload-"));
            }
            if cmd.name == "ftrenamefile" {
                assert_ne!(row.get("oldname"), row.get("newname"));
                if case == Case::WrongLength {
                    assert_ne!(row.get("oldname"), Some("/notes.txt"));
                }
            }
        }
        assert_eq!(staged, case != Case::RenameDenied);
        client.close().await;
    }
}

#[tokio::test]
async fn server_quota_refusal_never_deletes_the_requested_path() {
    let (client, mut trace) = connect(Case::Quota).await;
    let outcome = client
        .upload_channel_file(1, "/quota.bin", "", PAYLOAD, false, BUDGET)
        .await;
    assert_eq!(outcome, Err(Failure::QuotaExceeded));
    while let Ok(command) = trace.try_recv() {
        assert_ne!(command.name, "ftdeletefile");
    }
    client.close().await;
}
