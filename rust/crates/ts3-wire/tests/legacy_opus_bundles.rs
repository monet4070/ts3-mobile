use ts3_crypto::{PacketCipher, PacketRole, SecureChannelParameters};
use ts3_wire::{
    decode_server_voice_body, header_flags, DecodedServerPacket, IncomingVoicePacket, PacketType,
    ServerHeader, VoiceCodec, WireCodec,
};

// Shared with Android. The reference comes from a separate single-frame SDK recording.
const WIRE: &str = include_str!(
    "../../../../ts3-protocol/src/test/resources/fixtures/legacy-opus-bundles-wire.tsv"
);
const REFERENCE: &str = include_str!(
    "../../../../ts3-protocol/src/test/resources/fixtures/legacy-opus-bundles-reference.tsv"
);

fn hex(value: &str) -> Vec<u8> {
    assert!(value.len().is_multiple_of(2));
    (0..value.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&value[i..i + 2], 16).unwrap())
        .collect()
}

fn peer() -> (WireCodec, PacketCipher) {
    let params = SecureChannelParameters {
        fake_mac: [7; 8],
        iv_struct: vec![9; 64],
    };
    let mut codec = WireCodec::new();
    codec.set_secure_parameters(params.clone());
    (codec, PacketCipher::session(params))
}

fn datagram(cipher: &PacketCipher, id: u16, flags: u8, sequence: u16, payload: &[u8]) -> Vec<u8> {
    let mut header = ServerHeader {
        mac: cipher.fake_mac(),
        packet_id: id,
        flags,
        packet_type: PacketType::Voice,
    };
    let mut body = sequence.to_be_bytes().to_vec();
    body.extend([0, 42, 4]);
    body.extend(payload);
    if flags & header_flags::UNENCRYPTED == 0 {
        (header.mac, body) = cipher
            .encrypt(PacketRole::Server, 0, id, 0, &header.aad_bytes(), &body)
            .unwrap();
    }
    let mut wire = header.encode().to_vec();
    wire.extend(body);
    wire
}

#[test]
fn bundled_sdk_recordings_match_the_independent_reference() {
    let expected: Vec<_> = REFERENCE
        .lines()
        .filter(|l| !l.starts_with('#'))
        .map(|line| {
            let mut row = line.split('\t');
            let case = row.next().unwrap();
            let sequence = row.next().unwrap().parse::<u16>().unwrap();
            (case, sequence, hex(row.next().unwrap()))
        })
        .collect();
    assert_eq!(expected.len(), 19);

    for plain in [false, true] {
        let (mut codec, cipher) = peer();
        let mut actual = vec![];
        for (i, line) in WIRE.lines().filter(|l| !l.starts_with('#')).enumerate() {
            let mut row = line.split('\t');
            let case = row.next().unwrap();
            let sequence = row.next().unwrap().parse().unwrap();
            let mut flags = u8::from_str_radix(row.next().unwrap(), 16).unwrap();
            if !plain {
                flags &= !header_flags::UNENCRYPTED;
            }
            let payload = hex(row.next().unwrap());
            let wire = datagram(&cipher, 100 + i as u16, flags, sequence, &payload);
            let DecodedServerPacket::Voice(packet) = codec.decode_server_datagram(&wire).unwrap()
            else {
                panic!("expected voice")
            };
            assert_eq!(packet.codec_data, payload);
            packet.dispatch_frames(flags, |frame| {
                assert_eq!(frame.client_id, 42);
                assert_eq!(frame.codec, VoiceCodec::OpusVoice);
                assert!(!frame.is_whisper);
                actual.push((case, frame.packet_id, frame.codec_data));
            });
        }
        assert_eq!(actual, expected);
    }
}

fn frames(flags: u8, whisper: bool, codec: u8, payload: &[u8]) -> Vec<IncomingVoicePacket> {
    let mut body = vec![0xff, 0xfe, 0, 7, codec];
    body.extend(payload);
    let packet = decode_server_voice_body(flags, whisper, &body).unwrap();
    let mut frames = vec![];
    packet.dispatch_frames(flags, |frame| frames.push(frame));
    frames
}

#[test]
fn count_four_precedes_prefix_filter_and_wraps_after_removing_one_trailer() {
    for width in [3, 1276] {
        let mut payload = vec![4];
        for byte in 1..=4 {
            payload.push(0xf8);
            payload.extend(std::iter::repeat_n(byte, width - 1));
        }
        payload.push(0x99);
        let result = frames(0xd0, false, 4, &payload);
        assert_eq!(result.len(), 4);
        for (i, frame) in result.iter().enumerate() {
            assert_eq!(frame.packet_id, [65534, 65535, 0, 1][i]);
            assert_eq!(frame.codec_data.len(), width);
            assert_eq!(frame.codec_data[0], 0xf8);
            assert!(frame.codec_data[1..]
                .iter()
                .all(|&b| usize::from(b) == i + 1));
        }
    }
}

