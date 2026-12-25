mod support;

use std::time::Duration;
use support::{start, Case};
use ts3_crypto::LocalIdentity;
use ts3_session::{
    ConnectionPhase, ControlStatus, DisconnectOutcome, KickClientRequest, KickScope, ServerConfig,
    SessionEvent, Ts3SessionClient,
};

async fn connected(case: Case) -> (Ts3SessionClient, tokio::sync::mpsc::Receiver<SessionEvent>) {
    let addr = start(case, None).await;
    let (client, events) = Ts3SessionClient::new();
    let config = ServerConfig {
        host: addr.ip().to_string(),
        port: addr.port(),
        nickname: "Session".into(),
        password: String::new(),
        channel_password: String::new(),
        default_channel_id: None,
    };
    client
        .connect(config, &LocalIdentity::generate(0).unwrap().export_ini())
        .await
        .unwrap();
    (client, events)
}

#[tokio::test]
async fn self_leave_without_ack_confirms_exactly_once() {
    let (client, mut events) = connected(Case::LeaveWithoutAck).await;
    let exit = tokio::time::timeout(
        Duration::from_secs(1),
        client.disconnect_bounded(Duration::from_secs(3), None),
    )
    .await
    .unwrap();
    assert_eq!(exit, DisconnectOutcome::ServerConfirmed);
    let mut disconnected = 0;
    while let Ok(event) = events.try_recv() {
        if matches!(event,SessionEvent::StatusChanged(s) if s.phase==ConnectionPhase::Disconnected)
        {
            disconnected += 1;
        }
    }
    assert_eq!(disconnected, 1);
}

#[tokio::test]
async fn moderation_cannot_follow_a_reused_id() {
    let (client, _events) = connected(Case::Reassign).await;
    let kick = KickClientRequest {
        client_id: 11,
        expected_uid: Some("PEER_UID".into()),
        scope: KickScope::Server,
        reason: String::new(),
    };
    let budget = Duration::from_secs(1);
    let (_, result) = tokio::join!(biased;
        client.poke_client(11,"trigger",budget),
        client.kick_client(&kick,budget));
    assert_eq!(result.status, ControlStatus::NotSent);
}

#[tokio::test]
async fn a_tagged_session_only_accepts_the_matching_terminal_reply() {
    use ts3_session::TextSendOutcome;
    let (client, _events) = connected(Case::Tagged).await;
    assert_eq!(
        client
            .poke_client(11, "trigger", Duration::from_secs(1))
            .await,
        TextSendOutcome::Rejected {
            error_code: Some(2568)
        }
    );
    client.close().await;
}

#[tokio::test]
async fn client_info_skips_rows_tagged_for_an_earlier_command() {
    let (client, _events) = connected(Case::Tagged).await;
    let result = client.client_info(11, Duration::from_secs(1)).await;
    assert_eq!(result.outcome.status, ControlStatus::Accepted);
    assert_eq!(result.details.unwrap().nickname, "Peer");
    client.close().await;
}

#[tokio::test]
async fn matching_encrypted_terminal_reply_prevents_a_false_ack_timeout() {
    use ts3_session::{TextSendOutcome, TextTarget};
    let (client, _events) = connected(Case::Tagged).await;
    let wait = Duration::from_millis(300);
    assert_eq!(
        client
            .send_text_message(TextTarget::Channel, "check", wait)
            .await,
        TextSendOutcome::Accepted
    );
    assert_eq!(
        client.poke_client(11, "trigger", wait).await,
        TextSendOutcome::Rejected {
            error_code: Some(2568)
        }
    );
    tokio::time::sleep(Duration::from_millis(600)).await;
    assert!(client.is_connected().await);
    assert_eq!(
        client.verify_liveness(wait).await,
        ts3_session::LivenessProbeResult::ServerReplied
    );
    client.close().await;
}

#[tokio::test]
async fn stale_terminal_reply_and_plaintext_ack_cannot_confirm_delivery() {
    use ts3_session::{TextSendOutcome, TextTarget};
    let (client, _events) = connected(Case::StaleTerminal).await;
    let wait = Duration::from_millis(300);
    assert_eq!(
        client
            .send_text_message(TextTarget::Channel, "check", wait)
            .await,
        TextSendOutcome::Unknown
    );
    tokio::time::timeout(Duration::from_secs(1), async {
        while client.is_connected().await {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
    })
    .await
    .expect("stale results must not clear the ACK timeout");
    client.close().await;
}

#[tokio::test]
async fn explicit_transport_receipts_still_require_an_encrypted_ack() {
    use ts3_wire::{HandshakeConfig, OutgoingCommand, TransportEvent, WireError, WireTransport};
    let peer = start(Case::Tagged, None).await;
    let (transport, _, mut events) = WireTransport::connect(
        HandshakeConfig::new(peer, "Receipt"),
        &LocalIdentity::generate(0).unwrap(),
    )
    .await
    .unwrap();
    let command = OutgoingCommand::new("channelsubscribeall").param("return_code", "1");
    let result = transport
        .send_command_acked(command, Duration::from_millis(250))
        .await;
    assert!(matches!(result, Err(WireError::Timeout)));
    let mut saw_result = false;
    while let Ok(event) = events.try_recv() {
        if let TransportEvent::Command(command) = event {
            saw_result |= command.terminal_result() == Some((0, Some("1")));
        }
    }
    assert!(
        saw_result,
        "the peer must have returned a matching business result"
    );
    transport.close().await;
}
