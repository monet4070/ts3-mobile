import Ts3AudioKit
import XCTest

final class VoiceActivityDetectorTests: XCTestCase {
    func testOpensAboveThresholdHoldsDuringHangoverAndClosesCleanly() {
        var vad = VoiceActivityDetector(thresholdRms: 0.03, hangoverMs: 100)

        // Quiet background stays inactive.
        XCTAssertFalse(vad.evaluate(rmsLevel: 0.005, durationMs: 20))
        XCTAssertFalse(vad.evaluate(rmsLevel: 0.029, durationMs: 20))

        // Voice crossing threshold activates immediately.
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.04, durationMs: 20))

        // Silence holds active for hangover duration (100 ms = 4 × 20 ms remaining > 0).
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.001, durationMs: 20)) // 80ms left
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.001, durationMs: 20)) // 60ms left
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.001, durationMs: 20)) // 40ms left
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.001, durationMs: 20)) // 20ms left
        // Once hangover expires, VAD closes cleanly.
        XCTAssertFalse(vad.evaluate(rmsLevel: 0.001, durationMs: 20))
        XCTAssertFalse(vad.evaluate(rmsLevel: 0.001, durationMs: 20))
    }

    func testResetImmediatelyClosesActiveVad() {
        var vad = VoiceActivityDetector(thresholdRms: 0.02, hangoverMs: 300)
        XCTAssertTrue(vad.evaluate(rmsLevel: 0.1, durationMs: 20))
        vad.reset()
        XCTAssertFalse(vad.evaluate(rmsLevel: 0.001, durationMs: 20))
    }
}
