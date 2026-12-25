// Exercise the connection-local state with a deterministic clock and no socket sleeps.
#[path = "../src/transport/receive_history.rs"]
mod receive_history;

use receive_history::{PendingPings, VoiceHistory};
use std::time::{Duration, Instant};

#[test]
fn only_matching_outstanding_pongs_update_rtt_even_around_wrap() {
    let now = Instant::now();
    let tick = Duration::from_secs(1);
    let mut pings = PendingPings::default();
    for (offset, id) in [65534, 65535, 0, 1].into_iter().enumerate() {
        pings.sent(id, now + tick * offset as u32);
    }
    let arrival = now + tick * 4;
    assert_eq!(pings.acknowledge(2, arrival), None);
    assert_eq!(pings.acknowledge(0, arrival), Some(tick * 2));
    for old in [0, 65535, 65534] {
        assert_eq!(pings.acknowledge(old, arrival), None);
    }
    assert_eq!(pings.acknowledge(1, arrival), Some(tick));

    for id in 2..=34 {
        pings.sent(id, arrival);
    }
    assert_eq!(pings.acknowledge(2, arrival + tick), None);
    assert_eq!(pings.acknowledge(3, arrival + tick), Some(tick));
}

#[test]
fn recent_voice_is_scoped_to_whole_datagrams_and_one_connection() {
    let now = Instant::now();
    let mut recent = VoiceHistory::default();
    let mut packet = [0u8; 20];
    packet[10] = 0x80;
    assert!(recent.is_new(&packet, now));
    for index in [8, 10, 12, 14, 15, 19] {
        let mut other = packet;
        other[index] ^= 1;
        assert!(recent.is_new(&other, now));
        assert!(!recent.is_new(&packet, now));
    }
    assert!(VoiceHistory::default().is_new(&packet, now));
    assert!(!recent.is_new(&packet, now + Duration::from_millis(1999)));
    assert!(!recent.is_new(&packet, now + Duration::from_secs(3)));
    assert!(recent.is_new(&packet, now + Duration::from_secs(5)));
}

#[test]
fn window_evicts_oldest_distinct_packet_without_advancing_on_copies() {
    let now = Instant::now();
    let mut recent = VoiceHistory::default();
    for id in 0..128u8 {
        assert!(recent.is_new(&[id], now));
        assert!(!recent.is_new(&[id], now));
    }
    assert!(!recent.is_new(&[0], now));
    assert!(recent.is_new(&[128], now));
    assert!(recent.is_new(&[1], now));
    assert!(!recent.is_new(&[0], now));
}