#[test]
fn scope_excludes_music_whispers_unknown_flags_and_end_markers() {
    let payload = [2, 0x78, 1, 2, 0x78, 3, 4];
    for (flags, whisper, codec) in [
        (0, false, 4),
        (0x80, false, 4),
        (0x30, false, 4),
        (0x11, false, 4),
        (0x10, true, 4),
        (0x10, false, 5),
        (0x10, false, 3),
        (0x10, false, 99),
    ] {
        let output = frames(flags, whisper, codec, &payload);
        assert_eq!(output.len(), 1);
        assert_eq!(output[0].codec_data, payload);
        assert_eq!(output[0].is_whisper, whisper);
        assert_eq!(output[0].codec, VoiceCodec::from_byte(codec));
    }
    for (flags, payload) in [(0x10, &[][..]), (0x50, &[7][..]), (0xd0, &[][..])] {
        let output = frames(flags, false, 4, payload);
        assert_eq!(output.len(), 1);
        assert!(output[0].codec_data.is_empty());
    }
}

#[test]
fn malformed_bundles_fall_back_once_without_splitting_a_prefix() {
    let mut oversized = vec![2];
    oversized.extend([0x78; 2 * 1277]);
    for input in [
        vec![2],
        vec![3],
        vec![4],
        vec![0, 0x78, 1, 2, 0x78, 3, 4],
        vec![1, 0x78, 1, 2],
        vec![5, 0x78, 1, 2, 0x78, 3, 4],
        vec![255, 0x78, 1, 2],
        vec![2, 0x78, 1, 2, 0x78, 3],
        vec![2, 0x78, 1, 0x78, 2],
        oversized,
        vec![2, 0x4c, 1, 2, 0x4c, 3, 4],
        vec![2, 0x40, 1, 2, 0x40, 3, 4],
        vec![2, 0x4b, 1, 2, 0x4b, 1, 3],
        vec![3, 0x48, 1, 2, 0x78, 3, 4, 0x48, 5, 6],
    ] {
        assert_eq!(frames(0x10, false, 4, &input).len(), 1);
    }
    let bad_four = [4, 0x48, 1, 2, 0x48, 3, 4, 0x48, 5, 6, 0x78, 7, 8];
    let bad_two = [2, 0x48, 1, 2, 0x49, 3, 4];
    let celt_vbr = [0x82, 0x08, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
    for (input, expected) in [
        (&bad_four[..], &bad_four[..]),
        (&bad_two[..], &bad_two[1..]),
        (&celt_vbr[..], &celt_vbr[..]),
        (&[1, 0x4b, 1, 2][..], &[0x4b, 1, 2][..]),
    ] {
        let output = frames(0x10, false, 4, input);
        assert_eq!(output.len(), 1);
        assert_eq!(output[0].codec_data, expected);
    }
}

#[test]
fn invalid_datagrams_fail_before_any_bundle_can_be_delivered() {
    for flags in [0x10, 0x90] {
        let (mut codec, cipher) = peer();
        let mut wire = datagram(&cipher, 7, flags, 12, &[2, 0x78, 1, 2, 0x78, 3, 4]);
        wire[0] ^= 1;
        assert!(codec.decode_server_datagram(&wire).is_err());
    }
}

#[test]
fn standard_limit_is_inclusive_and_only_validated_legacy_bundles_get_extra_space() {
    use ts3_wire::{WireError, SERVER_HEADER_LEN};

    let (mut codec, cipher) = peer();
    for flags in [0, header_flags::UNENCRYPTED] {
        let maximum = vec![0x78; 2048 - SERVER_HEADER_LEN - 5];
        let wire = datagram(&cipher, 1, flags, 1, &maximum);
        assert_eq!(wire.len(), 2048);
        let DecodedServerPacket::Voice(packet) = codec.decode_server_datagram(&wire).unwrap()
        else {
            panic!("expected ordinary voice at the standard limit");
        };
        assert_eq!(packet.codec_data.len(), maximum.len());

        let mut bundle = vec![2];
        for part in [1, 2] {
            bundle.push(0x78);
            bundle.extend(std::iter::repeat_n(part, 1015));
        }
        for extra_flags in [0, 0x30] {
            let wire = datagram(&cipher, 2, flags | extra_flags, 2, &bundle);
            assert_eq!(wire.len(), 2049);
            assert!(matches!(
                codec.decode_server_datagram(&wire),
                Err(WireError::InvalidPacket(_))
            ));
        }
        let accepted = datagram(&cipher, 3, flags | 0x10, 3, &bundle);
        let DecodedServerPacket::Voice(packet) = codec.decode_server_datagram(&accepted).unwrap()
        else {
            panic!("expected a checked bundle");
        };
        let mut ids = vec![];
        packet.dispatch_frames(flags | 0x10, |frame| ids.push(frame.packet_id));
        assert_eq!(ids, [3, 4]);

        bundle[1017] = 0x48;
        let malformed = datagram(&cipher, 4, flags | 0x10, 5, &bundle);
        assert!(matches!(
            codec.decode_server_datagram(&malformed),
            Err(WireError::InvalidPacket(_))
        ));
    }
}

#[test]
fn expanded_voice_buffer_does_not_admit_oversized_control_packets() {
    let (mut codec, cipher) = peer();
    let header = ServerHeader {
        mac: cipher.fake_mac(),
        packet_id: 5,
        flags: header_flags::UNENCRYPTED,
        packet_type: PacketType::Ping,
    };
    let mut packet = header.encode().to_vec();
    packet.resize(2049, 0);
    assert!(codec.decode_server_datagram(&packet).is_err());
    assert!(matches!(
        codec.decode_server_datagram(&header.encode()),
        Ok(DecodedServerPacket::Ping { packet_id: 5 })
    ));
}
