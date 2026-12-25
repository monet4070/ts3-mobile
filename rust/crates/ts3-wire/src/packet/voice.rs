use super::{header_flags, WireError, SERVER_HEADER_LEN};

const SERVER_VOICE_FIELDS: usize = 5;
pub(crate) const SHORT_VOICE_BODY: &str = "server voice body shorter than 5 bytes";
const MAX_BUNDLE_SEGMENTS: u8 = 4;
const MAX_FRAME_BYTES: usize = 1275;
// Outer header, inner sequence / client / codec, count, TOC + payload per segment, trailer.
pub(crate) const MAX_BUNDLE_DATAGRAM: usize = SERVER_HEADER_LEN
    + SERVER_VOICE_FIELDS
    + 1
    + MAX_BUNDLE_SEGMENTS as usize * (1 + MAX_FRAME_BYTES)
    + 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum VoiceCodec {
    SpeexNarrowband = 0,
    SpeexWideband = 1,
    SpeexUltraWideband = 2,
    CeltMono = 3,
    OpusVoice = 4,
    OpusMusic = 5,
    Unknown = 255,
}

impl VoiceCodec {
    pub fn from_byte(b: u8) -> Self {
        match b {
            0 => Self::SpeexNarrowband,
            1 => Self::SpeexWideband,
            2 => Self::SpeexUltraWideband,
            3 => Self::CeltMono,
            4 => Self::OpusVoice,
            5 => Self::OpusMusic,
            _ => Self::Unknown,
        }
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct IncomingVoicePacket {
    pub packet_id: u16,
    pub client_id: u16,
    pub codec: VoiceCodec,
    pub codec_data: Vec<u8>,
    pub is_whisper: bool,
}

impl std::fmt::Debug for IncomingVoicePacket {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("IncomingVoicePacket")
            .field("codec", &self.codec)
            .field("encoded_len", &self.codec_data.len())
            .field("is_whisper", &self.is_whisper)
            .finish_non_exhaustive()
    }
}

/// Decodes one checked server voice body, removing the optional trailer once.
/// A recognized bundle retains its count byte. Use [IncomingVoicePacket::dispatch_frames]
/// with the same header flags to deliver separate Opus frames.
pub fn decode_server_voice_body(
    flags: u8,
    is_whisper: bool,
    body: &[u8],
) -> Result<IncomingVoicePacket, WireError> {
    if body.len() < SERVER_VOICE_FIELDS {
        return Err(WireError::InvalidPacket(SHORT_VOICE_BODY));
    }
    let packet_id = u16::from_be_bytes([body[0], body[1]]);
    let client_id = u16::from_be_bytes([body[2], body[3]]);
    let codec = VoiceCodec::from_byte(body[4]);

    let rest = &body[SERVER_VOICE_FIELDS..];
    let has_compressed_trailer = (flags & header_flags::COMPRESSED) != 0 && !rest.is_empty();
    let payload_len = if has_compressed_trailer {
        rest.len() - 1
    } else {
        rest.len()
    };
    let mut codec_data = rest[..payload_len].to_vec();

    if !is_whisper && codec == VoiceCodec::OpusVoice {
        normalize_legacy_opus_voice(flags, &mut codec_data);
    }

    Ok(IncomingVoicePacket {
        packet_id,
        client_id,
        codec,
        codec_data,
        is_whisper,
    })
}

/// Encodes a client-to-server `VOICE` (0) body: `[packet_id: u16 BE][codec: u8][codec_data...]`.
pub fn encode_client_voice_body(packet_id: u16, codec: VoiceCodec, codec_data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(3 + codec_data.len());
    out.extend_from_slice(&packet_id.to_be_bytes());
    out.push(codec as u8);
    out.extend_from_slice(codec_data);
    out
}

const PACKING_MASK: u8 = 0x03;
const LEGACY_FLAGS: u8 =
    header_flags::FRAGMENTED | header_flags::COMPRESSED | header_flags::UNENCRYPTED;

fn legacy_voice_flags(flags: u8) -> bool {
    flags & header_flags::FRAGMENTED != 0 && flags & !LEGACY_FLAGS == 0
}

fn mono_20ms(toc: u8) -> bool {
    matches!(
        toc & !PACKING_MASK,
        0x08 | 0x28 | 0x48 | 0x68 | 0x78 | 0x98 | 0xb8 | 0xd8 | 0xf8
    )
}

/// Check the entire bundle before the first callback. Each segment has its own
/// matching single-frame TOC. A different shape falls back to the single-packet path.
fn bundle_width(payload: &[u8]) -> Option<usize> {
    let (&count, audio) = payload.split_first()?;
    if !(2..=MAX_BUNDLE_SEGMENTS).contains(&count)
        || !audio.len().is_multiple_of(usize::from(count))
    {
        return None;
    }
    let width = audio.len() / usize::from(count);
    if !(3..=MAX_FRAME_BYTES + 1).contains(&width) {
        return None;
    }
    let toc = audio[0];
    (toc & PACKING_MASK == 0
        && mono_20ms(toc)
        && audio.chunks_exact(width).all(|segment| segment[0] == toc))
    .then_some(width)
}

impl IncomingVoicePacket {
    pub(crate) fn legacy_bundle_width(&self, flags: u8) -> Option<usize> {
        if self.is_whisper || self.codec != VoiceCodec::OpusVoice || !legacy_voice_flags(flags) {
            return None;
        }
        bundle_width(&self.codec_data)
    }

    /// Delivers one ordinary packet or 2–4 independent frames from a legacy
    /// Android bundle. Pass the original server header flags, without the type nibble.
    pub fn dispatch_frames(self, flags: u8, mut deliver: impl FnMut(Self)) {
        if let Some(width) = self.legacy_bundle_width(flags) {
            for (offset, segment) in self.codec_data[1..].chunks_exact(width).enumerate() {
                deliver(Self {
                    packet_id: self.packet_id.wrapping_add(offset as u16),
                    codec_data: segment.to_vec(),
                    ..self
                });
            }
            return;
        }
        deliver(self);
    }
}

/// Preserve valid bundles, including count 4 whose low bits look like a single
/// frame. Otherwise apply the legacy single-frame prefix rule from QA-v4.1.
pub fn normalize_legacy_opus_voice(flags: u8, codec_data: &mut Vec<u8>) {
    if !legacy_voice_flags(flags) || bundle_width(codec_data).is_some() {
        return;
    }
    let [prefix, toc, rest @ ..] = codec_data.as_slice() else {
        return;
    };
    if prefix & PACKING_MASK == 0 || !mono_20ms(*toc) {
        return;
    }
    let single = match toc & PACKING_MASK {
        0 => rest.len() <= MAX_FRAME_BYTES,
        3 => rest.first().is_some_and(|count| count & 0x3f == 1),
        _ => false,
    };
    // A valid two-frame CELT VBR packet can have a length byte resembling a mono TOC.
    let celt_pair = prefix & (0x80 | PACKING_MASK) == 0x82
        && rest
            .len()
            .checked_sub(usize::from(*toc))
            .is_some_and(|len| len <= MAX_FRAME_BYTES);
    if single && !celt_pair {
        codec_data.remove(0);
    }
}
