import Foundation
import XCTest

@testable import Ts3AudioKit

final class RenderProducerMetronomeTests: XCTestCase {
    private let ms: UInt64 = 1_000_000

    func testNeverPullsNextFrameBeforeItsDeadline() {
        let metronome = RenderProducerMetronome(startNanos: 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 0), 1)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 0), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 19 * ms + 999_999), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 20 * ms), 1)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 20 * ms), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 39 * ms), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 40 * ms), 1)
    }

    func testFiveMillisecondPollingProducesAtTwentyMillisecondCadenceNotFourTimes() {
        let metronome = RenderProducerMetronome(startNanos: 0)
        var dueFrames = 0
        var dueCallbacks = 0
        for tick in 0..<200 {
            let now = UInt64(tick) * 5 * ms
            let due = metronome.dueFrames(nowNanos: now)
            if due > 0 {
                dueCallbacks += 1
                dueFrames += due
            }
        }
        XCTAssertEqual(dueFrames, 50)
        XCTAssertEqual(dueCallbacks, 50)
    }

    func testOutputMutedStillAdvancesOnlyOncePerTwentyMilliseconds() {
        let pipeline = VoiceReceivePipeline(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 20))
        pipeline.setOutputMuted(true)
        let metronome = RenderProducerMetronome(startNanos: 0)
        var attempts = 0
        for tick in 0..<200 {
            let now = UInt64(tick) * 5 * ms
            let due = metronome.dueFrames(nowNanos: now)
            guard due > 0 else { continue }
            for _ in 0..<due {
                attempts += 1
                XCTAssertFalse(pipeline.produceRealtimeFrame(nowNanos: now))
            }
        }
        XCTAssertEqual(attempts, 50)
        XCTAssertEqual(pipeline.realtimeBufferedSamples, 0)
    }

    func testLongPauseResynchronizesInsteadOfBurstingHistoricalFrames() {
        let metronome = RenderProducerMetronome(startNanos: 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 0), 1)

        let resumed = 500 * ms
        XCTAssertEqual(metronome.dueFrames(nowNanos: resumed), 1)
        XCTAssertEqual(metronome.dueFrames(nowNanos: resumed), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: resumed + 19 * ms), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: resumed + 20 * ms), 1)
        XCTAssertEqual(metronome.dueFrames(nowNanos: resumed + 20 * ms), 0)
    }

    func testModerateDelayCatchesUpAtMostTwoFramesWithoutAheadPull() {
        let metronome = RenderProducerMetronome(startNanos: 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 0), 1)
        // Next deadline was 20 ms; at 45 ms two intervals (20 and 40) are due.
        XCTAssertEqual(metronome.dueFrames(nowNanos: 45 * ms), 2)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 45 * ms), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 59 * ms), 0)
        XCTAssertEqual(metronome.dueFrames(nowNanos: 60 * ms), 1)
    }
}
