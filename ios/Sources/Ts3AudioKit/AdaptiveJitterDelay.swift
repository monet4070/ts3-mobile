import Foundation

public enum ReceiveDelayProfile: Sendable, Equatable {
    case balanced
    case stability

    public var initialMs: Int {
        switch self {
        case .balanced: 60
        case .stability: 90
        }
    }

    public var minMs: Int {
        switch self {
        case .balanced: 40
        case .stability: 70
        }
    }

    public var maxMs: Int {
        switch self {
        case .balanced: 120
        case .stability: 160
        }
    }
}

public struct ReceivePolicy: Sendable, Equatable {
    public static let maxClientSamples = 11_520
    public static let maxPacketBytes = 61_440
    public static let maxClientBytes = 122_880
    public static let maxGlobalBytes = 524_288
    public static let maxClientPackets = 96
    public static let maxTrackedClients = 64
    public static let jitterWindow = 64
    public static let stablePackets = 128
    public static let maxPlcSamples = 2_880
    public static let targetStepMs = 10
    public static let jitterPercentileIndex = 60
    public static let jitterMultiplier = 2.0
    public static let increaseEveryPackets = 16
    public static let latePacketsToIncrease = 2
    public static let fadeSamples = 240
    public static let talkerIdleNanos: UInt64 = 2_000_000_000
    public static let deduplicationHistoryPackets = 128

    public let adaptive: Bool
    public let delayProfile: ReceiveDelayProfile
    public let fixedDelayMs: Int?

    public var initialDelayMs: Int {
        fixedDelayMs ?? delayProfile.initialMs
    }

    public init(
        adaptive: Bool = true,
        delayProfile: ReceiveDelayProfile = .balanced,
        fixedDelayMs: Int? = nil
    ) {
        self.adaptive = fixedDelayMs == nil ? adaptive : false
        self.delayProfile = delayProfile
        if let fixed = fixedDelayMs {
            self.fixedDelayMs = max(0, min(160, fixed))
        } else {
            self.fixedDelayMs = nil
        }
    }
}

public struct AdaptiveJitterDelay: Sendable {
    private let policy: ReceivePolicy
    public private(set) var targetMs: Int
    private var previousSequence: Int64?
    private var previousArrivalNanos: UInt64 = 0
    private var previousSamples: Int = 0
    private var deviations: [Double] = []
    private var stable: Int = 0
    private var late: Int = 0

    public init(policy: ReceivePolicy = ReceivePolicy()) {
        self.policy = policy
        self.targetMs = policy.initialDelayMs
        self.deviations.reserveCapacity(ReceivePolicy.jitterWindow)
    }

    public mutating func observe(sequence: Int64, arrivalNanos: UInt64, info: OpusPacketInfo) {
        if info.timingUncertain {
            discontinuity()
            return
        }
        if let previous = previousSequence, sequence <= previous {
            return
        }
        late = 0
        if let previous = previousSequence,
           sequence == previous + 1,
           previousSamples == info.samples,
           arrivalNanos >= previousArrivalNanos {
            let deltaMs = Double(arrivalNanos - previousArrivalNanos) / 1_000_000.0
            let expectedMs = Double(previousSamples) / 48.0
            let deviation = abs(deltaMs - expectedMs)
            if deviations.count == ReceivePolicy.jitterWindow {
                deviations.removeFirst()
            }
            deviations.append(deviation)
            stable += 1

            if policy.adaptive && deviations.count == ReceivePolicy.jitterWindow {
                let ordered = deviations.sorted()
                let percentile = ordered[ReceivePolicy.jitterPercentileIndex]
                let desiredMs = Double(policy.delayProfile.minMs) + ReceivePolicy.jitterMultiplier * percentile
                let stepped = Int(ceil(desiredMs / Double(ReceivePolicy.targetStepMs))) * ReceivePolicy.targetStepMs
                let desired = max(policy.delayProfile.minMs, min(policy.delayProfile.maxMs, stepped))
                if desired > targetMs && stable % ReceivePolicy.increaseEveryPackets == 0 {
                    targetMs = min(policy.delayProfile.maxMs, targetMs + ReceivePolicy.targetStepMs)
                }
                if desired < targetMs && stable >= ReceivePolicy.stablePackets {
                    targetMs = max(policy.delayProfile.minMs, targetMs - ReceivePolicy.targetStepMs)
                    stable = 0
                }
            }
        } else {
            stable = 0
        }
        previousSequence = sequence
        previousArrivalNanos = arrivalNanos
        previousSamples = info.samples
    }

    public mutating func noteLate() {
        stable = 0
        guard policy.adaptive else { return }
        late += 1
        if late >= ReceivePolicy.latePacketsToIncrease {
            targetMs = min(policy.delayProfile.maxMs, targetMs + ReceivePolicy.targetStepMs)
            late = 0
        }
    }

    public mutating func discontinuity() {
        previousSequence = nil
        stable = 0
        deviations.removeAll(keepingCapacity: true)
    }
}
