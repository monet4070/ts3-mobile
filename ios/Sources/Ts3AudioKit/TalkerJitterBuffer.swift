import Foundation

/// Per-speaker receive queue with sequence ordering, deduplication, adaptive jitter
/// buffering, in-band FEC / bounded PLC recovery, and clean end-of-talkspurt fade-out.
public final class TalkerJitterBuffer {
    private struct QueuedPacket {
        let sequence: Int64
        let arrivalNanos: UInt64
        let payload: Data
        let info: OpusPacketInfo
        let isEndMarker: Bool
    }

    private let policy: ReceivePolicy
    private let decoder: OpusVoiceDecoder
    private var unwrapper = PacketSequenceUnwrapper()
    private var jitter: AdaptiveJitterDelay

    private var queue: [QueuedPacket] = []
    private var seenSequences: [Int64] = []
    private var seenSet: Set<Int64> = []
    private var pcmFifo: [Int16] = []

    // Also serves as the lower bound while re-priming. Concealed frames and
    // completed talkspurts must not be played again when late packets arrive.
    private var nextPlaySequence: Int64?
    private var priming: Bool = true
    private var firstQueuedNanos: UInt64 = 0
    private var lastFrameSamples: Int = Ts3AudioFormat.frameSamples
    private var consecutivePlcSamples: Int = 0
    private var queuedBytes: Int = 0
    private var pendingEndFade: Bool = false

    public private(set) var lastActivityNanos: UInt64 = 0
    public private(set) var packetsReceived: UInt64 = 0
    public private(set) var packetsLate: UInt64 = 0
    public private(set) var packetsDuplicate: UInt64 = 0
    public private(set) var plcFramesGenerated: UInt64 = 0
    public private(set) var fecFramesRecovered: UInt64 = 0

    public var bufferedBytes: Int { queuedBytes }
    public var targetDelayMs: Int { jitter.targetMs }

    public init(policy: ReceivePolicy = ReceivePolicy()) throws {
        self.policy = policy
        self.decoder = try OpusVoiceDecoder()
        self.jitter = AdaptiveJitterDelay(policy: policy)
    }

    public func enqueue(packetId: UInt16, payload: Data, arrivalNanos: UInt64) -> Int {
        guard payload.count <= ReceivePolicy.maxPacketBytes else { return 0 }
        let info: OpusPacketInfo
        let isEndMarker = payload.isEmpty
        if isEndMarker {
            info = OpusPacketInfo(samples: 0, timingUncertain: true)
        } else {
            guard let parsed = try? OpusInfo.inspectPacket(payload) else { return 0 }
            info = parsed
        }

        // The render loop may have been suspended during the idle eviction period.
        if !seenSet.isEmpty && isIdle(nowNanos: arrivalNanos) {
            reset()
        }
        let sequence = unwrapper.unwrap(packetId)
        if seenSet.contains(sequence) {
            packetsDuplicate += 1
            return 0
        }
        if let expected = nextPlaySequence, sequence < expected {
            packetsLate += 1
            jitter.noteLate()
            return 0
        }

        if !isEndMarker {
            jitter.observe(sequence: sequence, arrivalNanos: arrivalNanos, info: info)
        }

        lastActivityNanos = max(lastActivityNanos, arrivalNanos)
        recordSeen(sequence)
        packetsReceived += 1

        if queue.isEmpty && priming {
            firstQueuedNanos = arrivalNanos
        }
        let item = QueuedPacket(
            sequence: sequence,
            arrivalNanos: arrivalNanos,
            payload: payload,
            info: info,
            isEndMarker: isEndMarker
        )
        insertOrdered(item)
        queuedBytes += payload.count

        var evictedBytes = 0
        while queue.count > ReceivePolicy.maxClientPackets
            || queuedBytes > ReceivePolicy.maxClientBytes
        {
            let dropped = queue.removeFirst()
            queuedBytes -= dropped.payload.count
            evictedBytes += dropped.payload.count
            if let next = nextPlaySequence, dropped.sequence >= next {
                nextPlaySequence = dropped.sequence + 1
            }
        }
        return payload.count - evictedBytes
    }

    /// Pulls `sampleCount` PCM samples (typically 960 = 20 ms at 48 kHz) or returns `nil` when silent.
    public func pullSamples(count sampleCount: Int, nowNanos: UInt64) -> [Int16]? {
        guard sampleCount > 0 else { return nil }

        if priming {
            if !shouldExitPriming(nowNanos: nowNanos) {
                return nil
            }
            priming = false
            nextPlaySequence = queue.first?.sequence
            consecutivePlcSamples = 0
        }

        while pcmFifo.count < sampleCount {
            if !decodeNextStep() {
                break
            }
        }

        guard !pcmFifo.isEmpty else {
            return nil
        }

        let take = min(sampleCount, pcmFifo.count)
        var out = Array(pcmFifo.prefix(take))
        pcmFifo.removeFirst(take)
        if pendingEndFade && pcmFifo.isEmpty {
            applyFadeOut(&out)
            pendingEndFade = false
        }
        if out.count < sampleCount {
            out.append(contentsOf: repeatElement(Int16(0), count: sampleCount - out.count))
        }
        return out
    }

    public func isIdle(nowNanos: UInt64) -> Bool {
        queue.isEmpty && pcmFifo.isEmpty && nowNanos >= lastActivityNanos
            && (nowNanos - lastActivityNanos) >= ReceivePolicy.talkerIdleNanos
    }

