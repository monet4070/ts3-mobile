import Foundation
import Ts3AudioKit
import Ts3CoreBindings
import Ts3SessionKit
import XCTest

final class VoiceSessionBridgeTests: XCTestCase {
    func testAsyncIdentityGenerationAndInMemoryStoreRoundtrip() async throws {
        let store = InMemoryIdentityStore()
        XCTAssertNil(try store.loadIdentityMaterial())

        let material = try await generateIdentityAsync(securityLevel: 8)
        let summary = try inspectIdentity(material: material)
        XCTAssertGreaterThanOrEqual(summary.securityLevel, 8)
        XCTAssertFalse(summary.uid.isEmpty)

        try store.saveIdentityMaterial(material)
        XCTAssertEqual(try store.loadIdentityMaterial(), material)

        try store.deleteIdentityMaterial()
        XCTAssertNil(try store.loadIdentityMaterial())
    }

    func testBridgeInitialStateDiagnosticsAndCloseLifecycle() async {
        let bridge = VoiceSessionBridge(autoStartAudio: false)
        XCTAssertFalse(bridge.isTransportConnectedSync())
        XCTAssertFalse(bridge.transportDiagnostics().connected)

        let outcome = await bridge.disconnect(timeoutMs: 500)
        XCTAssertEqual(outcome, .noActiveSession)

        await bridge.close()
        XCTAssertFalse(bridge.isTransportConnectedSync())
    }
}
