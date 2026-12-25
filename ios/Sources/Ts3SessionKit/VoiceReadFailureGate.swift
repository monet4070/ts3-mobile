import Foundation
import Ts3CoreBindings

public struct VoiceReadFailureReport: Equatable, Sendable {
    public let reason: FfiVoiceReadFailureReason
    public let diagnosticCode: UInt64
    public let totalCount: UInt64
    public let shouldRecordDiagnostic: Bool
}

/// Per-session rate-limiting gate matching Android's `VoiceReadFailureLogGate`
/// (`[0, 0, 0, 5s, 30s, 300s]`, bounded to 6 persisted entries per reason per session).
public final class VoiceReadFailureGate: @unchecked Sendable {
    private static let delaysNanos: [UInt64] = [
        0,
        0,
        0,
        5_000_000_000,
        30_000_000_000,
        300_000_000_000,
    ]

    private struct Bucket {
        var count: UInt64 = 0
        var emitted: Int = 0
        var lastNanos: UInt64 = 0
    }

    private let lock = NSLock()
    private var buckets: [FfiVoiceReadFailureReason: Bucket] = [:]

    public init() {}

    public func record(
        rawReason: String,
        nowNanos: UInt64 = DispatchTime.now().uptimeNanoseconds
    ) -> VoiceReadFailureReport {
        let reason = classifyVoiceReadFailure(reason: rawReason)
        let code = voiceReadFailureDiagnosticCode(reason: reason)
        lock.lock()
        defer { lock.unlock() }

        var bucket = buckets[reason] ?? Bucket()
        bucket.count += 1

        var shouldEmit = false
        if bucket.emitted < Self.delaysNanos.count {
            let delay = Self.delaysNanos[bucket.emitted]
            if delay == 0 || (nowNanos >= bucket.lastNanos && nowNanos - bucket.lastNanos >= delay) {
                bucket.emitted += 1
                bucket.lastNanos = nowNanos
                shouldEmit = true
            }
        }
        buckets[reason] = bucket
        return VoiceReadFailureReport(
            reason: reason,
            diagnosticCode: code,
            totalCount: bucket.count,
            shouldRecordDiagnostic: shouldEmit
        )
    }

    public func reset() {
        lock.lock()
        defer { lock.unlock() }
        buckets.removeAll(keepingCapacity: true)
    }
}
