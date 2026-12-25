import Foundation

/// Smooth 20 ms per-sample linear gain envelope matching Android's `GainEnvelope`.
public struct GainEnvelope: Sendable {
    private let rampSamples: Int
    private var initialized = false
    private var current: Float = 0
    private var target: Float = 0
    private var step: Float = 0
    private var remaining: Int = 0

    public init(sampleRate: Int = Ts3AudioFormat.sampleRate) {
        self.rampSamples = max(1, Int(Double(sampleRate) * 0.020))
    }

    public mutating func setTarget(_ gain: Float) {
        let clamped = gain.isFinite ? max(0, min(2, gain)) : 0
        if !initialized || clamped == 0 {
            initialized = true
            current = clamped
            target = clamped
            remaining = 0
        } else if clamped != target {
            target = clamped
            remaining = rampSamples
            step = (target - current) / Float(rampSamples)
        }
    }

    public mutating func next() -> Float {
        if remaining > 0 {
            remaining -= 1
            current = remaining == 0 ? target : current + step
        }
        return current
    }
}

/// Transparent soft-ceiling peak limiter (-1 dB ceiling, 5 ms hold, 80 ms release)
/// matching Android's `PcmLimiter`.
public struct PcmLimiter: Sendable {
    public static let ceiling: Float = Float(Int(32_768.0 * pow(10.0, -1.0 / 20.0)))

    private let releaseCoefficient: Double
    private let holdSamples: Int
    private var gain: Double = 1.0
    private var holdRemaining: Int = 0

    public init(sampleRate: Int = Ts3AudioFormat.sampleRate) {
        self.releaseCoefficient = exp(-1.0 / (Double(sampleRate) * 0.080))
        self.holdSamples = max(1, Int(Double(sampleRate) * 0.005))
    }

    public mutating func process(_ samples: [Float]) -> [Int16] {
        var out = [Int16](repeating: 0, count: samples.count)
        for index in samples.indices {
            let sample = samples[index].isFinite ? samples[index] : 0
            let magnitude = abs(sample)
            let requiredGain = magnitude > Self.ceiling ? Double(Self.ceiling) / Double(magnitude) : 1.0
            if requiredGain <= gain {
                gain = requiredGain
                holdRemaining = holdSamples
            } else if holdRemaining > 0 {
                holdRemaining -= 1
            } else {
                gain = 1.0 - (1.0 - gain) * releaseCoefficient
                gain = min(gain, requiredGain)
            }
            let scaled = (Double(sample) * gain).rounded()
            let clamped = max(Double(Int16.min), min(Double(Int16.max), scaled))
            out[index] = Int16(clamped)
        }
        return out
    }

    public mutating func advanceSilence(sampleCount: Int) {
        guard sampleCount > 0 else { return }
        let held = min(sampleCount, holdRemaining)
        holdRemaining -= held
        gain = 1.0 - (1.0 - gain) * pow(releaseCoefficient, Double(sampleCount - held))
    }

    public mutating func reset() {
        gain = 1.0
        holdRemaining = 0
    }
}

/// Multi-speaker gain mixer with Priority Speaker -10 dB ducking and peak limiting.
public struct ParticipantGainMixer: Sendable {
    public struct Input: Sendable {
        public let clientId: Int32
        public let samples: [Int16]
        public let gain: Float
        public let prioritySpeaker: Bool

        public init(clientId: Int32, samples: [Int16], gain: Float, prioritySpeaker: Bool = false) {
            self.clientId = clientId
            self.samples = samples
            self.gain = gain
            self.prioritySpeaker = prioritySpeaker
        }
    }

    public static let priorityDuckingGain: Float = 0.31622776
    private static let duckingRange: Float = 1.0 - priorityDuckingGain
    private static let prioritySpeechThreshold: Int16 = 32
    private static let priorityHoldSamples = 14_400
    private static let priorityAttackSamples = 960
    private static let priorityReleaseSamples = 7_200

    private var envelopes: [Int32: GainEnvelope] = [:]
    private var limiter = PcmLimiter()
    private var hasPriorAudio = false
    private var priorityHoldRemainingSamples = 0
    private var duckingGain: Float = 1.0

    public init() {}

