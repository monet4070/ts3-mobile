use ts3_crypto::{PacketCipher, PacketRole, SecureChannelParameters};

use crate::{
    counters::{LocalCounter, RemoteReliableCounter, VoicePacketCounter},
    datagram::MAX_STANDARD_DATAGRAM,
    error::WireError,
    escape::{OutgoingCommand, ParsedCommand},
    fragment::{fragment_command, CommandReassembler},
    packet::{
        encode_client_voice_body, header_flags, ClientHeader, IncomingVoicePacket, Init1Step,
        PacketType, ServerHeader, VoiceCodec, CLIENT_HEADER_LEN, INIT1_MAC, INIT1_PACKET_ID,
        SERVER_HEADER_LEN,
    },
};

#[derive(Debug, Clone)]
pub struct EncodedReliableFragment {
    pub packet_type: PacketType,
    pub packet_id: u16,
    pub datagram: Vec<u8>,
}

#[derive(Debug, Clone)]
pub enum DecodedServerPacket {
    Init1(Box<Init1Step>),
    Command {
        packet_type: PacketType,
        ack_packet_id: u16,
        commands: Vec<ParsedCommand>,
    },
    Voice(IncomingVoicePacket),
    Ping {
        packet_id: u16,
    },
    Pong {
        acked_ping_id: u16,
    },
    Ack {
        low_priority: bool,
        acked_packet_id: u16,
    },
}

mod voice;
pub use voice::VoiceReadFailure;

/// Sans-IO TeamSpeak 3 wire codec owning packet encryption, sequence counters,
/// Issue #36 voice rollover recovery, and command fragmentation/reassembly.
pub struct WireCodec {
    cipher: PacketCipher,
    handshake_init_fallback: Option<PacketCipher>,
    client_id: u16,
    encrypt_voice: bool,

    tx_voice: LocalCounter,
    tx_command: LocalCounter,
    tx_command_low: LocalCounter,
    tx_ping: LocalCounter,
    tx_pong: LocalCounter,
    tx_ack: LocalCounter,
    tx_ack_low: LocalCounter,

    rx_command: RemoteReliableCounter,
    rx_command_low: RemoteReliableCounter,
    rx_ack: RemoteReliableCounter,
    rx_ack_low: RemoteReliableCounter,

    rx_voice: VoicePacketCounter,
    rx_whisper: VoicePacketCounter,

    reassemble_command: CommandReassembler,
    reassemble_command_low: CommandReassembler,
}

impl Default for WireCodec {
    fn default() -> Self {
        Self::new()
    }
}

impl WireCodec {
    pub fn new() -> Self {
        Self {
            cipher: PacketCipher::init(),
            handshake_init_fallback: None,
            client_id: 0,
            encrypt_voice: true,
            tx_voice: LocalCounter::new(),
            tx_command: LocalCounter::new(),
            tx_command_low: LocalCounter::new(),
            tx_ping: LocalCounter::new(),
            tx_pong: LocalCounter::new(),
            tx_ack: LocalCounter::new(),
            tx_ack_low: LocalCounter::new(),
            rx_command: RemoteReliableCounter::new(),
            rx_command_low: RemoteReliableCounter::new(),
            rx_ack: RemoteReliableCounter::new(),
            rx_ack_low: RemoteReliableCounter::new(),
            rx_voice: VoicePacketCounter::new(),
            rx_whisper: VoicePacketCounter::new(),
            reassemble_command: CommandReassembler::new(),
            reassemble_command_low: CommandReassembler::new(),
        }
    }

    /// Switches from `InitPacketTransformation` to the negotiated session parameters.
    /// Deliberately preserves packet counters to match TeamSpeak's handshake continuity.
    /// Retains a temporary init-cipher fallback for in-flight `clientek` ACKs until the
    /// first session-encrypted server packet is authenticated or [`Self::clear_handshake_fallback`]
    /// is called.
    pub fn set_secure_parameters(&mut self, params: SecureChannelParameters) {
        if matches!(self.cipher, PacketCipher::Init) {
            self.handshake_init_fallback = Some(PacketCipher::init());
        }
        self.cipher = PacketCipher::session(params);
    }

    /// Disables any temporary pre-session cipher fallback after handshake completion.
    pub fn clear_handshake_fallback(&mut self) {
        self.handshake_init_fallback = None;
    }

    pub fn set_client_id(&mut self, client_id: u16) {
        self.client_id = client_id;
    }

    pub fn client_id(&self) -> u16 {
        self.client_id
    }

    pub fn set_encrypt_voice(&mut self, encrypt: bool) {
        self.encrypt_voice = encrypt;
    }

    pub fn encode_init1(&self, step: &Init1Step) -> Result<Vec<u8>, WireError> {
        let body = step.encode_client_body()?;
        let header = ClientHeader {
            mac: INIT1_MAC,
            packet_id: INIT1_PACKET_ID,
            client_id: 0,
            flags: header_flags::UNENCRYPTED,
            packet_type: PacketType::Init1,
        };
        let mut datagram = Vec::with_capacity(CLIENT_HEADER_LEN + body.len());
        datagram.extend_from_slice(&header.encode());
        datagram.extend_from_slice(&body);
        Ok(datagram)
    }

