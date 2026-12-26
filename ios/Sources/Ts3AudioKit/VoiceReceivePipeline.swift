import Foundation

public struct VoiceReceiveStats: Equatable, Sendable {
    public let trackedSpeakers: Int
    public let activeSpeakerIds: Set<Int32>
    public let packetsEnqueued: UInt64
    public let packetsDroppedBudget: UInt64
    public let plcFrames: UInt64
    public let fecFrames: UInt64
}

/// Lock-serialized multi-speaker receive pipeline safe for concurrent FFI callback
/// pushes. A dedicated non-real-time producer mixes frames into a lock-free SPSC
/// ring; the real-time `AVAudioSourceNode` callback only consumes that ring.
public final class VoiceReceivePipeline: @unchecked Sendable {
    private let lock = NSLock()
    private let policy: ReceivePolicy
    private var talkers: [Int32: TalkerJitterBuffer] = [:]
    private var gains: [Int32: Float] = [:]
    private var muted: Set<Int32> = []
    private var prioritySpeakers: Set<Int32> = []
    private var priorityDuckingEnabled: Bool = true
    private var outputMuted: Bool = false
    private var mixer = ParticipantGainMixer()
    private var totalBufferedBytes: Int = 0
    private var packetsEnqueued: UInt64 = 0
    private var packetsDroppedBudget: UInt64 = 0
    private var activeSpeakerIds: Set<Int32> = []
    private let realtimeRing = SpscAudioRingBuffer(capacity: RealtimeAudioCapacity.samples)

    public init(policy: ReceivePolicy = ReceivePolicy()) {
        self.policy = policy
    }

    public func enqueue(
        clientId: Int32,
        packetId: UInt16,
        encodedData: Data,
        arrivalNanos: UInt64 = DispatchTime.now().uptimeNanoseconds
    ) {
        lock.lock()
        defer { lock.unlock() }

        guard !outputMuted else { return }
        guard encodedData.count <= ReceivePolicy.maxPacketBytes else {
            packetsDroppedBudget += 1
            return
        }
        if totalBufferedBytes + encodedData.count > ReceivePolicy.maxGlobalBytes {
            evictIdleLocked(nowNanos: arrivalNanos)
            if totalBufferedBytes + encodedData.count > ReceivePolicy.maxGlobalBytes {
                packetsDroppedBudget += 1
                return
            }
        }

        let talker: TalkerJitterBuffer
        if let existing = talkers[clientId] {
            talker = existing
        } else {
            if talkers.count >= ReceivePolicy.maxTrackedClients {
                evictIdleLocked(nowNanos: arrivalNanos)
                if talkers.count >= ReceivePolicy.maxTrackedClients {
                    packetsDroppedBudget += 1
                    return
                }
            }
            guard let created = try? TalkerJitterBuffer(policy: policy) else {
                return
            }
            talkers[clientId] = created
            talker = created
        }

        let deltaBytes = talker.enqueue(packetId: packetId, payload: encodedData, arrivalNanos: arrivalNanos)
        totalBufferedBytes = max(0, totalBufferedBytes + deltaBytes)
        packetsEnqueued += 1
    }

    public func setGain(clientId: Int32, gain: Float) {
        lock.lock()
        defer { lock.unlock() }
        gains[clientId] = max(0, min(2.0, gain.isFinite ? gain : 1.0))
    }

    public func setMuted(clientId: Int32, isMuted: Bool) {
        lock.lock()
        defer { lock.unlock() }
        if isMuted {
            muted.insert(clientId)
        } else {
            muted.remove(clientId)
        }
    }

    public func setPrioritySpeaker(clientId: Int32, isPriority: Bool) {
        lock.lock()
        defer { lock.unlock() }
        if isPriority {
            prioritySpeakers.insert(clientId)
        } else {
            prioritySpeakers.remove(clientId)
        }
    }

    public func setPriorityDuckingEnabled(_ enabled: Bool) {
        lock.lock()
        defer { lock.unlock() }
        priorityDuckingEnabled = enabled
    }

    public func setOutputMuted(_ isMuted: Bool) {
        lock.lock()
        defer { lock.unlock() }
        guard outputMuted != isMuted else { return }
        outputMuted = isMuted
        realtimeRing.setMuted(isMuted)
        if isMuted { clearPlayoutLocked() }
    }

    /// Renders `sampleCount` 48 kHz mono Int16 samples mixed across all active speakers.
    public func pullMixedPcm(
        sampleCount: Int = Ts3AudioFormat.frameSamples,
        nowNanos: UInt64 = DispatchTime.now().uptimeNanoseconds
    ) -> [Int16] {
        lock.lock()
        defer { lock.unlock() }
        return pullMixedLocked(sampleCount: sampleCount, nowNanos: nowNanos)
    }

    /// Number of mixed frames buffered for the real-time renderer (producer-side statistic).
    public var realtimeBufferedSamples: Int { realtimeRing.availableSamples }

