use crate::error::WireError;

/// TeamSpeak 3 client `INIT1` version timestamp (`0x0cffd2fe`).
pub const INIT1_VERSION: [u8; 4] = [0x0c, 0xff, 0xd2, 0xfe];
/// Unencrypted `INIT1` pseudo-MAC header bytes.
pub const INIT1_MAC: [u8; 8] = *b"TS3INIT1";
/// Fixed `INIT1` packet ID (`0x0065` = 101).
pub const INIT1_PACKET_ID: u16 = 101;

pub const CLIENT_HEADER_LEN: usize = 13;
pub const SERVER_HEADER_LEN: usize = 11;

/// Packet header flags stored in the upper 4 bits of the type/flags byte.
pub mod header_flags {
    pub const NONE: u8 = 0x00;
    pub const FRAGMENTED: u8 = 0x10;
    pub const NEW_PROTOCOL: u8 = 0x20;
    pub const COMPRESSED: u8 = 0x40;
    pub const UNENCRYPTED: u8 = 0x80;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
#[repr(u8)]
pub enum PacketType {
    Voice = 0,
    VoiceWhisper = 1,
    Command = 2,
    CommandLow = 3,
    Ping = 4,
    Pong = 5,
    Ack = 6,
    AckLow = 7,
    Init1 = 8,
}

impl PacketType {
    pub fn from_nibble(nibble: u8) -> Result<Self, WireError> {
        match nibble & 0x0F {
            0 => Ok(Self::Voice),
            1 => Ok(Self::VoiceWhisper),
            2 => Ok(Self::Command),
            3 => Ok(Self::CommandLow),
            4 => Ok(Self::Ping),
            5 => Ok(Self::Pong),
            6 => Ok(Self::Ack),
            7 => Ok(Self::AckLow),
            8 => Ok(Self::Init1),
            _ => Err(WireError::InvalidPacket("unknown packet type")),
        }
    }

    pub fn must_encrypt(self) -> bool {
        matches!(
            self,
            Self::Command | Self::CommandLow | Self::Ack | Self::AckLow
        )
    }

    pub fn is_voice(self) -> bool {
        matches!(self, Self::Voice | Self::VoiceWhisper)
    }