    /// Encodes an outgoing `COMMAND` (or `COMMAND_LOW`) into one or more encrypted UDP fragments.
    pub fn encode_command(
        &mut self,
        command: &OutgoingCommand,
        low_priority: bool,
    ) -> Result<Vec<EncodedReliableFragment>, WireError> {
        let raw = command.encode().into_bytes();
        let packet_type = if low_priority {
            PacketType::CommandLow
        } else {
            PacketType::Command
        };
        let fragments = fragment_command(&raw, header_flags::NEW_PROTOCOL);
        let mut out = Vec::with_capacity(fragments.len());

        for frag in fragments {
            let (packet_id, generation) = if low_priority {
                self.tx_command_low.next_id_and_gen()
            } else {
                self.tx_command.next_id_and_gen()
            };
            let datagram = self.seal_client_packet(
                packet_type,
                packet_id,
                generation,
                frag.flags,
                &frag.payload,
            )?;
            out.push(EncodedReliableFragment {
                packet_type,
                packet_id,
                datagram,
            });
        }
        Ok(out)
    }

    /// Encodes one outgoing Opus voice packet (or empty end-of-talkspurt marker).
    pub fn encode_voice(
        &mut self,
        codec: VoiceCodec,
        codec_data: &[u8],
    ) -> Result<Vec<u8>, WireError> {
        let (packet_id, generation) = self.tx_voice.next_id_and_gen();
        let body = encode_client_voice_body(packet_id, codec, codec_data);
        if self.encrypt_voice {
            self.seal_client_packet(
                PacketType::Voice,
                packet_id,
                generation,
                header_flags::NONE,
                &body,
            )
        } else {
            let header = ClientHeader {
                mac: self.cipher.fake_mac(),
                packet_id,
                client_id: self.client_id,
                flags: header_flags::UNENCRYPTED,
                packet_type: PacketType::Voice,
            };
            let mut datagram = Vec::with_capacity(CLIENT_HEADER_LEN + body.len());
            datagram.extend_from_slice(&header.encode());
            datagram.extend_from_slice(&body);
            Ok(datagram)
        }
    }

    pub fn encode_ping(&mut self) -> (u16, Vec<u8>) {
        let (packet_id, _gen) = self.tx_ping.next_id_and_gen();
        let header = ClientHeader {
            mac: self.cipher.fake_mac(),
            packet_id,
            client_id: self.client_id,
            flags: header_flags::UNENCRYPTED,
            packet_type: PacketType::Ping,
        };
        (packet_id, header.encode().to_vec())
    }

    pub fn encode_pong(&mut self, ping_packet_id: u16) -> Vec<u8> {
        let (packet_id, _gen) = self.tx_pong.next_id_and_gen();
        let header = ClientHeader {
            mac: self.cipher.fake_mac(),
            packet_id,
            client_id: self.client_id,
            flags: header_flags::UNENCRYPTED,
            packet_type: PacketType::Pong,
        };
        let mut datagram = Vec::with_capacity(CLIENT_HEADER_LEN + 2);
        datagram.extend_from_slice(&header.encode());
        datagram.extend_from_slice(&ping_packet_id.to_be_bytes());
        datagram
    }

    pub fn encode_ack(
        &mut self,
        acked_packet_id: u16,
        low_priority: bool,
    ) -> Result<Vec<u8>, WireError> {
        let (packet_type, (packet_id, generation)) = if low_priority {
            (PacketType::AckLow, self.tx_ack_low.next_id_and_gen())
        } else {
            (PacketType::Ack, self.tx_ack.next_id_and_gen())
        };
        self.seal_client_packet(
            packet_type,
            packet_id,
            generation,
            header_flags::NONE,
            &acked_packet_id.to_be_bytes(),
        )
    }

    fn seal_client_packet(
        &self,
        packet_type: PacketType,
        packet_id: u16,
        generation: u32,
        flags: u8,
        plaintext: &[u8],
    ) -> Result<Vec<u8>, WireError> {
        let mut header = ClientHeader {
            mac: [0u8; 8],
            packet_id,
            client_id: self.client_id,
            flags: flags & !header_flags::UNENCRYPTED,
            packet_type,
        };
        let aad = header.aad_bytes();
        let (mac, ciphertext) = self.cipher.encrypt(
            PacketRole::Client,
            packet_type as u8,
            packet_id,
            generation,
            &aad,
            plaintext,
        )?;
        header.mac = mac;

        let mut out = Vec::with_capacity(CLIENT_HEADER_LEN + ciphertext.len());
        out.extend_from_slice(&header.encode());
        out.extend_from_slice(&ciphertext);
        Ok(out)
    }

    /// Decodes one incoming server-to-client UDP datagram.
    pub fn decode_server_datagram(
        &mut self,
        datagram: &[u8],
    ) -> Result<DecodedServerPacket, WireError> {
        let (header, body) = ServerHeader::split_datagram(datagram)?;
        self.decode_server_packet(header, body)
    }

