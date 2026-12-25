use super::{TransportEvent, TransportStats, EVENT_CONTROL_RESERVE};
use crate::{IncomingVoicePacket, VoiceReadFailure, WireError};
use tokio::sync::mpsc;

pub(super) fn dispatch(
    packet: IncomingVoicePacket,
    flags: u8,
    events: &mpsc::Sender<TransportEvent>,
) {
    packet.dispatch_frames(flags, |frame| {
        if events.capacity() > EVENT_CONTROL_RESERVE {
            let _ = events.try_send(TransportEvent::Voice(frame));
        }
    });
}

pub(super) fn report_failure(
    error: &WireError,
    events: &mpsc::Sender<TransportEvent>,
    stats: &TransportStats,
) {
    stats.record_voice_read_failure();
    if events.capacity() > EVENT_CONTROL_RESERVE {
        let reason = VoiceReadFailure::decode_error_reason(error);
        let _ = events.try_send(TransportEvent::VoiceReadFailure { reason });
    }
}
