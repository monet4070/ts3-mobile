use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};

const NO_RTT_SENTINEL: u32 = u32::MAX;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct TransportDiagnostics {
    pub rtt_ms: Option<u32>,
    pub packets_sent: u64,
    pub packets_received: u64,
    pub command_retransmits: u64,
    pub voice_packets_sent: u64,
    pub voice_packets_received: u64,
    pub voice_read_failures: u64,
    pub remote_is_ipv6: bool,
}

pub(super) struct TransportStats {
    rtt_ms: AtomicU32,
    packets_sent: AtomicU64,
    packets_received: AtomicU64,
    command_retransmits: AtomicU64,
    voice_packets_sent: AtomicU64,
    voice_packets_received: AtomicU64,
    voice_read_failures: AtomicU64,
    remote_is_ipv6: bool,
}

impl TransportStats {
    pub(super) fn new(remote_is_ipv6: bool) -> Self {
        Self {
            rtt_ms: AtomicU32::new(NO_RTT_SENTINEL),
            packets_sent: AtomicU64::new(0),
            packets_received: AtomicU64::new(0),
            command_retransmits: AtomicU64::new(0),
            voice_packets_sent: AtomicU64::new(0),
            voice_packets_received: AtomicU64::new(0),
            voice_read_failures: AtomicU64::new(0),
            remote_is_ipv6,
        }
    }

    pub(super) fn set_rtt_ms(&self, ms: u32) {
        self.rtt_ms
            .store(ms.min(NO_RTT_SENTINEL - 1), Ordering::Relaxed);
    }

    pub(super) fn record_sent(&self) {
        self.packets_sent.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn record_received(&self) {
        self.packets_received.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn record_command_retransmit(&self) {
        self.command_retransmits.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn record_voice_sent(&self) {
        self.voice_packets_sent.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn record_voice_received(&self) {
        self.voice_packets_received.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn record_voice_read_failure(&self) {
        self.voice_read_failures.fetch_add(1, Ordering::Relaxed);
    }

    pub(super) fn snapshot(&self) -> TransportDiagnostics {
        let raw_rtt = self.rtt_ms.load(Ordering::Relaxed);
        TransportDiagnostics {
            rtt_ms: (raw_rtt != NO_RTT_SENTINEL).then_some(raw_rtt),
            packets_sent: self.packets_sent.load(Ordering::Relaxed),
            packets_received: self.packets_received.load(Ordering::Relaxed),
            command_retransmits: self.command_retransmits.load(Ordering::Relaxed),
            voice_packets_sent: self.voice_packets_sent.load(Ordering::Relaxed),
            voice_packets_received: self.voice_packets_received.load(Ordering::Relaxed),
            voice_read_failures: self.voice_read_failures.load(Ordering::Relaxed),
            remote_is_ipv6: self.remote_is_ipv6,
        }
    }
}