    pub fn is_splittable(self) -> bool {
        matches!(self, Self::Command | Self::CommandLow)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClientHeader {
    pub mac: [u8; 8],
    pub packet_id: u16,
    pub client_id: u16,
    pub flags: u8,
    pub packet_type: PacketType,
}

impl ClientHeader {
    pub fn aad_bytes(&self) -> [u8; 5] {
        let pid = self.packet_id.to_be_bytes();
        let cid = self.client_id.to_be_bytes();
        let ft = (self.flags & 0xF0) | (self.packet_type as u8 & 0x0F);
        [pid[0], pid[1], cid[0], cid[1], ft]
    }

    pub fn encode(&self) -> [u8; CLIENT_HEADER_LEN] {
        let mut out = [0u8; CLIENT_HEADER_LEN];
        out[..8].copy_from_slice(&self.mac);
        out[8..13].copy_from_slice(&self.aad_bytes());
        out
    }

    pub fn decode(bytes: &[u8]) -> Result<Self, WireError> {
        if bytes.len() < CLIENT_HEADER_LEN {
            return Err(WireError::InvalidPacket(
                "client header shorter than 13 bytes",
            ));
        }
        let mut mac = [0u8; 8];
        mac.copy_from_slice(&bytes[..8]);
        let packet_id = u16::from_be_bytes([bytes[8], bytes[9]]);
        let client_id = u16::from_be_bytes([bytes[10], bytes[11]]);
        let ft = bytes[12];
        Ok(Self {
            mac,
            packet_id,
            client_id,
            flags: ft & 0xF0,
            packet_type: PacketType::from_nibble(ft)?,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ServerHeader {
    pub mac: [u8; 8],
    pub packet_id: u16,
    pub flags: u8,
    pub packet_type: PacketType,
}

impl ServerHeader {
    pub(crate) fn split_datagram(datagram: &[u8]) -> Result<(Self, &[u8]), WireError> {
        let header = Self::decode(datagram)?;
        Ok((header, &datagram[SERVER_HEADER_LEN..]))
    }

    pub fn aad_bytes(&self) -> [u8; 3] {
        let pid = self.packet_id.to_be_bytes();
        let ft = (self.flags & 0xF0) | (self.packet_type as u8 & 0x0F);
        [pid[0], pid[1], ft]
    }

    pub fn encode(&self) -> [u8; SERVER_HEADER_LEN] {
        let mut out = [0u8; SERVER_HEADER_LEN];
        out[..8].copy_from_slice(&self.mac);
        out[8..11].copy_from_slice(&self.aad_bytes());
        out
    }

    pub fn decode(bytes: &[u8]) -> Result<Self, WireError> {
        if bytes.len() < SERVER_HEADER_LEN {
            return Err(WireError::InvalidPacket(
                "server header shorter than 11 bytes",
            ));
        }
        let mut mac = [0u8; 8];
        mac.copy_from_slice(&bytes[..8]);
        let packet_id = u16::from_be_bytes([bytes[8], bytes[9]]);
        let ft = bytes[10];
        Ok(Self {
            mac,
            packet_id,
            flags: ft & 0xF0,
            packet_type: PacketType::from_nibble(ft)?,
        })
    }
}

mod voice;
pub use voice::{
    decode_server_voice_body, encode_client_voice_body, normalize_legacy_opus_voice,
    IncomingVoicePacket, VoiceCodec,
};
pub(crate) use voice::{MAX_BUNDLE_DATAGRAM, SHORT_VOICE_BODY};

#[derive(Clone, PartialEq, Eq)]
pub enum Init1Step {
    Step0 {
        timestamp: u32,
        random: [u8; 4],
    },
    Step1 {
        server_stuff: [u8; 16],
        a0_reversed: [u8; 4],
    },
    Step2 {
        server_stuff: [u8; 16],
        a0_reversed: [u8; 4],
    },
    Step3 {
        x: [u8; 64],
        n: [u8; 64],
        level: u32,
        server_stuff: [u8; 100],
    },
    Step4 {
        x: [u8; 64],
        n: [u8; 64],
        level: u32,
        server_stuff: [u8; 100],
        y: [u8; 64],
        client_iv_command: Vec<u8>,
    },
    Step127,
}

impl std::fmt::Debug for Init1Step {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Step0 { timestamp, .. } => f
                .debug_struct("Init1Step::Step0")
                .field("timestamp", timestamp)
                .finish_non_exhaustive(),
            Self::Step1 { .. } => f.debug_struct("Init1Step::Step1").finish_non_exhaustive(),
            Self::Step2 { .. } => f.debug_struct("Init1Step::Step2").finish_non_exhaustive(),
            Self::Step3 { level, .. } => f
                .debug_struct("Init1Step::Step3")
                .field("level", level)
                .finish_non_exhaustive(),
            Self::Step4 {
                level,
                client_iv_command,
                ..
            } => f
                .debug_struct("Init1Step::Step4")
                .field("level", level)
                .field("client_iv_command_len", &client_iv_command.len())
                .finish_non_exhaustive(),
            Self::Step127 => f.write_str("Init1Step::Step127"),
        }
    }
}

impl Init1Step {
    /// Encodes a client-to-server `INIT1` body (prefixed with 4-byte `INIT1_VERSION` + 1-byte step).
    pub fn encode_client_body(&self) -> Result<Vec<u8>, WireError> {
        let mut out = Vec::new();
        out.extend_from_slice(&INIT1_VERSION);
        match self {
            Self::Step0 { timestamp, random } => {
                out.push(0);
                out.extend_from_slice(&timestamp.to_be_bytes());
                out.extend_from_slice(random);
                out.extend_from_slice(&[0u8; 8]);
            }
            Self::Step2 {
                server_stuff,
                a0_reversed,
            } => {
                out.push(2);
                out.extend_from_slice(server_stuff);
                out.extend_from_slice(a0_reversed);
            }
            Self::Step4 {
                x,
                n,
                level,
                server_stuff,
                y,
                client_iv_command,
            } => {
                out.push(4);
                out.extend_from_slice(x);
                out.extend_from_slice(n);
                out.extend_from_slice(&level.to_be_bytes());
                out.extend_from_slice(server_stuff);
                out.extend_from_slice(y);
                out.extend_from_slice(client_iv_command);
            }
            _ => {
                return Err(WireError::InvalidPacket(
                    "attempted to encode server Init1 step as client",
                ))
            }
        }
        Ok(out)
    }

    /// Decodes a server-to-client `INIT1` body (starts directly with 1-byte step number).
    pub fn decode_server_body(body: &[u8]) -> Result<Self, WireError> {
        if body.is_empty() {
            return Err(WireError::InvalidPacket("empty Init1 body"));
        }
        match body[0] {
            1 => {
                if body.len() < 21 {
                    return Err(WireError::InvalidPacket("truncated Init1 Step1 body"));
                }
                let mut server_stuff = [0u8; 16];
                let mut a0_reversed = [0u8; 4];
                server_stuff.copy_from_slice(&body[1..17]);
                a0_reversed.copy_from_slice(&body[17..21]);
                Ok(Self::Step1 {
                    server_stuff,
                    a0_reversed,
                })
            }
            3 => {
                if body.len() < 233 {
                    return Err(WireError::InvalidPacket("truncated Init1 Step3 body"));
                }
                let mut x = [0u8; 64];
                let mut n = [0u8; 64];
                let mut server_stuff = [0u8; 100];
                x.copy_from_slice(&body[1..65]);
                n.copy_from_slice(&body[65..129]);
                let level = u32::from_be_bytes([body[129], body[130], body[131], body[132]]);
                server_stuff.copy_from_slice(&body[133..233]);
                Ok(Self::Step3 {
                    x,
                    n,
                    level,
                    server_stuff,
                })
            }
            127 => Ok(Self::Step127),
            _ => Err(WireError::InvalidPacket("unexpected server Init1 step")),
        }
    }
}
