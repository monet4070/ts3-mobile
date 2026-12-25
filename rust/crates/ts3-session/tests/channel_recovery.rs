mod support;

use std::{net::Ipv4Addr, time::Duration};
use support::{start, Case};
use ts3_crypto::LocalIdentity;
use ts3_session::{ControlStatus, ServerConfig, SessionSnapshotStore, Ts3SessionClient};
use ts3_wire::ParsedCommand;

fn apply(store: &mut SessionSnapshotStore, command: &str) {
    store.apply_command(&ParsedCommand::parse(command).unwrap());
}

fn initial() -> SessionSnapshotStore {
    let mut store = SessionSnapshotStore::new();
    store.set_own_client_id(10);
    apply(
        &mut store,
        "channellist cid=1 channel_flag_password=1 channel_needed_talk_power=50|cid=2",
    );
    apply(&mut store, "notifycliententerview clid=10 ctid=1 client_unique_identifier=SELF client_is_talker=1 client_talk_power=60 client_channel_group_id=5 client_servergroups=6,7 client_talk_request=1 client_talk_request_msg=test|clid=11");
    store
}

#[test]
fn duplicate_lists_and_entry_updates_keep_omitted_fields() {
    let mut store = initial();
    apply(&mut store, "notifychannellist cid=1 channel_name=Lobby");
    apply(
        &mut store,
        "notifycliententerview clid=10 ctid=1 client_input_muted=1",
    );
    let snap = store.snapshot();
    let own = &snap.participants[0];
    assert!(snap.channels[0].has_password);
    assert_eq!(snap.channels[0].needed_talk_power, 50);
    assert_eq!(snap.channels[0].client_count, 2);
    assert!(own.is_talker && own.is_input_muted);
    assert_eq!(own.unique_identifier, "SELF");
    apply(
        &mut store,
        "notifychanneledited cid=1 channel_flag_password=0 channel_needed_talk_power=0",
    );
    assert!(!store.snapshot().channels[0].has_password);
    assert_eq!(store.snapshot().channels[0].needed_talk_power, 0);
}

#[test]
fn moves_replace_channel_scoped_grants_and_accept_explicit_updates() {
    let mut store = initial();
    apply(
        &mut store,
        "notifyclientmoved clid=10 cid=2 client_channel_group_id=9|clid=11",
    );
    let snap = store.snapshot();
    assert_eq!(snap.current_channel_id(), Some(2));
    assert_eq!(snap.channels[1].client_count, 2);
    let own = &snap.participants[0];
    assert!(!own.is_talker && !own.talk_request && own.talk_request_message.is_empty());
    assert_eq!(own.channel_group_id, Some(9));
    assert_eq!(own.talk_power, 0);
    assert_eq!(own.server_group_ids, [6, 7]);
    apply(
        &mut store,
        "notifyclientupdated clid=10 client_is_talker=1 client_talk_power=55",
    );
    let snap = store.snapshot();
    assert!(snap.participants[0].is_talker);
    assert_eq!(snap.participants[0].talk_power, 55);
}

#[test]
fn changed_uid_cannot_inherit_permissions() {
    let mut store = initial();
    apply(
        &mut store,
        "notifyclientupdated clid=10 client_unique_identifier=OTHER",
    );
    let snap = store.snapshot();
    let p = &snap.participants[0];
    assert_eq!(p.unique_identifier, "OTHER");
    assert!(p.server_group_ids.is_empty() && p.channel_group_id.is_none());
    assert!(!p.is_talker && !p.talk_request && p.talk_power == 0);
}

#[test]
fn invalid_move_clears_inherited_target_and_deletion_invalidates_membership() {
    for invalid in ["0", "-1", "bad"] {
        let mut store = initial();
        apply(
            &mut store,
            &format!("notifyclientmoved clid=11 ctid=2|clid=12 ctid={invalid}|clid=10"),
        );
        assert_eq!(store.snapshot().current_channel_id(), Some(1));
        apply(&mut store, "notifychanneldeleted cid=1");
        assert_eq!(store.snapshot().current_channel_id(), None);
        assert!(!store
            .snapshot()
            .participants
            .iter()
            .any(|p| p.channel_id == 1));
        apply(&mut store, "notifyclientmoved clid=10 ctid=2");
        assert_eq!(store.snapshot().current_channel_id(), Some(2));
        assert!(!store.snapshot().participants[0].is_talker);
    }
}

