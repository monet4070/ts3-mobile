pub mod codec;
pub mod counters;
mod datagram;
pub mod error;
pub mod escape;
pub mod fragment;
mod handshake;
pub mod packet;
pub mod transport;

pub use codec::{DecodedServerPacket, EncodedReliableFragment, VoiceReadFailure, WireCodec};
pub use counters::{LocalCounter, RemoteReliableCounter, VoicePacketCounter};
pub use error::WireError;
pub use escape::{escape_ts3, unescape_ts3, CommandRow, OutgoingCommand, ParsedCommand};
pub use fragment::{
    fragment_command, CommandReassembler, OutgoingFragment, MAX_COMMAND_FRAGMENT_BYTES,
    MAX_REASSEMBLED_COMMAND_BYTES,
};
pub use packet::{
    decode_server_voice_body, encode_client_voice_body, header_flags, normalize_legacy_opus_voice,
    ClientHeader, IncomingVoicePacket, Init1Step, PacketType, ServerHeader, VoiceCodec,
    CLIENT_HEADER_LEN, INIT1_MAC, INIT1_PACKET_ID, INIT1_VERSION, SERVER_HEADER_LEN,
};
pub use transport::{HandshakeConfig, TransportDiagnostics, TransportEvent, WireTransport};