    /// Real-time render entry point for `AVAudioSourceNode`: lock-free ring read with silence on underrun.
    public func renderRealtime(into output: UnsafeMutablePointer<Float>, sampleCount: Int) {
        realtimeRing.renderFloat(into: output, count: sampleCount, scale: RealtimeAudioCapacity.floatScale)
    }

    /// Buffer-pointer compatibility wrapper; still lock-free and never touches the mixer/decoder.
    public func renderFloat(into buffer: UnsafeMutableBufferPointer<Float>) {
        guard let base = buffer.baseAddress else { return }
        realtimeRing.renderFloat(into: base, count: buffer.count, scale: RealtimeAudioCapacity.floatScale)
    }

    /// Legacy timing parameter retained for source compatibility; the render path reads only the ring.
    public func renderFloat(into buffer: UnsafeMutableBufferPointer<Float>, nowNanos _: UInt64) {
        renderFloat(into: buffer)
    }

    /// Producer step for the dedicated mix queue: pulls one 20 ms frame and atomically queues it.
    @discardableResult
    public func produceRealtimeFrame(nowNanos: UInt64 = DispatchTime.now().uptimeNanoseconds) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard realtimeRing.freeSamples >= Ts3AudioFormat.frameSamples else { return false }
        let chunk = pullMixedLocked(sampleCount: Ts3AudioFormat.frameSamples, nowNanos: nowNanos)
        guard !chunk.isEmpty else { return false }
        return chunk.withUnsafeBufferPointer { buffer in
            guard let base = buffer.baseAddress else { return false }
            return realtimeRing.writeFrame(base, count: buffer.count)
        }
    }

    /// Clears only the queued real-time samples (used by audio-engine stop/reset paths).
    public func clearRealtimeBuffer() {
        realtimeRing.clear()
    }

    public func stats() -> VoiceReceiveStats {
        lock.lock()
        defer { lock.unlock() }
        var plc: UInt64 = 0
        var fec: UInt64 = 0
        for talker in talkers.values {
            plc += talker.plcFramesGenerated
            fec += talker.fecFramesRecovered
        }
        return VoiceReceiveStats(
            trackedSpeakers: talkers.count,
            activeSpeakerIds: activeSpeakerIds,
            packetsEnqueued: packetsEnqueued,
            packetsDroppedBudget: packetsDroppedBudget,
            plcFrames: plc,
            fecFrames: fec
        )
    }

    public func reset() {
        lock.lock()
        defer { lock.unlock() }
        muted.removeAll()
        gains.removeAll()
        prioritySpeakers.removeAll()
        clearPlayoutLocked()
    }

    /// A channel move within a live session keeps the same participant ID namespace.
    package func resetForChannelChange() {
        lock.lock()
        defer { lock.unlock() }
        clearPlayoutLocked()
    }

    private func clearPlayoutLocked() {
        talkers.removeAll(keepingCapacity: true)
        mixer.reset()
        totalBufferedBytes = 0
        activeSpeakerIds.removeAll(keepingCapacity: true)
        realtimeRing.clear()
    }

    private func pullMixedLocked(sampleCount: Int, nowNanos: UInt64) -> [Int16] {
        var inputs: [ParticipantGainMixer.Input] = []
        inputs.reserveCapacity(talkers.count)
        var speaking: Set<Int32> = []
        var staleIds: [Int32] = []

        for (clientId, talker) in talkers {
            let beforeBytes = talker.bufferedBytes
            if let pcm = talker.pullSamples(count: sampleCount, nowNanos: nowNanos) {
                let effectiveGain: Float = muted.contains(clientId) ? 0.0 : (gains[clientId] ?? 1.0)
                inputs.append(
                    ParticipantGainMixer.Input(
                        clientId: clientId,
                        samples: pcm,
                        gain: effectiveGain,
                        prioritySpeaker: prioritySpeakers.contains(clientId)
                    )
                )
                speaking.insert(clientId)
            } else if talker.isIdle(nowNanos: nowNanos) {
                staleIds.append(clientId)
            }
            totalBufferedBytes = max(0, totalBufferedBytes - (beforeBytes - talker.bufferedBytes))
        }

        for id in staleIds {
            if let removed = talkers.removeValue(forKey: id) {
                totalBufferedBytes = max(0, totalBufferedBytes - removed.bufferedBytes)
            }
            mixer.forget(clientId: id)
        }

        activeSpeakerIds = speaking
        if inputs.isEmpty || outputMuted {
            mixer.advanceSilence(samples: sampleCount)
            return []
        }
        return mixer.mix(
            inputs: inputs,
            sampleCount: sampleCount,
            priorityDuckingEnabled: priorityDuckingEnabled
        )
    }

    private func evictIdleLocked(nowNanos: UInt64) {
        let stale = talkers.compactMap { id, t in t.isIdle(nowNanos: nowNanos) ? id : nil }
        for id in stale {
            if let removed = talkers.removeValue(forKey: id) {
                totalBufferedBytes = max(0, totalBufferedBytes - removed.bufferedBytes)
            }
            mixer.forget(clientId: id)
        }
    }
}

enum RealtimeAudioCapacity {
    static let samples = 8_192
    static let floatScale: Float = 1.0 / 32_768.0
}
