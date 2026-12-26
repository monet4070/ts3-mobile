import Foundation
import Security

public struct ServerBookmark: Identifiable, Codable, Equatable, Sendable {
    public let id: UUID
    public var label: String
    public var host: String
    public var port: UInt16
    public var nickname: String
    public var defaultChannelId: Int32?

    public init(
        id: UUID = UUID(),
        label: String,
        host: String,
        port: UInt16 = 9987,
        nickname: String,
        defaultChannelId: Int32? = nil
    ) {
        self.id = id
        self.label = label
        self.host = host
        self.port = port
        self.nickname = nickname
        self.defaultChannelId = defaultChannelId
    }
}

extension ServerBookmark: CustomDebugStringConvertible {
    public var debugDescription: String {
        "ServerBookmark(id: \(id), port: \(port), defaultChannelId: \(String(describing: defaultChannelId)))"
    }
}

public protocol SecretStringStore: Sendable {
    func loadSecret(account: String) throws -> String?
    func saveSecret(_ value: String, account: String) throws
    func deleteSecret(account: String) throws
}

public struct KeychainSecretStore: SecretStringStore, Sendable {
    public let service: String

    public init(service: String = "io.github.ts3mobile.bookmarks") {
        self.service = service
    }

    public func loadSecret(account: String) throws -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw IdentityStoreError.keychainStatus(status) }
        guard let data = result as? Data, let text = String(data: data, encoding: .utf8) else {
            throw IdentityStoreError.encodingFailed
        }
        return text
    }

    public func saveSecret(_ value: String, account: String) throws {
        guard let data = value.data(using: .utf8) else { throw IdentityStoreError.encodingFailed }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecSuccess { return }
        guard updateStatus == errSecItemNotFound else {
            throw IdentityStoreError.keychainStatus(updateStatus)
        }
        var addQuery = query
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let addStatus = SecItemAdd(addQuery as CFDictionary, nil)
        guard addStatus == errSecSuccess else { throw IdentityStoreError.keychainStatus(addStatus) }
    }

    public func deleteSecret(account: String) throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw IdentityStoreError.keychainStatus(status)
        }
    }
}

public final class InMemorySecretStore: SecretStringStore, @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [String: String] = [:]

    public init() {}

    public func loadSecret(account: String) throws -> String? {
        lock.lock()
        defer { lock.unlock() }
        return entries[account]
    }

    public func saveSecret(_ value: String, account: String) throws {
        lock.lock()
        defer { lock.unlock() }
        entries[account] = value
    }

    public func deleteSecret(account: String) throws {
        lock.lock()
        defer { lock.unlock() }
        entries.removeValue(forKey: account)
    }
}

/// Persists non-secret server bookmark metadata to JSON while isolating server and
/// channel passwords strictly in Keychain (never written to JSON or logs).
public final class ServerBookmarkStore: @unchecked Sendable {
    private let fileURL: URL
    private let secrets: any SecretStringStore
    private let lock = NSLock()

    public init(
        fileURL: URL = ServerBookmarkStore.defaultFileURL(),
        secrets: any SecretStringStore = KeychainSecretStore()
    ) {
        self.fileURL = fileURL
        self.secrets = secrets
    }

    public static func defaultFileURL() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("TS3Mobile", isDirectory: true)
            .appendingPathComponent("bookmarks.json")
    }

    public func loadBookmarks() throws -> [ServerBookmark] {
        lock.lock()
        defer { lock.unlock() }
        return try loadBookmarksLocked()
    }

    private func loadBookmarksLocked() throws -> [ServerBookmark] {
        let data: Data
        do {
            data = try Data(contentsOf: fileURL)
        } catch CocoaError.fileReadNoSuchFile {
            return []
        }
        return try JSONDecoder().decode([ServerBookmark].self, from: data)
    }

    public func save(
        bookmark: ServerBookmark,
        serverPassword: String? = nil,
        channelPassword: String? = nil
    ) throws {
        lock.lock()
        defer { lock.unlock() }
        var list = try loadBookmarksLocked()
        if let idx = list.firstIndex(where: { $0.id == bookmark.id }) {
            list[idx] = bookmark
        } else {
            list.append(bookmark)
        }
        try writeAtomically(list)

        if let serverPassword {
            try updateSecret(serverPassword, account: serverPasswordKey(bookmark.id))
        }
        if let channelPassword {
            try updateSecret(channelPassword, account: channelPasswordKey(bookmark.id))
        }
    }

    public func delete(id: UUID) throws {
        try delete(id: id, expected: nil)
    }

    package enum DeletionFailure: Error { case changedBookmark }

    package func deleteIfUnchanged(_ bookmark: ServerBookmark) throws {
        try delete(id: bookmark.id, expected: bookmark)
    }

    private func delete(id: UUID, expected: ServerBookmark?) throws {
        lock.lock()
        defer { lock.unlock() }
        var list = try loadBookmarksLocked()
        if let expected, list.first(where: { $0.id == id }) != expected {
            throw DeletionFailure.changedBookmark
        }
        list.removeAll { $0.id == id }
        try writeAtomically(list)
        try secrets.deleteSecret(account: serverPasswordKey(id))
        try secrets.deleteSecret(account: channelPasswordKey(id))
    }

    public func loadServerPassword(for id: UUID) throws -> String {
        try secrets.loadSecret(account: serverPasswordKey(id)) ?? ""
    }

    public func loadChannelPassword(for id: UUID) throws -> String {
        try secrets.loadSecret(account: channelPasswordKey(id)) ?? ""
    }

    private func updateSecret(_ value: String, account: String) throws {
        if value.isEmpty {
            try secrets.deleteSecret(account: account)
        } else {
            try secrets.saveSecret(value, account: account)
        }
    }

    private func writeAtomically(_ list: [ServerBookmark]) throws {
        let dir = fileURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try excludeFromBackup(dir)
        let data = try JSONEncoder().encode(list)
        try data.write(to: fileURL, options: [.atomic])
        try excludeFromBackup(fileURL)
    }

    private func excludeFromBackup(_ url: URL) throws {
        var target = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try target.setResourceValues(values)
    }

    private func serverPasswordKey(_ id: UUID) -> String { "bookmark.\(id.uuidString).server_pw" }
    private func channelPasswordKey(_ id: UUID) -> String { "bookmark.\(id.uuidString).channel_pw" }
}
