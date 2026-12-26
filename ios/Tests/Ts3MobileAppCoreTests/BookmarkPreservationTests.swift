import Foundation
import XCTest

@testable import Ts3MobileAppCore
@testable import Ts3SessionKit

@MainActor
final class BookmarkPreservationTests: XCTestCase {
    private let original = ServerBookmark(
        label: "old", host: "a.invalid", nickname: "test", defaultChannelId: 4)

    func testEitherKeychainReadFailurePreservesBothPasswordsUntilExplicitEdit() throws {
        for read in [1, 2] {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: dir) }
            let store = ServerBookmarkStore(
                fileURL: dir.appendingPathComponent("bookmarks.json"),
                secrets: ReadOnceSecrets(failAt: read))
            try store.save(bookmark: original, serverPassword: "server", channelPassword: "channel")
            let vm = SessionViewModel(
                identityStore: InMemoryIdentityStore(), bookmarkStore: store, autoStartAudio: false)
            vm.selectBookmark(original)
            XCTAssertNotNil(vm.statusBanner)
            vm.bookmarkLabel = "renamed"
            vm.saveCurrentAsBookmark()
            XCTAssertEqual(try store.loadServerPassword(for: original.id), "server")
            XCTAssertEqual(try store.loadChannelPassword(for: original.id), "channel")
            vm.serverPassword = read == 1 ? "" : "replacement"
            vm.channelPassword = read == 2 ? "" : "replacement"
            vm.saveCurrentAsBookmark()
            XCTAssertEqual(try store.loadServerPassword(for: original.id), vm.serverPassword)
            XCTAssertEqual(try store.loadChannelPassword(for: original.id), vm.channelPassword)
        }
    }

    func testCorruptionBlocksSaveAndDeleteWithoutTouchingBytesOrCredentials() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("bookmarks.json")
        let store = ServerBookmarkStore(fileURL: file, secrets: InMemorySecretStore())
        try store.save(bookmark: original, serverPassword: "server", channelPassword: "channel")
        let bytes = Data(try Data(contentsOf: file).dropLast())
        try bytes.write(to: file)
        XCTAssertThrowsError(try store.loadBookmarks())
        XCTAssertThrowsError(try store.save(bookmark: original, serverPassword: "", channelPassword: ""))
        XCTAssertThrowsError(try store.delete(id: original.id))
        XCTAssertEqual(try Data(contentsOf: file), bytes)
        XCTAssertEqual(try store.loadServerPassword(for: original.id), "server")
        XCTAssertEqual(try store.loadChannelPassword(for: original.id), "channel")
    }

    func testStaleDeleteConfirmationCannotRemoveRenamedBookmark() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"),
            secrets: InMemorySecretStore())
        try store.save(bookmark: original, serverPassword: "server")
        var edited = original
        edited.label = "updated"
        try store.save(bookmark: edited)
        XCTAssertThrowsError(try store.deleteIfUnchanged(original))
        XCTAssertEqual(try store.loadBookmarks(), [edited])
        XCTAssertEqual(try store.loadServerPassword(for: original.id), "server")
        try store.deleteIfUnchanged(edited)
        XCTAssertTrue(try store.loadBookmarks().isEmpty)
    }
}

private final class ReadOnceSecrets: SecretStringStore, @unchecked Sendable {
    private let store = InMemorySecretStore()
    private let lock = NSLock()
    private var readsUntilFailure: Int
    init(failAt read: Int) { readsUntilFailure = read }
    func loadSecret(account: String) throws -> String? {
        if lock.withLock({
            readsUntilFailure -= 1
            return readsUntilFailure == 0
        }) {
            throw CocoaError(.fileReadUnknown)
        }
        return try store.loadSecret(account: account)
    }
    func saveSecret(_ value: String, account: String) throws {
        try store.saveSecret(value, account: account)
    }
    func deleteSecret(account: String) throws { try store.deleteSecret(account: account) }
}
