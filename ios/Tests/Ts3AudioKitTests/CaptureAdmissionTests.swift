import XCTest

@testable import Ts3AudioKit

final class CaptureAdmissionTests: XCTestCase {
    func testSamplesDoNotCrossPressReleaseMuteOrRestartBoundaries() throws {
        var gate = CaptureAdmission()
        let beforePress = try XCTUnwrap(gate.begin())
        gate.invalidate()
        let pressed = try XCTUnwrap(gate.begin())
        XCTAssertFalse(gate.accepts(beforePress))
        XCTAssertTrue(gate.accepts(pressed))
        gate.invalidate()
        gate.invalidate()
        XCTAssertFalse(gate.accepts(pressed))
        gate.finish()
        gate.finish()

        for _ in 0..<3 {
            let pending = try XCTUnwrap(gate.begin())
            gate.invalidate()
            XCTAssertFalse(gate.accepts(pending))
            gate.finish()
        }
    }

    func testBacklogRemainsBoundedAcrossGenerationChanges() throws {
        var gate = CaptureAdmission()
        for _ in 0..<4 {
            _ = try XCTUnwrap(gate.begin())
            gate.invalidate()
        }
        XCTAssertNil(gate.begin())
        gate.finish()
        let newest = try XCTUnwrap(gate.begin())
        XCTAssertTrue(gate.accepts(newest))
        XCTAssertNil(gate.begin())
        for _ in 0..<4 { gate.finish() }
    }
}
