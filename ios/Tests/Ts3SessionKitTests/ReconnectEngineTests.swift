import Foundation
import Ts3CoreBindings
import Ts3SessionKit
import XCTest

private actor MockReconnectDelegate: ReconnectDelegate {
    var activeEpoch: UInt64 = 1
    var networkAvailable: Bool = true
    var networkGeneration: UInt64 = 1
    var outcomes: [ReconnectAttemptOutcome]
    var recordedStages: [ReconnectStage] = []
    var terminalFailures: [FfiConnectionStatus] = []
    var attemptsPerformed: Int = 0
    private var networkWaiters: [CheckedContinuation<Void, Never>] = []

    init(outcomes: [ReconnectAttemptOutcome]) {
        self.outcomes = outcomes
    }

    func setNetworkAvailable(_ available: Bool, bumpGeneration: Bool = false) {
        networkAvailable = available
        if bumpGeneration { networkGeneration += 1 }
        if available {
            let pending = networkWaiters
            networkWaiters.removeAll()
            pending.forEach { $0.resume() }
        }
    }

    func isEpochActive(_ epoch: UInt64) async -> Bool { activeEpoch == epoch }
    func isNetworkAvailable() async -> Bool { networkAvailable }
    func currentNetworkGeneration() async -> UInt64? { networkGeneration }

    func waitForNetworkAvailable() async {
        if networkAvailable { return }
        await withCheckedContinuation { networkWaiters.append($0) }
    }

    func performReconnectAttempt(epoch: UInt64) async -> ReconnectAttemptOutcome {
        attemptsPerformed += 1
        return outcomes.isEmpty ? .succeeded : outcomes.removeFirst()
    }

    func onReconnectStageChanged(_ stage: ReconnectStage, epoch: UInt64) async {
        recordedStages.append(stage)
    }

    func onTerminalFailure(_ status: FfiConnectionStatus, epoch: UInt64) async {
        terminalFailures.append(status)
    }
}

final class ReconnectEngineTests: XCTestCase {
    private actor SleepRecorder {
        var recordedMs: [UInt64] = []
        func record(_ ms: UInt64) { recordedMs.append(ms) }
    }

    func testPolicyRejectsTerminalBanAndAuthErrors() {
        let banned = FfiConnectionStatus(
            phase: .error,
            detail: "banned",
            retryable: true, // Even if misflagged retryable, category .banned must block retry.
            category: .banned,
            serverErrorCode: 3329,
            retryAfterSeconds: nil
        )
        XCTAssertFalse(ReconnectPolicy.isRetryable(banned))

        let transient = FfiConnectionStatus(
            phase: .error,
            detail: "timeout",
            retryable: true,
            category: .unclassified,
            serverErrorCode: nil,
            retryAfterSeconds: nil
        )
        XCTAssertTrue(ReconnectPolicy.isRetryable(transient))
    }

    func testEngineStopsImmediatelyOn3329BanWithoutFurtherRetries() async {
        let bannedStatus = FfiConnectionStatus(
            phase: .error,
            detail: "Server rejected connection (3329, banned, flood)",
            retryable: false,
            category: .banned,
            serverErrorCode: 3329,
            retryAfterSeconds: nil
        )
        let delegate = MockReconnectDelegate(outcomes: [.failed(bannedStatus), .succeeded])
        let sleeper = SleepRecorder()
        let engine = ReconnectEngine(
            policy: ReconnectPolicy(delaysMs: [1_000, 2_000]),
            sleepMillis: { ms in await sleeper.record(ms) }
        )

        await engine.launch(epoch: 1, lostNetworkGeneration: 1, delegate: delegate)
        for _ in 0..<40 {
            if !(await engine.isActive) { break }
            try? await Task.sleep(nanoseconds: 10_000_000)
        }

        let attempts = await delegate.attemptsPerformed
        let terminal = await delegate.terminalFailures
        XCTAssertEqual(attempts, 1)
        XCTAssertEqual(terminal.count, 1)
        XCTAssertEqual(terminal.first?.serverErrorCode, 3329)
    }

    func testEngineDefersClonesLimitOnceAfterNetworkHandoffThenSucceeds() async {
        let clonesStatus = FfiConnectionStatus(
            phase: .error,
            detail: "clones",
            retryable: false,
            category: .clonesLimit,
            serverErrorCode: 521,
            retryAfterSeconds: nil
        )
        let delegate = MockReconnectDelegate(outcomes: [.failed(clonesStatus), .succeeded])
        await delegate.setNetworkAvailable(true, bumpGeneration: true) // networkGeneration becomes 2 (!= lost 1)

        let sleeper = SleepRecorder()
        let engine = ReconnectEngine(
            policy: ReconnectPolicy(delaysMs: [1_000], handoffClonesWaitSeconds: 10),
            sleepMillis: { ms in await sleeper.record(ms) }
        )

        await engine.launch(epoch: 1, lostNetworkGeneration: 1, delegate: delegate)
        for _ in 0..<40 {
            if !(await engine.isActive) { break }
            try? await Task.sleep(nanoseconds: 10_000_000)
        }

        let attempts = await delegate.attemptsPerformed
        let sleeps = await sleeper.recordedMs
        let terminal = await delegate.terminalFailures
        XCTAssertEqual(attempts, 2)
        XCTAssertEqual(sleeps, [1_000, 10_000])
        XCTAssertTrue(terminal.isEmpty)
    }

    func testHandoffResumesBackoffAfterTransientFailureAndStopsOnSecondClonesLimit() async {
        let clones = FfiConnectionStatus(
            phase: .error, detail: nil, retryable: true, category: .clonesLimit,
            serverErrorCode: 521, retryAfterSeconds: nil
        )
        let transient = FfiConnectionStatus(
            phase: .error, detail: nil, retryable: true, category: .unclassified,
            serverErrorCode: nil, retryAfterSeconds: nil
        )
        for lastAttempt in [ReconnectAttemptOutcome.succeeded, .failed(clones)] {
            let delegate = MockReconnectDelegate(outcomes: [.failed(clones), .failed(transient), lastAttempt])
            await delegate.setNetworkAvailable(true, bumpGeneration: true)
            let recorder = SleepRecorder()
            let engine = ReconnectEngine(
                policy: ReconnectPolicy(delaysMs: [1_000, 2_000, 4_000]),
                sleepMillis: { await recorder.record($0) }
            )
            await engine.launch(epoch: 1, lostNetworkGeneration: 1, delegate: delegate)
            for _ in 0..<40 {
                if !(await engine.isActive) { break }
                try? await Task.sleep(for: .milliseconds(10))
            }
            let attempts = await delegate.attemptsPerformed
            let terminal = await delegate.terminalFailures
            let delays = await recorder.recordedMs
            XCTAssertEqual(attempts, 3)
            XCTAssertEqual(delays, [1_000, 10_000, 4_000])
            if case .succeeded = lastAttempt {
                XCTAssertTrue(terminal.isEmpty)
            } else {
                XCTAssertEqual(terminal.map(\.serverErrorCode), [521])
            }
        }
    }
}
