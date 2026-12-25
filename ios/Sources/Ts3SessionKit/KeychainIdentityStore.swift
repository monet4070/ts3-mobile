import Foundation
import Security

public enum IdentityStoreError: Error, Sendable, Equatable {
    case encodingFailed
    case keychainStatus(OSStatus)
}

public protocol IdentityStore: Sendable {
    func loadIdentityMaterial() throws -> String?
    func saveIdentityMaterial(_ material: String) throws
    func deleteIdentityMaterial() throws
}

protocol KeychainOperations: Sendable {
    func copyData(_ query: CFDictionary) -> (OSStatus, Data?)
    func update(_ query: CFDictionary, _ attributes: CFDictionary) -> OSStatus
    func add(_ attributes: CFDictionary) -> OSStatus
    func delete(_ query: CFDictionary) -> OSStatus
}

struct SystemKeychainOperations: KeychainOperations {
    func copyData(_ query: CFDictionary) -> (OSStatus, Data?) {
        var result: AnyObject?
        let status = SecItemCopyMatching(query, &result)
        return (status, result as? Data)
    }

    func update(_ query: CFDictionary, _ attributes: CFDictionary) -> OSStatus {
        SecItemUpdate(query, attributes)
    }

    func add(_ attributes: CFDictionary) -> OSStatus {
        SecItemAdd(attributes, nil)
    }

    func delete(_ query: CFDictionary) -> OSStatus {
        SecItemDelete(query)
    }
}

/// Persists TS3 identity INI material in the system Keychain (`AfterFirstUnlockThisDeviceOnly`).
/// Updates existing items first so a failed save can never delete the prior identity.
public struct KeychainIdentityStore: IdentityStore, Sendable {
    public let service: String
    public let account: String
    private let operations: any KeychainOperations

    public init(
        service: String = "io.github.ts3mobile.identity",
        account: String = "default-ts3-identity"
    ) {
        self.init(service: service, account: account, operations: SystemKeychainOperations())
    }

    init(
        service: String = "io.github.ts3mobile.identity",
        account: String = "default-ts3-identity",
        operations: any KeychainOperations
    ) {
        self.service = service
        self.account = account
        self.operations = operations
    }

    public func loadIdentityMaterial() throws -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        let (status, resultData) = operations.copyData(query as CFDictionary)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else {
            throw IdentityStoreError.keychainStatus(status)
        }
        guard let data = resultData, let text = String(data: data, encoding: .utf8) else {
            throw IdentityStoreError.encodingFailed
        }
        return text
    }

    public func saveIdentityMaterial(_ material: String) throws {
        guard let data = material.data(using: .utf8) else {
            throw IdentityStoreError.encodingFailed
        }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let updateStatus = operations.update(query as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return
        }
        guard updateStatus == errSecItemNotFound else {
            throw IdentityStoreError.keychainStatus(updateStatus)
        }
        var addQuery = query
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let addStatus = operations.add(addQuery as CFDictionary)
        guard addStatus == errSecSuccess else {
            throw IdentityStoreError.keychainStatus(addStatus)
        }
    }

    public func deleteIdentityMaterial() throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let status = operations.delete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw IdentityStoreError.keychainStatus(status)
        }
    }
}

/// Deterministic in-memory store for automated unit tests (never touches system Keychain).
public final class InMemoryIdentityStore: IdentityStore, @unchecked Sendable {
    private let lock = NSLock()
    private var material: String?

    public init(initial: String? = nil) {
        self.material = initial
    }

    public func loadIdentityMaterial() throws -> String? {
        lock.lock()
        defer { lock.unlock() }
        return material
    }

    public func saveIdentityMaterial(_ material: String) throws {
        lock.lock()
        defer { lock.unlock() }
        self.material = material
    }

    public func deleteIdentityMaterial() throws {
        lock.lock()
        defer { lock.unlock() }
        self.material = nil
    }
}