async fn login(client: &Ts3SessionClient, case: Case) {
    let config = ServerConfig {
        host: Ipv4Addr::LOCALHOST.to_string(),
        port: start(case, None).await.port(),
        nickname: "TestUser".into(),
        password: String::new(),
        default_channel_id: None,
        channel_password: String::new(),
    };
    let identity = LocalIdentity::generate(0).unwrap();
    let snap = client
        .connect(config, &identity.export_ini())
        .await
        .unwrap();
    assert_eq!(snap.current_channel_id(), Some(1));
}

#[tokio::test]
async fn successful_move_needs_both_own_membership_and_terminal_in_either_order() {
    let (client, _events) = Ts3SessionClient::new();
    for case in [Case::MoveAfterReply, Case::MoveBeforeReply] {
        login(&client, case).await;
        let result = client.join_channel(2, "", Duration::from_secs(2)).await;
        assert_eq!(result.status, ControlStatus::Accepted);
        let snap = client.current_snapshot().await;
        assert_eq!(snap.current_channel_id(), Some(2));
        assert_eq!(snap.participants[0].channel_group_id, Some(9));
        assert_eq!(snap.participants[0].talk_power, 25);
    }
    client.close().await;
}

#[tokio::test]
async fn peer_move_does_not_confirm_own_join_or_exceed_budget() {
    let (client, _events) = Ts3SessionClient::new();
    login(&client, Case::MovePeerOnly).await;
    let result = tokio::time::timeout(
        Duration::from_millis(600),
        client.join_channel(2, "", Duration::from_millis(160)),
    )
    .await
    .unwrap();
    assert_eq!(result.status, ControlStatus::Unknown);
    assert_eq!(
        client.current_snapshot().await.current_channel_id(),
        Some(1)
    );
    client.close().await;
}

#[tokio::test]
async fn rejected_move_preserves_server_code_and_membership() {
    let (client, _events) = Ts3SessionClient::new();
    for id in [781, 2568] {
        login(&client, Case::MoveDenied(id)).await;
        let before = client.current_snapshot().await;
        let result = client.join_channel(2, "", Duration::from_secs(2)).await;
        assert_eq!(result.status, ControlStatus::Rejected);
        assert_eq!(result.error_code, Some(id));
        assert_eq!(client.current_snapshot().await, before);
    }
    client.close().await;
}

#[tokio::test]
async fn replacing_session_wakes_pending_join_without_using_new_membership() {
    use ts3_session::SessionEvent;
    let (client, mut events) = Ts3SessionClient::new();
    login(&client, Case::MovePeerOnly).await;
    let join = client.join_channel(2, "", Duration::from_secs(3));
    let replace = async {
        while let Some(event) = events.recv().await {
            if let SessionEvent::SnapshotChanged(snap) = event {
                if snap
                    .participants
                    .iter()
                    .any(|p| p.id == 11 && p.channel_id == 2)
                {
                    login(&client, Case::MoveBeforeReply).await;
                    let result = client.join_channel(2, "", Duration::from_secs(1)).await;
                    assert_eq!(result.status, ControlStatus::Accepted);
                    return;
                }
            }
        }
        panic!("missing peer move");
    };
    let (old, ()) = tokio::time::timeout(Duration::from_millis(800), async {
        tokio::join!(join, replace)
    })
    .await
    .unwrap();
    assert_eq!(old.status, ControlStatus::Unknown);
    client.close().await;
}

#[tokio::test]
async fn query_server_identity_only_trusts_one_valid_own_row_after_success() {
    const VALID: &str = "client_id=10 virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    let (client, _events) = Ts3SessionClient::new();
    for (row, code, trusted) in [
        (VALID, 0, true),
        ("whoami client_id=10 virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA=", 0, true),
        (VALID, 2568, false),
        ("client_id=11 virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA=", 0, false),
        ("client_id=10 virtualserver_unique_identifier=bad", 0, false),
        ("client_id=10 virtualserver_unique_identifier=AAAAAAAAAAAAAAAAAAAAAAAAAAA=|client_id=11", 0, false),
    ] {
        login(&client, Case::IdentityReply(row, code)).await;
        assert_eq!(client.current_snapshot().await.server_uid.is_some(), trusted);
        assert!(client.is_connected().await);
    }
    client.close().await;
}

#[tokio::test]
async fn repeated_entry_does_not_expire_a_queued_channel_message() {
    use ts3_session::{TextSendOutcome, TextTarget};
    let (client, _events) = Ts3SessionClient::new();
    login(&client, Case::RepeatEntry).await;
    let budget = Duration::from_secs(1);
    let (_, text) = tokio::join!(biased;
        client.poke_client(11, "trigger", budget),
        client.send_text_message(TextTarget::Channel, "same visit", budget));
    assert_eq!(text, TextSendOutcome::Accepted);
    client.close().await;
}
