import Foundation
import XCTest

@testable import Ts3AudioKit

final class AudioQueueSyncTests: XCTestCase {
    func testSameQueueTeardownRunsInlineWithoutSelfDeadlock() {
        let queue = DispatchQueue(label: "test.audio.queue")
        let key = DispatchSpecificKey<UInt8>()
        queue.setSpecific(key: key, value: 1)
        let finished = expectation(description: "same-queue sync returned")
        queue.async {
            var ran = false
            AudioQueueSync.run(on: queue, key: key) { ran = true }
            XCTAssertTrue(ran)
            finished.fulfill()
        }
        wait(for: [finished], timeout: 2)
    }

    private final class EventLog: @unchecked Sendable {
        private let lock = NSLock()
        private var values: [String] = []

        func append(_ value: String) { lock.withLock { values.append(value) } }
        func snapshot() -> [String] { lock.withLock { values } }
    }

    func testCrossQueueSyncWaitsForQueuedTeardown() {
        let queue = DispatchQueue(label: "test.audio.serial")
        let key = DispatchSpecificKey<UInt8>()
        queue.setSpecific(key: key, value: 1)
        let events = EventLog()
        queue.async {
            events.append("queued")
        }
        AudioQueueSync.run(on: queue, key: key) {
            events.append("synced")
        }
        XCTAssertEqual(events.snapshot(), ["queued", "synced"])
    }

    func testStopTransmittingClearsPttAttemptWithoutStartingEngine() {
        let pipeline = VoiceReceivePipeline()
        let engine = AppleVoiceAudioEngine(receivePipeline: pipeline)
        engine.setTransmitting(true)
        XCTAssertTrue(engine.isPttTransmitting)
        engine.stopTransmitting()
        XCTAssertFalse(engine.isPttTransmitting)
        engine.setTransmitting(false)
        XCTAssertFalse(engine.isPttTransmitting)
    }
}
