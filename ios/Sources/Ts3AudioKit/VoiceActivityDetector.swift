import Foundation

public enum TransmitMode: String, CaseIterable, Sendable {
    case pushToTalk
    case voiceActivation
}

/// Simple, deterministic RMS Voice Activity Detector with configurable activation
/// threshold and hangover window so speech syllables do not clip mid-word.
public struct VoiceActivityDetector: Sendable {
    public static let defaultThresholdRms: Float = 0.025
    public static let defaultHangoverMs: Int = 280

    public var thresholdRms: Float
    public var hangoverMs: Int
    private var active: Bool = false
    private var remainingHangoverMs: Int = 0

    public init(
        thresholdRms: Float = VoiceActivityDetector.defaultThresholdRms,
        hangoverMs: Int = VoiceActivityDetector.defaultHangoverMs
    ) {
        self.thresholdRms = max(0.001, min(0.5, thresholdRms))
        self.hangoverMs = max(0, min(2_000, hangoverMs))
    }

    public mutating func evaluate(rmsLevel: Float, durationMs: Int) -> Bool {
        let level = rmsLevel.isFinite ? max(0, rmsLevel) : 0
        if level >= thresholdRms {
            active = true
            remainingHangoverMs = hangoverMs
            return true
        }
        guard active else { return false }
        remainingHangoverMs -= max(1, durationMs)
        if remainingHangoverMs <= 0 {
            active = false
            remainingHangoverMs = 0
        }
        return active
    }

    public mutating func reset() {
        active = false
        remainingHangoverMs = 0
    }
}
