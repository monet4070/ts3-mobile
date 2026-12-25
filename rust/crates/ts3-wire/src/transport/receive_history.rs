//! Bounded, connection-local history. No audio or server addresses are retained.
use std::{
    collections::VecDeque,
    hash::{BuildHasher, RandomState},
    time::{Duration, Instant},
};

const MAX_VOICE_DATAGRAMS: usize = 128;
const VOICE_COPY_WINDOW: Duration = Duration::from_secs(2);
const MAX_PENDING_PINGS: usize = 32;

#[derive(Default)]
pub(super) struct VoiceHistory {
    hasher: RandomState,
    recent: VecDeque<(u64, Instant)>,
}

impl VoiceHistory {
    /// Only call after wire validation. Fingerprint the entire received datagram,
    /// including kind, flags and both sequence and payload bytes. A lower packet
    /// number by itself says nothing about whether audio is still playable.
    pub(super) fn is_new(&mut self, datagram: &[u8], now: Instant) -> bool {
        while self
            .recent
            .front()
            .is_some_and(|(_, at)| now.duration_since(*at) >= VOICE_COPY_WINDOW)
        {
            self.recent.pop_front();
        }

        let key = self.hasher.hash_one(datagram);
        let duplicate = self.recent.iter().position(|(seen, _)| *seen == key);
        if let Some(index) = duplicate {
            // Repeated copies extend suppression, never the connection watchdog.
            self.recent.remove(index);
        } else if self.recent.len() == MAX_VOICE_DATAGRAMS {
            self.recent.pop_front();
        }
        self.recent.push_back((key, now));
        duplicate.is_none()
    }
}

#[derive(Default)]
pub(super) struct PendingPings(VecDeque<(u16, Instant)>);

impl PendingPings {
    pub(super) fn sent(&mut self, id: u16, now: Instant) {
        if self.0.len() == MAX_PENDING_PINGS {
            self.0.pop_front();
        }
        self.0.push_back((id, now));
    }

    /// A newer response supersedes all older probes, including across ID wrap.
    pub(super) fn acknowledge(&mut self, id: u16, now: Instant) -> Option<Duration> {
        let index = self.0.iter().position(|(pending, _)| *pending == id)?;
        let sent_at = self.0[index].1;
        self.0.drain(..=index);
        Some(now.duration_since(sent_at))
    }
}
