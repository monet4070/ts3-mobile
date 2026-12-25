mod support;
use std::time::Duration;
use support::{start, Case};
use ts3_crypto::LocalIdentity;
use ts3_session::{ServerConfig, SessionEvent, TextSendOutcome, TextTarget, Ts3SessionClient};

async fn setup(
    case: Case,
) -> (
    Ts3SessionClient,
    tokio::sync::mpsc::Receiver<SessionEvent>,
    ServerConfig,
    String,
) {
    let addr = start(case, None).await;
    let (client, events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "Review".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    (
        client,
        events,
        config,
        LocalIdentity::generate(0).unwrap().export_ini(),
    )
}

#[tokio::test]
async fn control_normal_login() {
    let (client, _events, config, ini) = setup(Case::Normal).await;
    let snap = client.connect(config, &ini).await.unwrap();
    assert_eq!(snap.channels.len(), 2);
    assert_eq!(snap.participants.len(), 2);
    assert!(client.is_connected().await);
    client.close().await;
}

#[tokio::test]
async fn late_reply() {
    let (client, _events, config, ini) = setup(Case::LateReply).await;

    let _snap = client.connect(config, &ini).await.unwrap();

    let a = client
        .send_text_message(TextTarget::Channel, "A", Duration::from_millis(40))
        .await;
    let b = client
        .poke_client(11, "B", Duration::from_millis(500))
        .await;
    assert_eq!(a, TextSendOutcome::Unknown);
    assert_eq!(
        b,
        TextSendOutcome::Rejected {
            error_code: Some(2568)
        }
    );
}

#[tokio::test]
async fn kick() {
    let (client, mut events, config, ini) = setup(Case::Kick).await;

    let _snap = client.connect(config, &ini).await.unwrap();

    while events.try_recv().is_ok() {}
    let _ = client
        .poke_client(11, "trigger", Duration::from_millis(500))
        .await;
    let mut disconnected = 0;
    while let Ok(ev) = events.try_recv() {
        if let SessionEvent::StatusChanged(s) = ev {
            disconnected += usize::from(s.phase == ts3_session::ConnectionPhase::Disconnected);
        }
    }
    let connected = client.is_connected().await;
    assert!(!connected);
    assert_eq!(disconnected, 1);
    assert_eq!(
        client.try_send_voice_frame(ts3_session::OpusCodec::OpusVoice, vec![1]),
        ts3_session::VoiceSubmission::Closed
    );
}

#[tokio::test]
async fn out_of_order() {
    let (client, _events, config, ini) = setup(Case::Reorder).await;

    let snap = client.connect(config, &ini).await.unwrap();

    assert_eq!(snap.channels.len(), 2);
}

#[tokio::test]
async fn closed_while_connecting() {
    let (client, mut events, config, ini) = setup(Case::DelayedLogin).await;

    let (snap, _) = tokio::join!(client.connect(config, &ini), async {
        while let Some(ev) = events.recv().await {
            if matches!(ev, SessionEvent::StatusChanged(ref s) if s.phase == ts3_session::ConnectionPhase::Connecting)
            {
                break;
            }
        }
        client.close().await;
    });

    assert!(snap.is_err());
    while let Ok(ev) = events.try_recv() {
        assert!(
            !matches!(ev,SessionEvent::StatusChanged(s) if s.phase==ts3_session::ConnectionPhase::Connected)
        );
    }
    assert!(!client.is_connected().await);
}

#[tokio::test]
async fn private_context() {
    let (client, _events, mut config, ini) = setup(Case::Normal).await;
    let (tx, mut trace) = tokio::sync::mpsc::unbounded_channel();
    config.port = support::start_observed(Case::Reassign, None, Some(tx))
        .await
        .port();

    let _snap = client.connect(config, &ini).await.unwrap();

    let (a, b) = tokio::join!(biased;
        client.poke_client(11,"before",Duration::from_secs(1)),
        client.send_text_message(TextTarget::Private{client_id:11,expected_uid:Some("PEER_UID".into())},"private",Duration::from_secs(1)));
    let is_different = client
        .current_snapshot()
        .await
        .participants
        .into_iter()
        .any(|p| p.id == 11 && p.unique_identifier == "OTHER_UID");
    assert_eq!(a, TextSendOutcome::Accepted);
    assert!(is_different);
    assert!(matches!(b, TextSendOutcome::NotSent { .. }));
    assert_eq!(
        client.verify_liveness(Duration::from_secs(1)).await,
        ts3_session::LivenessProbeResult::ServerReplied
    );
    while let Ok(cmd) = trace.try_recv() {
        assert_ne!(cmd.name, "sendtextmessage");
    }
}

#[tokio::test]
async fn upload_failure() {
    let (client, _events, config, ini) = setup(Case::Quota).await;

    let _snap = client.connect(config, &ini).await.unwrap();

    let r = client
        .upload_channel_file(
            1,
            "/up.bin",
            "",
            b"upload-payload-123",
            false,
            Duration::from_secs(1),
        )
        .await;
    assert_eq!(r, Err(ts3_session::ChannelFileFailure::QuotaExceeded));
}

#[tokio::test]
async fn caller_cancellation_keeps_the_reply_slot() {
    let (client, _events, config, ini) = setup(Case::LateReply).await;
    client.connect(config, &ini).await.unwrap();
    let cancelled = tokio::time::timeout(
        Duration::from_millis(30),
        client.send_text_message(TextTarget::Channel, "A", Duration::from_secs(2)),
    )
    .await;
    assert!(cancelled.is_err());
    assert_eq!(
        client.poke_client(11, "B", Duration::from_secs(1)).await,
        TextSendOutcome::Rejected {
            error_code: Some(2568)
        }
    );
}

#[tokio::test]
async fn no_terminal_reply_blocks_new_work_until_reconnect() {
    let (client, _events, mut config, ini) = setup(Case::NoReply).await;
    client.connect(config.clone(), &ini).await.unwrap();
    let short = Duration::from_millis(40);
    assert_eq!(
        client
            .send_text_message(TextTarget::Channel, "A", short)
            .await,
        TextSendOutcome::Unknown
    );
    assert_eq!(
        client.poke_client(11, "B", short).await,
        TextSendOutcome::NotSent {
            reason: ts3_session::TextNotSentReason::Busy
        }
    );
    config.port = start(Case::Normal, None).await.port();
    client.connect(config, &ini).await.unwrap();
    assert_eq!(
        client.poke_client(11, "C", Duration::from_secs(1)).await,
        TextSendOutcome::Accepted
    );
}

#[tokio::test]
async fn channel_message_expires_even_after_returning_to_original_channel() {
    let (client, _events, config, ini) = setup(Case::ChannelRoundTrip).await;
    client.connect(config, &ini).await.unwrap();
    let budget = Duration::from_secs(1);
    let (poke, message) = tokio::join!(biased;
        client.poke_client(11,"trigger",budget),
        client.send_text_message(TextTarget::Channel,"original visit",budget));
    assert_eq!(poke, TextSendOutcome::Accepted);
    assert_eq!(
        message,
        TextSendOutcome::NotSent {
            reason: ts3_session::TextNotSentReason::SessionChanged
        }
    );
    assert_eq!(
        client.current_snapshot().await.current_channel_id(),
        Some(1)
    );
}

#[tokio::test]
async fn newer_login_supersedes_a_pending_attempt() {
    let (client, mut events, mut config, ini) = setup(Case::DelayedLogin).await;
    let first = config.clone();
    config.port = start(Case::Normal, None).await.port();
    let (old, new) = tokio::join!(client.connect(first, &ini), async {
        while let Some(ev) = events.recv().await {
            if matches!(ev, SessionEvent::StatusChanged(s) if s.phase==ts3_session::ConnectionPhase::Connecting)
            {
                break;
            }
        }
        client.connect(config, &ini).await
    });
    assert!(old.is_err());
    assert_eq!(new.unwrap().channels.len(), 2);
    let mut connected = 0;
    while let Ok(event) = events.try_recv() {
        connected += usize::from(
            matches!(event,SessionEvent::StatusChanged(status) if status.phase==ts3_session::ConnectionPhase::Connected),
        );
    }
    assert_eq!(connected, 1);
    assert!(client.is_connected().await);
}

#[tokio::test]
async fn voice_admission_reports_full_and_closed_synchronously() {
    use ts3_session::{OpusCodec::OpusVoice, VoiceSubmission::*};
    let (client, _events, config, ini) = setup(Case::Normal).await;
    assert_eq!(client.try_send_voice_frame(OpusVoice, vec![]), Closed);
    client.connect(config, &ini).await.unwrap();
    // No await on this single-thread runtime, so the I/O worker cannot drain the queue.
    for _ in 0..256 {
        assert_eq!(client.try_send_voice_frame(OpusVoice, vec![1]), Queued);
    }
    assert_eq!(client.try_send_voice_frame(OpusVoice, vec![]), Busy);
    client.close().await;
    assert_eq!(client.try_send_voice_frame(OpusVoice, vec![]), Closed);
}
