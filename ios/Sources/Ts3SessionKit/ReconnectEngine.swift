import Foundation
import Ts3CoreBindings

public struct ReconnectPolicy: Sendable, Equatable {
    public static let defaultDelaysMs: [UInt64] = [1_000, 2_000, 4_000, 8_000, 15_000, 30_000]
    public static let defaultHandoffClonesWaitSeconds: UInt32 = 10

    public let delaysMs: [UInt64]
    public let jitterRatio: Double
    public let handoffClonesWaitSeconds: UInt32

    public init(
        delaysMs: [UInt64] = ReconnectPolicy.defaultDelaysMs,
        jitterRatio: Double = 0.0,
        handoffClonesWaitSeconds: UInt32 = ReconnectPolicy.defaultHandoffClonesWaitSeconds
    ) {
        self.delaysMs = delaysMs.isEmpty ? Self.defaultDelaysMs : delaysMs
        self.jitterRatio = max(0.0, min(0.5, jitterRatio))
        self.handoffClonesWaitSeconds = handoffClonesWaitSeconds
    }

    public func delayMs(forAttempt attempt: Int, randomUnit: Double = 0.5) -> UInt64 {
        let idx = max(0, min(attempt - 1, delaysMs.count - 1))
        let base = delaysMs[idx]
        guard jitterRatio > 0.0, base > 0 else { return base }
        let unit = max(0.0, min(1.0, randomUnit))
        let factor = 1.0 + (2.0 * unit - 1.0) * jitterRatio
        return UInt64(max(0.0, (Double(base) * factor).rounded()))
    }

    /// Returns whether a connection failure is eligible for automatic reconnect.
    /// Explicitly blocks retries on server bans (3329), auth/password errors,
    /// low security level, version rejections, and nickname rejections.
    public static func isRetryable(_ status: FfiConnectionStatus) -> Bool {
        guard status.retryable else { return false }
        switch status.category {
        case .banned,
             .invalidPassword,
             .insufficientIdentitySecurityLevel,
             .versionRejected,
             .invalidNickname:
            return false
        case .unclassified, .clonesLimit, .serverFull:
            return true
        }
    }
}

public enum ReconnectStage: Equatable, Sendable {
    case idle
    case waitingForNetwork
    case scheduled(delaySeconds: Int, attempt: Int)
    case reconnecting(attempt: Int)
    case handoffIdentityWait(seconds: Int)
}

public enum ReconnectAttemptOutcome: Sendable {
    case succeeded
    case stale
    case failed(FfiConnectionStatus)
}

public protocol ReconnectDelegate: AnyObject, Sendable {
    func isEpochActive(_ epoch: UInt64) async -> Bool
    func isNetworkAvailable() async -> Bool
    func waitForNetworkAvailable() async
    func currentNetworkGeneration() async -> UInt64?
    func performReconnectAttempt(epoch: UInt64) async -> ReconnectAttemptOutcome
    func onReconnectStageChanged(_ stage: ReconnectStage, epoch: UInt64) async
    func onTerminalFailure(_ status: FfiConnectionStatus, epoch: UInt64) async
}