    public func reset() {
        queue.removeAll(keepingCapacity: true)
        pcmFifo.removeAll(keepingCapacity: true)
        seenSequences.removeAll(keepingCapacity: true)
        seenSet.removeAll(keepingCapacity: true)
        queuedBytes = 0
        nextPlaySequence = nil
        lastFrameSamples = Ts3AudioFormat.frameSamples
        lastActivityNanos = 0
        priming = true
        consecutivePlcSamples = 0
        pendingEndFade = false
        unwrapper.reset()
        jitter.discontinuity()
        try? decoder.reset()
    }

    private func shouldExitPriming(nowNanos: UInt64) -> Bool {
        guard let first = queue.first else { return false }
        let targetNanos = UInt64(max(jitter.targetMs, Ts3AudioFormat.frameDurationMs)) * 1_000_000
        if nowNanos >= firstQueuedNanos && nowNanos - firstQueuedNanos >= targetNanos {
            return true
        }
        // A reordered end marker can precede all the audio in a short talkspurt.
        guard !first.isEndMarker else { return false }
        if queue.contains(where: { $0.isEndMarker }) {
            return true
        }
        let targetSamples = max(
            Ts3AudioFormat.frameSamples, (jitter.targetMs * Ts3AudioFormat.sampleRate) / 1_000)
        return queue.reduce(0) { $0 + $1.info.samples } >= targetSamples
    }

    private func decodeNextStep() -> Bool {
        guard let expected = nextPlaySequence else {
            return false
        }

        // Drop any stale packets older than expected.
        while let head = queue.first, head.sequence < expected {
            queue.removeFirst()
            queuedBytes -= head.payload.count
        }

        if let head = queue.first, head.sequence == expected {
            queue.removeFirst()
            queuedBytes -= head.payload.count
            nextPlaySequence = expected + 1

            if head.isEndMarker {
                finishTalkspurt()
                return false
            }

            if let decoded = try? decoder.decode(head.payload, frameSize: head.info.samples) {
                lastFrameSamples = decoded.count
                consecutivePlcSamples = 0
                appendPcm(decoded)
                return true
            }
            return false
        }

        // Packet `expected` is missing. Check if `expected + 1` has in-band LBRR FEC.
        if let next = queue.first, next.sequence == expected + 1, !next.isEndMarker,
            next.info.hasFec,
            next.info.samples == lastFrameSamples,
            lastFrameSamples == 480 || lastFrameSamples == 960,
            let recovered = try? decoder.decodeFec(next.payload, frameSize: lastFrameSamples)
        {
            fecFramesRecovered += 1
            consecutivePlcSamples = 0
            nextPlaySequence = expected + 1
            appendPcm(recovered)
            return true
        }

        // Fall back to bounded Opus PLC up to MAX_PLC_SAMPLES (60 ms), then fade out cleanly.
        if consecutivePlcSamples < ReceivePolicy.maxPlcSamples {
            let stepSamples = min(
                lastFrameSamples, ReceivePolicy.maxPlcSamples - consecutivePlcSamples)
            if let concealed = try? decoder.decodePlc(frameSize: stepSamples) {
                plcFramesGenerated += 1
                consecutivePlcSamples += concealed.count
                nextPlaySequence = expected + 1
                var samples = concealed
                if consecutivePlcSamples >= ReceivePolicy.maxPlcSamples {
                    applyFadeOut(&samples)
                }
                appendPcm(samples)
                return true
            }
        }

        // The last PLC step already faded the audio.
        finishTalkspurt(fade: false)
        return false
    }

    private func finishTalkspurt(fade: Bool = true) {
        priming = true
        firstQueuedNanos = queue.lazy.map(\.arrivalNanos).min() ?? 0
        consecutivePlcSamples = 0
        pendingEndFade = fade && !pcmFifo.isEmpty
        jitter.discontinuity()
        try? decoder.reset()
    }

    private func appendPcm(_ samples: [Int16]) {
        pcmFifo.append(contentsOf: samples)
        if pcmFifo.count > ReceivePolicy.maxClientSamples {
            pcmFifo.removeFirst(pcmFifo.count - ReceivePolicy.maxClientSamples)
        }
    }

    private func insertOrdered(_ item: QueuedPacket) {
        if let last = queue.last, last.sequence < item.sequence {
            queue.append(item)
            return
        }
        let idx = queue.firstIndex { $0.sequence > item.sequence } ?? queue.endIndex
        queue.insert(item, at: idx)
    }

    private func recordSeen(_ sequence: Int64) {
        seenSet.insert(sequence)
        seenSequences.append(sequence)
        if seenSequences.count > ReceivePolicy.deduplicationHistoryPackets {
            let oldest = seenSequences.removeFirst()
            seenSet.remove(oldest)
        }
    }

    private func applyFadeOut(_ samples: inout [Int16]) {
        let fadeLen = min(ReceivePolicy.fadeSamples, samples.count)
        guard fadeLen > 0 else { return }
        let start = samples.count - fadeLen
        for i in 0..<fadeLen {
            let scale = Float(fadeLen - 1 - i) / Float(fadeLen)
            samples[start + i] = Int16((Float(samples[start + i]) * scale).rounded())
        }
    }
}
