import Foundation
import Ts3CoreBindings
import Ts3SessionKit
import XCTest

@testable import Ts3MobileAppCore

@MainActor
final class IdentityReplacementTests: XCTestCase {
    func testOnlyConfirmationWritesAndAnOldPreviewCannotUndoANewerChoice() async throws {
        let store = InMemoryIdentityStore()
        let model = SessionViewModel(identityStore: store, autoStartAudio: false)
        await model.ensureIdentityLoaded()
        let original = try XCTUnwrap(model.identityMaterial)
        let first = await model.previewGeneratedIdentity(securityLevel: 8)
        let abandoned = try XCTUnwrap(first)
        XCTAssertTrue(
            abandoned.confirmationMessage.contains(
                String(try inspectIdentity(material: original).uid.prefix(12))))
        XCTAssertTrue(try store.loadIdentityMaterial() == original)
        let next = await model.previewGeneratedIdentity(securityLevel: 8)
        model.confirmIdentity(try XCTUnwrap(next))
        let saved = try XCTUnwrap(model.identityMaterial)
        XCTAssertFalse(saved == original)
        model.confirmIdentity(abandoned)
        XCTAssertTrue(try store.loadIdentityMaterial() == saved)
        XCTAssertTrue(model.identityMaterial == saved)
    }

    func testBackupPreviewDoesNotWriteAndRechecksKeychainAtConfirmation() async throws {
        let store = InMemoryIdentityStore()
        let model = SessionViewModel(identityStore: store, autoStartAudio: false)
        await model.ensureIdentityLoaded()
        let passphrase = "disposable-test-passphrase"
        let backup = try await model.exportEncryptedBackupData(passphrase: passphrase)
        await model.regenerateIdentity(securityLevel: 8)
        let current = try XCTUnwrap(model.identityMaterial)
        let preview = await model.previewBackup(backup, passphrase: passphrase)
        XCTAssertTrue(try store.loadIdentityMaterial() == current)
        let external = try await generateIdentityAsync(securityLevel: 8)
        try store.saveIdentityMaterial(external)
        model.confirmIdentity(try XCTUnwrap(preview))
        XCTAssertTrue(try store.loadIdentityMaterial() == external)
    }
}
