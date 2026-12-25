import Foundation
import Ts3SessionKit
import XCTest

@testable import Ts3MobileAppCore

@MainActor
final class ChannelBookmarkTests: XCTestCase {
    func testSelectedChannelIsScopedToTheSavedEndpoint() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"), secrets: InMemorySecretStore()
        )
        let bookmark = ServerBookmark(
            label: "Demo", host: "voice.example.invalid", nickname: "Test", defaultChannelId: 4
        )
        try store.save(bookmark: bookmark, serverPassword: "", channelPassword: "fixture")
        let vm = SessionViewModel(
            identityStore: InMemoryIdentityStore(), bookmarkStore: store, autoStartAudio: false
        )
        vm.selectBookmark(bookmark)
        vm.saveCurrentAsBookmark()
        let saved = vm.connectionConfig(host: bookmark.host, port: bookmark.port, nickname: "Test")
        XCTAssertEqual(saved.defaultChannelId, 4)
        XCTAssertTrue(saved.channelPassword == "fixture")
        for (host, port) in [(bookmark.host, UInt16(9999)), ("elsewhere.invalid", bookmark.port)] {
            let other = vm.connectionConfig(host: host, port: port, nickname: "Test")
            XCTAssertNil(other.defaultChannelId)
            XCTAssertTrue(other.channelPassword.isEmpty)
        }
        vm.host = "elsewhere.invalid"
        XCTAssertNil(vm.selectedBookmarkId)
        vm.saveCurrentAsBookmark()
        XCTAssertEqual(vm.bookmarks.count, 2)
        let original = try XCTUnwrap(vm.bookmarks.first { $0.id == bookmark.id })
        XCTAssertEqual(original.defaultChannelId, 4)
        XCTAssertEqual(try store.loadChannelPassword(for: bookmark.id), "fixture")
        let created = try XCTUnwrap(vm.bookmarks.first { $0.id != bookmark.id })
        XCTAssertEqual(created.host, "elsewhere.invalid")
        XCTAssertNil(created.defaultChannelId)
        XCTAssertTrue(try store.loadChannelPassword(for: created.id).isEmpty)
    }

    func testChangingHostOrPortClearsOldServerPasswordBeforeConnectOrSave() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"), secrets: InMemorySecretStore()
        )
        let bookmark = ServerBookmark(
            label: "Demo", host: "voice.example.invalid", nickname: "Test"
        )
        try store.save(bookmark: bookmark, serverPassword: "old-server-secret", channelPassword: "")
        let vm = SessionViewModel(
            identityStore: InMemoryIdentityStore(), bookmarkStore: store, autoStartAudio: false
        )
        vm.selectBookmark(bookmark)
        XCTAssertEqual(vm.serverPassword, "old-server-secret")

        // A mismatched endpoint passed directly must never inherit the selected password.
        let mismatched = vm.connectionConfig(host: "elsewhere.invalid", port: bookmark.port, nickname: "Test")
        XCTAssertTrue(mismatched.password.isEmpty)

        vm.host = "elsewhere.invalid"
        XCTAssertEqual(vm.serverPassword, "")
        let changedHost = vm.connectionConfig(host: vm.host, port: bookmark.port, nickname: "Test")
        XCTAssertTrue(changedHost.password.isEmpty)

        vm.selectBookmark(bookmark)
        vm.portText = String(bookmark.port + 1)
        XCTAssertEqual(vm.serverPassword, "")
        let changedPort = vm.connectionConfig(host: bookmark.host, port: bookmark.port + 1, nickname: "Test")
        XCTAssertTrue(changedPort.password.isEmpty)

        vm.host = "elsewhere.invalid"
        vm.portText = String(bookmark.port)
        vm.saveCurrentAsBookmark()
        XCTAssertEqual(try store.loadServerPassword(for: bookmark.id), "old-server-secret")
        let created = try XCTUnwrap(vm.bookmarks.first { $0.id != bookmark.id })
        XCTAssertEqual(created.host, "elsewhere.invalid")
        XCTAssertTrue(try store.loadServerPassword(for: created.id).isEmpty)
        XCTAssertFalse(try String(contentsOf: dir.appendingPathComponent("bookmarks.json"), encoding: .utf8)
            .contains("old-server-secret"))
    }

    func testEditingEndpointThenTypingNewPasswordSavesNewBookmarkAndKeepsOriginal() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"), secrets: InMemorySecretStore()
        )
        let original = ServerBookmark(
            label: "Original", host: "voice.example.invalid", nickname: "Test"
        )
        try store.save(
            bookmark: original,
            serverPassword: "old-secret",
            channelPassword: "old-channel-secret"
        )
        let vm = SessionViewModel(
            identityStore: InMemoryIdentityStore(), bookmarkStore: store, autoStartAudio: false
        )
        vm.selectBookmark(original)
        XCTAssertEqual(vm.selectedBookmarkId, original.id)
        XCTAssertEqual(vm.serverPassword, "old-secret")

        vm.host = "new.example.invalid"
        XCTAssertNil(vm.selectedBookmarkId)
        vm.serverPassword = "new-secret"
        let config = vm.connectionConfig(
            host: vm.host, port: original.port, nickname: vm.nickname
        )
        XCTAssertEqual(config.password, "new-secret")

        vm.saveCurrentAsBookmark()
        XCTAssertEqual(vm.bookmarks.count, 2)
        let preserved = try XCTUnwrap(vm.bookmarks.first { $0.id == original.id })
        XCTAssertEqual(preserved.host, "voice.example.invalid")
        XCTAssertEqual(try store.loadServerPassword(for: original.id), "old-secret")
        XCTAssertEqual(try store.loadChannelPassword(for: original.id), "old-channel-secret")

        let created = try XCTUnwrap(vm.bookmarks.first { $0.id != original.id })
        XCTAssertEqual(created.host, "new.example.invalid")
        XCTAssertEqual(try store.loadServerPassword(for: created.id), "new-secret")
        XCTAssertEqual(vm.selectedBookmarkId, created.id)
    }
}
