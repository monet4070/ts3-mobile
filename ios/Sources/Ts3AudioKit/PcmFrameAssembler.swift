import Foundation

/// Converts arbitrary-sized 48 kHz mono Float32 microphone buffers into exact
/// 960-sample (20 ms) Int16 Opus capture frames with RMS metering and talkspurt state.
public struct PcmFrameAssembler: Sendable {
    public let frameSamples: Int
    private var pending: [Int16] = []
    private var inTalkspurt: Bool = false

    public init(frameSamples: Int = Ts3AudioFormat.frameSamples) {
        self.frameSamples = max(120, frameSamples)
        self.pending.reserveCapacity(self.frameSamples * 2)
    }

    public mutating func appendFloatSamples(
        _ samples: UnsafeBufferPointer<Float>,
        transmitting: Bool
    ) -> (frames: [[Int16]], emitEndMarker: Bool, rmsLevel: Float) {
        guard !samples.isEmpty else {
            return ([], false, 0)
        }

        var sumSquares: Double = 0
        for s in samples {
            let clamped = s.isFinite ? max(-1.0, min(1.0, s)) : 0
            sumSquares += Double(clamped * clamped)
        }
        let rms = Float(sqrt(sumSquares / Double(samples.count)))

        guard transmitting else {
            let shouldEnd = inTalkspurt
            inTalkspurt = false
            pending.removeAll(keepingCapacity: true)
            return ([], shouldEnd, rms)
        }

        inTalkspurt = true
        for s in samples {
            let clamped = s.isFinite ? max(-1.0, min(1.0, s)) : 0
            let scaled = (clamped * 32_767.0).rounded()
            pending.append(Int16(max(Float(Int16.min), min(Float(Int16.max), scaled))))
        }

        var frames: [[Int16]] = []
        while pending.count >= frameSamples {
            frames.append(Array(pending.prefix(frameSamples)))
            pending.removeFirst(frameSamples)
        }
        return (frames, false, rms)
    }

    /// Explicitly flushes the end of a talkspurt (e.g. when user releases PTT).
    public mutating func finishTalkspurt() -> Bool {
        pending.removeAll(keepingCapacity: true)
        guard inTalkspurt else { return false }
        inTalkspurt = false
        return true
    }

    public mutating func reset() {
        pending.removeAll(keepingCapacity: true)
        inTalkspurt = false
    }
}