    public mutating func mix(
        inputs: [Input],
        sampleCount: Int,
        priorityDuckingEnabled: Bool = false
    ) -> [Int16] {
        guard sampleCount > 0 else { return [] }

        let priorityAudible = priorityDuckingEnabled && inputs.contains {
            $0.prioritySpeaker && $0.gain > 0 && Self.hasAudibleSignal($0.samples)
        }
        if !priorityDuckingEnabled {
            priorityHoldRemainingSamples = 0
        } else if priorityAudible {
            priorityHoldRemainingSamples = Self.priorityHoldSamples
        }

        let shouldDuck = priorityDuckingEnabled && priorityHoldRemainingSamples > 0
        if !hasPriorAudio && shouldDuck {
            duckingGain = Self.priorityDuckingGain
        }
        let startDuck = duckingGain
        let duckTarget: Float = shouldDuck ? Self.priorityDuckingGain : 1.0
        let duckStep: Float
        if startDuck == duckTarget {
            duckStep = 0
        } else if shouldDuck {
            duckStep = -Self.duckingRange / Float(Self.priorityAttackSamples)
        } else {
            duckStep = Self.duckingRange / Float(Self.priorityReleaseSamples)
        }
        let applyDucking = startDuck < 1.0 || duckTarget < 1.0

        var mixed = [Float](repeating: 0, count: sampleCount)
        var hasSamples = false
        for input in inputs {
            var envelope = envelopes[input.clientId] ?? GainEnvelope()
            envelope.setTarget(input.gain)
            if input.gain == 0 || input.samples.isEmpty {
                envelopes[input.clientId] = envelope
                continue
            }
            hasSamples = true
            let duckInput = applyDucking && !input.prioritySpeaker
            var currentDuck = startDuck
            let limit = min(sampleCount, input.samples.count)
            for i in 0..<sampleCount {
                let g = envelope.next()
                let effective: Float
                if duckInput {
                    currentDuck = max(Self.priorityDuckingGain, min(1.0, currentDuck + duckStep))
                    effective = g * currentDuck
                } else {
                    effective = g
                }
                if i < limit {
                    mixed[i] += Float(input.samples[i]) * effective
                }
            }
            envelopes[input.clientId] = envelope
        }

        if hasSamples {
            hasPriorAudio = true
        }
        advanceDuckingState(
            sampleCount: sampleCount,
            priorityDuckingEnabled: priorityDuckingEnabled,
            priorityAudible: priorityAudible,
            duckStep: duckStep
        )
        if !hasSamples {
            limiter.advanceSilence(sampleCount: sampleCount)
            return []
        }
        return limiter.process(mixed)
    }

    public mutating func forget(clientId: Int32) {
        envelopes.removeValue(forKey: clientId)
    }

    public mutating func advanceSilence(samples: Int) {
        limiter.advanceSilence(sampleCount: samples)
        guard samples > 0 else { return }
        let holdConsumed = min(priorityHoldRemainingSamples, samples)
        priorityHoldRemainingSamples -= holdConsumed
        let releaseSamples = samples - holdConsumed
        if releaseSamples > 0 && duckingGain < 1.0 {
            let delta = (Self.duckingRange / Float(Self.priorityReleaseSamples)) * Float(releaseSamples)
            duckingGain = min(1.0, duckingGain + delta)
        }
    }

    public mutating func reset() {
        envelopes.removeAll(keepingCapacity: true)
        limiter.reset()
        hasPriorAudio = false
        priorityHoldRemainingSamples = 0
        duckingGain = 1.0
    }

    private mutating func advanceDuckingState(
        sampleCount: Int,
        priorityDuckingEnabled: Bool,
        priorityAudible: Bool,
        duckStep: Float
    ) {
        if duckStep != 0 {
            let next = duckingGain + duckStep * Float(sampleCount)
            duckingGain = max(Self.priorityDuckingGain, min(1.0, next))
        }
        if priorityDuckingEnabled && !priorityAudible && priorityHoldRemainingSamples > 0 {
            priorityHoldRemainingSamples = max(0, priorityHoldRemainingSamples - sampleCount)
        }
    }

    private static func hasAudibleSignal(_ samples: [Int16]) -> Bool {
        for s in samples {
            if s > prioritySpeechThreshold || s < -prioritySpeechThreshold {
                return true
            }
        }
        return false
    }
}
