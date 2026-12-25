use ts3_crypto::{CryptoError, PacketCipher, PacketRole};

/// Wrapping 16-bit outgoing packet counter paired with a 32-bit generation counter.
#[derive(Debug, Default, Clone)]
pub struct LocalCounter {
    last_id: u16,
    generation: u32,
}

impl LocalCounter {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn next_id_and_gen(&mut self) -> (u16, u32) {
        // TS3j increments before sending. Client sequence zero first appears at rollover.
        let (wrapped_id, overflow) = self.last_id.overflowing_add(1);
        self.last_id = wrapped_id;
        if overflow {
            self.generation = self.generation.saturating_add(1);
        }
        (self.last_id, self.generation)
    }

    pub fn reset(&mut self) {
        self.last_id = 0;
        self.generation = 0;
    }
}

/// Incoming counter for reliable packet types (`COMMAND`, `COMMAND_LOW`, `ACK`, `ACK_LOW`)
/// with a 100-packet generation reorder window.
#[derive(Debug, Default, Clone)]
pub struct RemoteReliableCounter {
    generation: u32,
    highest_id: u16,
    initialized: bool,
}

impl RemoteReliableCounter {
    const REORDER_WINDOW: u32 = 100;

    pub fn new() -> Self {
        Self::default()
    }

    pub fn generation_for(&self, packet_id: u16) -> u32 {
        if !self.initialized {
            return 0;
        }
        if self.generation > 0
            && u32::from(self.highest_id) + 65_536 - u32::from(packet_id) < Self::REORDER_WINDOW
        {
            return self.generation - 1;
        }
        if u32::from(packet_id) + 65_536 - u32::from(self.highest_id) < Self::REORDER_WINDOW {
            return self.generation.saturating_add(1);
        }
        self.generation
    }

    pub fn accept(&mut self, packet_id: u16, generation: u32) {
        if !self.initialized {
            self.initialized = true;
            self.generation = generation;
            self.highest_id = packet_id;
            return;
        }
        if generation > self.generation {
            self.generation = generation;
            self.highest_id = packet_id;
        } else if generation == self.generation && packet_id > self.highest_id {
            self.highest_id = packet_id;
        }
    }

    pub fn reset(&mut self) {
        self.generation = 0;
        self.highest_id = 0;
        self.initialized = false;
    }
}

/// Exact Rust port of TS3 Mobile's Issue #36 `VoicePacketCounter` (`0008-voice-packet-compat.patch`).
///
/// Unreliable audio has no ACK window. Plaintext packet IDs only update `sequence_hint`; only
/// EAX-authenticated packets advance `generation`/`highest_id` or reset the probe cycle.
#[derive(Debug, Clone)]
pub struct VoicePacketCounter {
    probe_slot: u32,
    generation: u32,
    highest_id: u16,
    sequence_hint: Option<u64>,
}

impl Default for VoicePacketCounter {
    fn default() -> Self {
        Self::new()
    }
}

impl VoicePacketCounter {
    const REORDER_WINDOW: u32 = 100;
    const PROBE_PERIOD: u32 = 32;
    const MAX_FORWARD_GAP: u32 = 8;

    pub fn new() -> Self {
        Self {
            probe_slot: 0,
            generation: 0,
            highest_id: 0,
            sequence_hint: None,
        }
    }

    pub fn generation(&self) -> u32 {
        self.generation
    }

    pub fn reset(&mut self) {
        self.probe_slot = 0;
        self.generation = 0;
        self.highest_id = 0;
        self.sequence_hint = None;
    }

