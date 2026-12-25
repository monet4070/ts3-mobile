use ts3_session::{
    format_channel_attachment_message, ChannelAttachment, ChannelSpacer, ChannelSpacerStyle,
    VirtualServerUid, VoicePacketReadFailureReason,
};

const SAMPLE_SERVER_UID_20B: &str = "AAAAAAAAAAAAAAAAAAAAAAAAAAA=";

#[test]
fn attachment_format_and_parse_roundtrip_for_hostname_and_ipv6() {
    let uid = VirtualServerUid::parse(SAMPLE_SERVER_UID_20B).expect("valid 20-byte server UID");
    assert_eq!(format!("{uid:?}"), "VirtualServerUid(<redacted>)");

    let msg = format_channel_attachment_message(
        "voice.example.invalid",
        9987,
        &uid,
        7,
        "/shared/pics/",
        "photo+1 2026.png",
    )
    .expect("formatted message");
    assert!(msg.starts_with("[url=ts3file://voice.example.invalid?"));
    assert!(msg.ends_with("]photo+1 2026.png[/url]"));

    let url = &msg["[url=".len()..msg.find(']').unwrap()];
    let parsed = ChannelAttachment::parse(url).expect("parse roundtrip");
    assert_eq!(parsed.server_uid, uid);
    assert_eq!(parsed.channel_id, 7);
    assert_eq!(parsed.directory, "/shared/pics");
    assert_eq!(parsed.file_name, "photo+1 2026.png");
    assert_eq!(parsed.remote_path, "/shared/pics/photo+1 2026.png");
    assert_eq!(format!("{parsed:?}"), "ChannelAttachment(<redacted>)");

    // IPv6 host uses bare URL (no outer `[url=...]` wrapper so brackets do not break BBCode).
    let ipv6_msg = format_channel_attachment_message("2001:db8::1", 9987, &uid, 3, "/", "clip.png")
        .expect("ipv6 formatted");
    assert!(ipv6_msg.starts_with("ts3file://[2001:db8::1]?"));
    let parsed_v6 = ChannelAttachment::parse(&ipv6_msg).expect("parse ipv6 url");
    assert_eq!(parsed_v6.channel_id, 3);
    assert_eq!(parsed_v6.remote_path, "/clip.png");
}

#[test]
fn attachment_parser_rejects_malformed_duplicate_and_unsafe_inputs() {
    let base = "ts3file://voice.example.invalid?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=a.png&isDir=0";
    // Accepts `cid` alias when `channel` is absent.
    let via_cid = ChannelAttachment::parse(&format!("{base}&cid=4")).expect("cid accepted");
    assert_eq!(via_cid.channel_id, 4);

    // Rejects both `channel` and `cid`.
    assert!(ChannelAttachment::parse(&format!("{base}&channel=4&cid=4")).is_none());
    // Rejects duplicate keys.
    assert!(ChannelAttachment::parse(&format!("{base}&channel=4&channel=5")).is_none());
    // Rejects directory entries (`isDir=1`).
    assert!(ChannelAttachment::parse(
        "ts3file://voice.example.invalid?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=a.png&isDir=1&channel=4"
    )
    .is_none());
    // Rejects traversal or format-control characters in filename.
    assert!(ChannelAttachment::parse(
        "ts3file://voice.example.invalid?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=..&isDir=0&channel=4"
    )
    .is_none());
    assert!(ChannelAttachment::parse(
        "ts3file://voice.example.invalid?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=a%E2%80%AEb.png&isDir=0&channel=4"
    )
    .is_none());
    // Rejects userinfo or explicit authority port.
    assert!(ChannelAttachment::parse(
        "ts3file://user@voice.example.invalid?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=a.png&isDir=0&channel=4"
    )
    .is_none());
    assert!(ChannelAttachment::parse(
        "ts3file://voice.example.invalid:9987?port=9987&serverUID=AAAAAAAAAAAAAAAAAAAAAAAAAAA%3D&path=%2F&filename=a.png&isDir=0&channel=4"
    )
    .is_none());
    // Rejects bracketed filename during formatting.
    let uid = VirtualServerUid::parse(SAMPLE_SERVER_UID_20B).unwrap();
    assert!(format_channel_attachment_message(
        "voice.example.invalid",
        9987,
        &uid,
        1,
        "/",
        "[a].png"
    )
    .is_none());
}

#[test]
fn channel_spacer_parses_only_root_channels() {
    assert_eq!(
        ChannelSpacer::parse("[cspacer0] Lobby ", 0),
        Some(ChannelSpacer {
            style: ChannelSpacerStyle::Center,
            label: "Lobby".into()
        })
    );
    assert_eq!(
        ChannelSpacer::parse("[rspacer] Right", 0),
        Some(ChannelSpacer {
            style: ChannelSpacerStyle::Right,
            label: "Right".into()
        })
    );
    assert_eq!(
        ChannelSpacer::parse("[*spacer1]-", 0),
        Some(ChannelSpacer {
            style: ChannelSpacerStyle::Repeat,
            label: "-".into()
        })
    );
    assert_eq!(
        ChannelSpacer::parse("[spacer2] Section", 0),
        Some(ChannelSpacer {
            style: ChannelSpacerStyle::Left,
            label: "Section".into()
        })
    );
    assert_eq!(ChannelSpacer::parse("[cspacer0] Nested", 1), None);
    assert_eq!(ChannelSpacer::parse("Regular Channel", 0), None);
}

#[test]
fn voice_read_failure_classification_matches_android_diagnostic_codes() {
    let cases = [
        (
            "voice session marker mismatch",
            VoicePacketReadFailureReason::SessionMarkerMismatch,
            5,
        ),
        (
            "decrypt_failed",
            VoicePacketReadFailureReason::DecryptFailed,
            1,
        ),
        (
            "authentication_failed",
            VoicePacketReadFailureReason::DecryptFailed,
            1,
        ),
        (
            "invalid_flags",
            VoicePacketReadFailureReason::InvalidFlags,
            2,
        ),
        (
            "truncated voice packet",
            VoicePacketReadFailureReason::InvalidLength,
            3,
        ),
        (
            "unsupported_codec",
            VoicePacketReadFailureReason::UnsupportedCodec,
            4,
        ),
        ("something_else", VoicePacketReadFailureReason::Other, 0),
    ];
    for (raw, expected, code) in cases {
        let parsed = VoicePacketReadFailureReason::from_wire_reason(raw);
        assert_eq!(parsed, expected);
        assert_eq!(parsed.diagnostic_code(), code);
    }
}
