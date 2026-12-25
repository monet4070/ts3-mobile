import Foundation
import Ts3CoreBindings
import Ts3SessionKit
import XCTest

final class Stage2IntegrationTests: XCTestCase {
    func testServerBookmarkStoreIsolatesPasswordsFromJsonAndDebug() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ts3-bm-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let fileURL = dir.appendingPathComponent("bookmarks.json")
        let secrets = InMemorySecretStore()
        let store = ServerBookmarkStore(fileURL: fileURL, secrets: secrets)

        let bm = ServerBookmark(
            label: "Test Squad",
            host: "voice.example.invalid",
            port: 9987,
            nickname: "Pilot",
            defaultChannelId: 3
        )
        XCTAssertFalse(bm.debugDescription.contains("voice.example.invalid"))
        XCTAssertFalse(bm.debugDescription.contains("Pilot"))

        try store.save(bookmark: bm, serverPassword: "top-secret-server-pw", channelPassword: "ch-secret")
        let jsonText = try String(contentsOf: fileURL, encoding: .utf8)
        XCTAssertFalse(jsonText.contains("top-secret-server-pw"))
        XCTAssertFalse(jsonText.contains("ch-secret"))

        let loaded = try store.loadBookmarks()
        XCTAssertEqual(loaded, [bm])
        XCTAssertEqual(try store.loadServerPassword(for: bm.id), "top-secret-server-pw")
        XCTAssertEqual(try store.loadChannelPassword(for: bm.id), "ch-secret")

        try store.delete(id: bm.id)
        XCTAssertTrue(try store.loadBookmarks().isEmpty)
        XCTAssertEqual(try store.loadServerPassword(for: bm.id), "")
    }

    func testRustCrossPlatformAttachmentSpacerAndVoiceFailureHelpers() {
        let uid = "AAAAAAAAAAAAAAAAAAAAAAAAAAA="
        let msg = formatChannelAttachmentMessage(
            host: "voice.example.invalid",
            port: 9987,
            serverUid: uid,
            channelId: 5,
            directory: "/docs",
            fileName: "plan+1.png"
        )
        XCTAssertNotNil(msg)
        let unwrapped = msg!
        let urlStart = unwrapped.index(unwrapped.startIndex, offsetBy: 5)
        let urlEnd = unwrapped.firstIndex(of: "]")!
        let parsed = parseChannelAttachment(reference: String(unwrapped[urlStart..<urlEnd]))
        XCTAssertEqual(parsed?.channelId, 5)
        XCTAssertEqual(parsed?.directory, "/docs")
        XCTAssertEqual(parsed?.fileName, "plan+1.png")
        XCTAssertEqual(parsed?.remotePath, "/docs/plan+1.png")

        let spacer = parseChannelSpacer(name: "[cspacer0] Welcome", parentId: 0)
        XCTAssertEqual(spacer, FfiChannelSpacer(style: .center, label: "Welcome"))
        XCTAssertNil(parseChannelSpacer(name: "[cspacer0] Sub", parentId: 2))

        let gate = VoiceReadFailureGate()
        let base: UInt64 = 10_000_000_000
        // First 3 emissions allowed immediately, 4th blocked before +5s, allowed at +5s.
        XCTAssertTrue(gate.record(rawReason: "voice session marker mismatch", nowNanos: base).shouldRecordDiagnostic)
        XCTAssertTrue(gate.record(rawReason: "voice session marker mismatch", nowNanos: base).shouldRecordDiagnostic)
        let third = gate.record(rawReason: "voice session marker mismatch", nowNanos: base)
        XCTAssertTrue(third.shouldRecordDiagnostic)
        XCTAssertEqual(third.reason, .sessionMarkerMismatch)
        XCTAssertEqual(third.diagnosticCode, 5)

        XCTAssertFalse(gate.record(rawReason: "voice session marker mismatch", nowNanos: base + 1_000_000_000).shouldRecordDiagnostic)
        XCTAssertTrue(gate.record(rawReason: "voice session marker mismatch", nowNanos: base + 5_000_000_000).shouldRecordDiagnostic)
    }

    @MainActor
    func testSessionCoordinatorEncryptedBackupRoundtrip() async throws {
        let store = InMemoryIdentityStore()
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ts3-coord-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let coordinator = SessionCoordinator(
            identityStore: store,
            bookmarkStore: ServerBookmarkStore(
                fileURL: dir.appendingPathComponent("bookmarks.json"),
                secrets: InMemorySecretStore()
            ),
            autoStartAudio: false
        )

        let material = try await generateIdentityAsync(securityLevel: 8)
        let expectedSummary = try inspectIdentity(material: material)
        try store.saveIdentityMaterial(material)

        let passphrase = "Backup-Passphrase-2026!"
        let encrypted = try await coordinator.exportEncryptedBackup(passphrase: passphrase)
        try store.deleteIdentityMaterial()

        let imported = try await coordinator.importEncryptedBackup(container: encrypted, passphrase: passphrase)
        XCTAssertEqual(imported.uid, expectedSummary.uid)
        XCTAssertEqual(try store.loadIdentityMaterial(), material)

        await coordinator.close()
    }
    func testBookmarkMetadataDirectoryAndFileExcludeFromBackup() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ts3-backup-exclusion-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let fileURL = dir.appendingPathComponent("bookmarks.json")
        let store = ServerBookmarkStore(fileURL: fileURL, secrets: InMemorySecretStore())
        try store.save(
            bookmark: ServerBookmark(label: "Fixture", host: "voice.example.invalid", nickname: "Test"),
            serverPassword: "", channelPassword: ""
        )
        let directoryValues = try dir.resourceValues(forKeys: [.isExcludedFromBackupKey])
        let fileValues = try fileURL.resourceValues(forKeys: [.isExcludedFromBackupKey])
        XCTAssertEqual(directoryValues.isExcludedFromBackup, true)
        XCTAssertEqual(fileValues.isExcludedFromBackup, true)
    }

}