    /// Decrypts a voice/whisper packet using bounded candidate generations.
    /// Returns `(authenticated_generation, plaintext)` without mutating state until `accept()`.
    pub fn decrypt(
        &mut self,
        cipher: &PacketCipher,
        packet_type: u8,
        packet_id: u16,
        mac: &[u8; 8],
        header_aad: &[u8],
        ciphertext: &[u8],
    ) -> Result<(u32, Vec<u8>), CryptoError> {
        if let Ok(plain) = cipher.decrypt(
            PacketRole::Server,
            packet_type,
            packet_id,
            self.generation,
            mac,
            header_aad,
            ciphertext,
        ) {
            return Ok((self.generation, plain));
        }

        // Previous generation for late packets inside the 100-packet rollover window.
        if self.generation > 0
            && u32::from(self.highest_id) + 65_536 - u32::from(packet_id) < Self::REORDER_WINDOW
        {
            let prev = self.generation - 1;
            if let Ok(plain) = cipher.decrypt(
                PacketRole::Server,
                packet_type,
                packet_id,
                prev,
                mac,
                header_aad,
                ciphertext,
            ) {
                return Ok((prev, plain));
            }
        }

        // Next generation.
        if let Some(next) = self.generation.checked_add(1) {
            if let Ok(plain) = cipher.decrypt(
                PacketRole::Server,
                packet_type,
                packet_id,
                next,
                mac,
                header_aad,
                ciphertext,
            ) {
                return Ok((next, plain));
            }
        }

        if let Some(resumed) =
            self.recover(cipher, packet_type, packet_id, mac, header_aad, ciphertext)
        {
            return Ok(resumed);
        }

        self.probe_slot = (self.probe_slot + 1) % Self::PROBE_PERIOD;
        Err(CryptoError::AuthenticationFailed)
    }

    fn recover(
        &self,
        cipher: &PacketCipher,
        packet_type: u8,
        packet_id: u16,
        mac: &[u8; 8],
        header_aad: &[u8],
        ciphertext: &[u8],
    ) -> Option<(u32, Vec<u8>)> {
        let hint = self.extend_sequence(packet_id) >> 16;
        let check_hint = hint > u64::from(self.generation) + 1
            && (self.probe_slot < 2 || self.probe_slot.is_multiple_of(8));

        if check_hint {
            for candidate in [Some(hint), hint.checked_add(1), hint.checked_sub(1)]
                .into_iter()
                .flatten()
            {
                if candidate <= u64::from(self.generation) + 1 {
                    continue;
                }
                if let Some(res) = Self::try_candidate(
                    cipher,
                    packet_type,
                    packet_id,
                    candidate,
                    mac,
                    header_aad,
                    ciphertext,
                ) {
                    return Some(res);
                }
            }
        }

        let gap = 2 + self.probe_slot / 3;
        if !self.probe_slot.is_multiple_of(3) || gap > Self::MAX_FORWARD_GAP {
            return None;
        }
        let candidate = u64::from(self.generation) + u64::from(gap);
        if check_hint && candidate.abs_diff(hint) <= 1 {
            return None;
        }
        Self::try_candidate(
            cipher,
            packet_type,
            packet_id,
            candidate,
            mac,
            header_aad,
            ciphertext,
        )
    }

    fn try_candidate(
        cipher: &PacketCipher,
        packet_type: u8,
        packet_id: u16,
        candidate: u64,
        mac: &[u8; 8],
        header_aad: &[u8],
        ciphertext: &[u8],
    ) -> Option<(u32, Vec<u8>)> {
        let gen = u32::try_from(candidate).ok()?;
        cipher
            .decrypt(
                PacketRole::Server,
                packet_type,
                packet_id,
                gen,
                mac,
                header_aad,
                ciphertext,
            )
            .ok()
            .map(|plain| (gen, plain))
    }

    fn extend_sequence(&self, id: u16) -> u64 {
        let Some(hint) = self.sequence_hint else {
            return u64::from(id);
        };
        let delta = id.wrapping_sub(hint as u16) as i16;
        hint.saturating_add(delta.max(0) as u64)
    }

    /// Commits sequence state after the voice body has been parsed cleanly.
    pub fn accept(&mut self, packet_id: u16, generation: u32, encrypted: bool) {
        if !encrypted {
            self.sequence_hint = Some(self.extend_sequence(packet_id));
            return;
        }
        if generation < self.generation {
            return;
        }
        self.probe_slot = 0;
        if generation > self.generation {
            self.generation = generation;
            self.highest_id = packet_id;
        } else {
            self.highest_id = self.highest_id.max(packet_id);
        }
        self.sequence_hint = Some((u64::from(self.generation) << 16) | u64::from(self.highest_id));
    }
}