    pub(crate) fn decode_server_packet(
        &mut self,
        header: ServerHeader,
        body_wire: &[u8],
    ) -> Result<DecodedServerPacket, WireError> {
        let encrypted = (header.flags & header_flags::UNENCRYPTED) == 0;

        if !header.packet_type.is_voice()
            && body_wire.len() > MAX_STANDARD_DATAGRAM - SERVER_HEADER_LEN
        {
            return Err(WireError::InvalidPacket("oversized server datagram"));
        }
        if header.packet_type.must_encrypt() && !encrypted {
            return Err(WireError::InvalidPacket(
                "reliable packet must be encrypted",
            ));
        }
        if (header.flags & header_flags::FRAGMENTED) != 0
            && !header.packet_type.is_splittable()
            && !header.packet_type.is_voice()
        {
            return Err(WireError::InvalidPacket(
                "non-splittable packet marked fragmented",
            ));
        }

        match header.packet_type {
            PacketType::Init1 => {
                if encrypted {
                    return Err(WireError::InvalidPacket("Init1 packet must be unencrypted"));
                }
                Ok(DecodedServerPacket::Init1(Box::new(
                    Init1Step::decode_server_body(body_wire)?,
                )))
            }
            PacketType::Ping => Ok(DecodedServerPacket::Ping {
                packet_id: header.packet_id,
            }),
            PacketType::Pong => {
                if body_wire.len() < 2 {
                    return Err(WireError::InvalidPacket("truncated Pong body"));
                }
                Ok(DecodedServerPacket::Pong {
                    acked_ping_id: u16::from_be_bytes([body_wire[0], body_wire[1]]),
                })
            }
            PacketType::Ack | PacketType::AckLow => {
                let low = header.packet_type == PacketType::AckLow;
                let counter = if low {
                    &mut self.rx_ack_low
                } else {
                    &mut self.rx_ack
                };
                let gen = counter.generation_for(header.packet_id);
                let aad = header.aad_bytes();
                let plaintext = match self.cipher.decrypt(
                    PacketRole::Server,
                    header.packet_type as u8,
                    header.packet_id,
                    gen,
                    &header.mac,
                    &aad,
                    body_wire,
                ) {
                    Ok(plain) => {
                        self.handshake_init_fallback = None;
                        plain
                    }
                    Err(err) => {
                        let Some(fallback) = &self.handshake_init_fallback else {
                            return Err(err.into());
                        };
                        fallback.decrypt(
                            PacketRole::Server,
                            header.packet_type as u8,
                            header.packet_id,
                            gen,
                            &header.mac,
                            &aad,
                            body_wire,
                        )?
                    }
                };
                counter.accept(header.packet_id, gen);
                if plaintext.len() < 2 {
                    return Err(WireError::InvalidPacket("truncated Ack body"));
                }
                Ok(DecodedServerPacket::Ack {
                    low_priority: low,
                    acked_packet_id: u16::from_be_bytes([plaintext[0], plaintext[1]]),
                })
            }
            PacketType::Command | PacketType::CommandLow => {
                let low = header.packet_type == PacketType::CommandLow;
                let counter = if low {
                    &mut self.rx_command_low
                } else {
                    &mut self.rx_command
                };
                let gen = counter.generation_for(header.packet_id);
                let aad = header.aad_bytes();
                let plaintext = self.cipher.decrypt(
                    PacketRole::Server,
                    header.packet_type as u8,
                    header.packet_id,
                    gen,
                    &header.mac,
                    &aad,
                    body_wire,
                )?;
                self.handshake_init_fallback = None;
                counter.accept(header.packet_id, gen);

                let reassembler = if low {
                    &mut self.reassemble_command_low
                } else {
                    &mut self.reassemble_command
                };
                reassembler.push(header.packet_id, gen, header.flags, plaintext)?;

                let mut commands = Vec::new();
                loop {
                    match reassembler.pop_next() {
                        Ok(Some(complete)) => {
                            // Isolate single-command parse/UTF-8 defects so earlier valid commands
                            // in the same contiguous reassembly batch and the ACK are never lost.
                            if let Ok(text) = std::str::from_utf8(&complete) {
                                if let Ok(parsed) = ParsedCommand::parse(text) {
                                    commands.push(parsed);
                                }
                            }
                        }
                        Ok(None) => break,
                        Err(WireError::Crypto(_)) => {
                            // Corrupted QuickLZ payload was already consumed by `pop_next`; skip
                            // that single command instead of dropping earlier valid commands.
                        }
                        Err(fatal) => return Err(fatal),
                    }
                }

                Ok(DecodedServerPacket::Command {
                    packet_type: header.packet_type,
                    ack_packet_id: header.packet_id,
                    commands,
                })
            }
            PacketType::Voice | PacketType::VoiceWhisper => self
                .decode_voice_packet(header, body_wire)
                .map(DecodedServerPacket::Voice),
        }
    }
}
