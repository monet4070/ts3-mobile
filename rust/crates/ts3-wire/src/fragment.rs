use std::collections::BTreeMap;

use ts3_crypto::quicklz_decompress;

use crate::{error::WireError, packet::header_flags};

/// Standard TeamSpeak 3 maximum command fragment payload (500B UDP budget - 13B client header).
pub const MAX_COMMAND_FRAGMENT_BYTES: usize = 487;
/// Safety cap on reassembled or QuickLZ-decompressed incoming command payloads (2 MiB).
pub const MAX_REASSEMBLED_COMMAND_BYTES: usize = 2 * 1024 * 1024;
/// Maximum buffered out-of-order incoming command packets before rejecting stalls.
const MAX_BUFFERED_FRAGMENTS: usize = 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutgoingFragment {
    pub flags: u8,
    pub payload: Vec<u8>,
}

/// Splits an outgoing command payload into TS3 fragments using the `FRAGMENTED` (`0x10`) toggle
/// on the first and last fragments.
pub fn fragment_command(payload: &[u8], base_flags: u8) -> Vec<OutgoingFragment> {
    if payload.len() <= MAX_COMMAND_FRAGMENT_BYTES {
        return vec![OutgoingFragment {
            flags: base_flags & !header_flags::FRAGMENTED,
            payload: payload.to_vec(),
        }];
    }

    let chunks: Vec<&[u8]> = payload.chunks(MAX_COMMAND_FRAGMENT_BYTES).collect();
    let last_idx = chunks.len() - 1;
    chunks
        .into_iter()
        .enumerate()
        .map(|(idx, chunk)| {
            let is_boundary = idx == 0 || idx == last_idx;
            let flags = if is_boundary {
                base_flags | header_flags::FRAGMENTED
            } else {
                base_flags & !header_flags::FRAGMENTED
            };
            OutgoingFragment {
                flags,
                payload: chunk.to_vec(),
            }
        })
        .collect()
}

#[derive(Debug, Clone)]
struct BufferedPacket {
    flags: u8,
    payload: Vec<u8>,
}

/// Reorders and reassembles incoming `COMMAND` / `COMMAND_LOW` fragments by full 48-bit sequence
/// `(generation << 16) | packet_id` and transparently QuickLZ-decompresses compressed commands.
#[derive(Debug, Default)]
pub struct CommandReassembler {
    next_seq: u64,
    buffer: BTreeMap<u64, BufferedPacket>,
}

impl CommandReassembler {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn reset(&mut self) {
        self.next_seq = 0;
        self.buffer.clear();
    }

    /// Inserts a decrypted incoming command packet. Duplicate or already-delivered sequences are ignored.
    pub fn push(
        &mut self,
        packet_id: u16,
        generation: u32,
        flags: u8,
        payload: Vec<u8>,
    ) -> Result<(), WireError> {
        let seq = (u64::from(generation) << 16) | u64::from(packet_id);
        if seq < self.next_seq {
            return Ok(());
        }
        if self.buffer.len() >= MAX_BUFFERED_FRAGMENTS && !self.buffer.contains_key(&seq) {
            return Err(WireError::Protocol(
                "command reassembly buffer overflow".into(),
            ));
        }
        self.buffer
            .entry(seq)
            .or_insert(BufferedPacket { flags, payload });
        Ok(())
    }

    /// Pops the next complete in-order command payload (reassembled and QuickLZ-decompressed if needed).
    pub fn pop_next(&mut self) -> Result<Option<Vec<u8>>, WireError> {
        let first = match self.buffer.get(&self.next_seq) {
            Some(pkt) => pkt,
            None => return Ok(None),
        };

        let is_fragmented = (first.flags & header_flags::FRAGMENTED) != 0;
        let is_compressed = (first.flags & header_flags::COMPRESSED) != 0;

        if !is_fragmented {
            let pkt = self.buffer.remove(&self.next_seq).expect("checked present");
            self.next_seq += 1;
            return finish_payload(pkt.payload, is_compressed).map(Some);
        }

        // Scan forward for the closing FRAGMENTED toggle with no sequence gaps.
        let mut cursor = self.next_seq + 1;
        let mut total_bytes = first.payload.len();
        let end_seq = loop {
            let Some(pkt) = self.buffer.get(&cursor) else {
                return Ok(None);
            };
            total_bytes = total_bytes
                .checked_add(pkt.payload.len())
                .ok_or_else(|| WireError::Protocol("fragment total length overflow".into()))?;
            if total_bytes > MAX_REASSEMBLED_COMMAND_BYTES {
                return Err(WireError::Protocol(
                    "reassembled command exceeds limit".into(),
                ));
            }
            if (pkt.flags & header_flags::FRAGMENTED) != 0 {
                break cursor;
            }
            cursor += 1;
        };

        let mut combined = Vec::with_capacity(total_bytes);
        for seq in self.next_seq..=end_seq {
            let pkt = self.buffer.remove(&seq).expect("scanned contiguous run");
            combined.extend_from_slice(&pkt.payload);
        }
        self.next_seq = end_seq + 1;
        finish_payload(combined, is_compressed).map(Some)
    }
}

fn finish_payload(payload: Vec<u8>, compressed: bool) -> Result<Vec<u8>, WireError> {
    if compressed {
        Ok(quicklz_decompress(&payload, MAX_REASSEMBLED_COMMAND_BYTES)?)
    } else {
        Ok(payload)
    }
}