/// Epoch-gated automatic reconnect loop mirroring Android's `ReconnectEngine`.
public actor ReconnectEngine {
    public typealias SleepClosure = @Sendable (UInt64) async throws -> Void

    private let policy: ReconnectPolicy
    private let sleepMillis: SleepClosure
    private var activeEpoch: UInt64?
    private var activeTask: Task<Void, Never>?
    private var attemptCount: Int = 0

    public init(
        policy: ReconnectPolicy = ReconnectPolicy(),
        sleepMillis: @escaping SleepClosure = { ms in
            try await Task.sleep(nanoseconds: ms * 1_000_000)
        }
    ) {
        self.policy = policy
        self.sleepMillis = sleepMillis
    }

    public var isActive: Bool {
        activeTask != nil
    }

    public func resetAttemptCount() {
        attemptCount = 0
    }

    public func cancel() {
        activeTask?.cancel()
        activeTask = nil
        activeEpoch = nil
    }

    public func launch(
        epoch: UInt64,
        lostNetworkGeneration: UInt64?,
        delegate: any ReconnectDelegate
    ) {
        if activeEpoch == epoch, activeTask != nil {
            return
        }
        cancel()
        activeEpoch = epoch
        let lostGen = lostNetworkGeneration

        activeTask = Task { [weak self] in
            guard let self else { return }
            await self.runLoop(epoch: epoch, lostNetGen: lostGen, delegate: delegate)
            await self.clearIfCurrent(epoch: epoch)
        }
    }

    private func runLoop(
        epoch: UInt64,
        lostNetGen: UInt64?,
        delegate: any ReconnectDelegate
    ) async {
        var handoffRetryUsed = false
        var skipNextBackoff = false
        var serverCooldownFloorMs: UInt64 = 0

        while !Task.isCancelled, await delegate.isEpochActive(epoch) {
            if !(await delegate.isNetworkAvailable()) {
                await delegate.onReconnectStageChanged(.waitingForNetwork, epoch: epoch)
                await delegate.waitForNetworkAvailable()
                if Task.isCancelled { return }
                if !(await delegate.isEpochActive(epoch)) { return }
            }

            let nextAttempt = attemptCount + 1
            if skipNextBackoff {
                skipNextBackoff = false
            } else {
                let policyDelay = policy.delayMs(forAttempt: nextAttempt, randomUnit: Double.random(in: 0.0...1.0))
                let delayMs = max(policyDelay, serverCooldownFloorMs)
                serverCooldownFloorMs = 0
                let delaySeconds = Int((delayMs + 999) / 1_000)
                await delegate.onReconnectStageChanged(
                    .scheduled(delaySeconds: delaySeconds, attempt: nextAttempt),
                    epoch: epoch
                )
                do {
                    try await sleepMillis(delayMs)
                } catch {
                    return
                }
            }

            if Task.isCancelled { return }
            if !(await delegate.isEpochActive(epoch)) { return }
            if !(await delegate.isNetworkAvailable()) { continue }

            attemptCount = nextAttempt
            await delegate.onReconnectStageChanged(.reconnecting(attempt: nextAttempt), epoch: epoch)
            let attemptNetGen = await delegate.currentNetworkGeneration()

            switch await delegate.performReconnectAttempt(epoch: epoch) {
            case .succeeded:
                attemptCount = 0
                await delegate.onReconnectStageChanged(.idle, epoch: epoch)
                return
            case .stale:
                return
            case .failed(let status):
                if !handoffRetryUsed && canDeferClonesLimit(status: status, lostGen: lostNetGen, attemptGen: attemptNetGen) {
                    let waitSecs = Int(policy.handoffClonesWaitSeconds)
                    await delegate.onReconnectStageChanged(.handoffIdentityWait(seconds: waitSecs), epoch: epoch)
                    do {
                        try await sleepMillis(UInt64(policy.handoffClonesWaitSeconds) * 1_000)
                    } catch {
                        return
                    }
                    handoffRetryUsed = true
                    skipNextBackoff = true
                } else if !ReconnectPolicy.isRetryable(status)
                    || (handoffRetryUsed && status.category == .clonesLimit) {
                    await delegate.onReconnectStageChanged(.idle, epoch: epoch)
                    await delegate.onTerminalFailure(status, epoch: epoch)
                    return
                } else if let retryAfter = status.retryAfterSeconds, retryAfter > 0 {
                    serverCooldownFloorMs = UInt64(retryAfter) * 1_000
                }
            }
        }
    }

    private func canDeferClonesLimit(
        status: FfiConnectionStatus,
        lostGen: UInt64?,
        attemptGen: UInt64?
    ) -> Bool {
        guard status.category == .clonesLimit,
              let lostGen,
              let attemptGen else { return false }
        return lostGen != attemptGen
    }

    private func clearIfCurrent(epoch: UInt64) {
        if activeEpoch == epoch {
            activeTask = nil
            activeEpoch = nil
        }
    }
}
