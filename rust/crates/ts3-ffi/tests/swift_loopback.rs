#[path = "../../ts3-session/tests/support/mod.rs"]
mod support;

#[tokio::test]
#[ignore = "invoked by scripts/check-swift-runtime.sh with a freshly built executable"]
async fn swift_callbacks() {
    run_swift("--cancel", support::Case::DelayedLogin).await;
    run_swift("--cancel-command", support::Case::NoReply).await;
    run_swift("--channel-confirmed", support::Case::MoveAfterReply).await;
    run_swift("--channel-denied", support::Case::MoveDenied(2568)).await;
    run_swift("--channel-unconfirmed", support::Case::MovePeerOnly).await;
    run_swift("--echo", support::Case::Echo).await;
    run_swift("--legacy-bundle", support::Case::LegacyBundle).await;
    run_swift("--voice-boundaries", support::Case::VoiceBoundaries).await;
    run_swift("--voice-copies", support::Case::VoiceCopies).await;
    run_swift("--voice-failures", support::Case::VoiceFailures).await;
}

async fn run_swift(mode: &'static str, case: support::Case) {
    let port = support::start(case, None).await.port();
    let program = std::env::var_os("TS3_SWIFT_SMOKE").expect("missing Swift smoke executable");
    let status = tokio::task::spawn_blocking(move || {
        std::process::Command::new(program)
            .args([mode, &port.to_string()])
            .status()
            .unwrap()
    })
    .await
    .unwrap();
    assert!(status.success());
}
