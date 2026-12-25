use ts3_wire::{ClientHeader, LocalCounter, OutgoingCommand, VoiceCodec, WireCodec};

#[test]
fn client_sequences_increment_before_use_and_wrap_into_next_generation() {
    let mut counter = LocalCounter::new();
    for id in 1..=u16::MAX {
        assert_eq!(counter.next_id_and_gen(), (id, 0));
    }
    assert_eq!(counter.next_id_and_gen(), (0, 1));
    assert_eq!(counter.next_id_and_gen(), (1, 1));
    counter.reset();
    assert_eq!(counter.next_id_and_gen(), (1, 0));
}

#[test]
fn first_command_ack_and_voice_ids_are_independent() {
    let mut codec = WireCodec::new();
    let ack = codec.encode_ack(0, false).unwrap();
    assert_eq!(ClientHeader::decode(&ack).unwrap().packet_id, 1);
    for (id, name) in [(1, "clientek"), (2, "clientinit")] {
        let command = codec
            .encode_command(&OutgoingCommand::new(name), false)
            .unwrap();
        assert_eq!(command[0].packet_id, id);
    }
    let voice = codec.encode_voice(VoiceCodec::OpusVoice, &[]).unwrap();
    assert_eq!(ClientHeader::decode(&voice).unwrap().packet_id, 1);
}
