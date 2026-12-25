import Foundation
import Security
import XCTest

@testable import Ts3SessionKit

private final class MockKeychainOperations: KeychainOperations, @unchecked Sendable {
    private let lock = NSLock()
    var loadStatus: OSStatus = errSecSuccess
    var updateStatus: OSStatus = errSecSuccess
    var addStatus: OSStatus = errSecSuccess
    var deleteStatus: OSStatus = errSecSuccess
    var storedData: Data? = Data("old-identity".utf8)
    private(set) var updateCalls = 0
    private(set) var addCalls = 0
    private(set) var deleteCalls = 0

    func copyData(_: CFDictionary) -> (OSStatus, Data?) {
        lock.withLock { (loadStatus, storedData) }
    }

    func update(_: CFDictionary, _ attributes: CFDictionary) -> OSStatus {
        lock.withLock {
            updateCalls += 1
            if updateStatus == errSecSuccess {
                storedData = valueData(attributes)
            }
            return updateStatus
        }
    }

    func add(_ attributes: CFDictionary) -> OSStatus {
        lock.withLock {
            addCalls += 1
            if addStatus == errSecSuccess {
                storedData = valueData(attributes)
            }
            return addStatus
        }
    }

    func delete(_: CFDictionary) -> OSStatus {
        lock.withLock {
            deleteCalls += 1
            if deleteStatus == errSecSuccess || deleteStatus == errSecItemNotFound {
                storedData = nil
            }
            return deleteStatus
        }
    }

    private func valueData(_ attributes: CFDictionary) -> Data? {
        (attributes as NSDictionary)[kSecValueData as String] as? Data
    }
}

final class KeychainIdentityStoreTests: XCTestCase {
    func testLoadDistinguishesMissingItemFromKeychainAndEncodingErrors() throws {
        let operations = MockKeychainOperations()
        let store = KeychainIdentityStore(operations: operations)

        operations.storedData = nil
        operations.loadStatus = errSecItemNotFound
        XCTAssertNil(try store.loadIdentityMaterial())

        operations.loadStatus = errSecInteractionNotAllowed
        XCTAssertThrowsError(try store.loadIdentityMaterial()) { error in
            XCTAssertEqual(error as? IdentityStoreError, .keychainStatus(errSecInteractionNotAllowed))
        }

        operations.loadStatus = errSecSuccess
        operations.storedData = Data([0xFF, 0xFE, 0xFD])
        XCTAssertThrowsError(try store.loadIdentityMaterial()) { error in
            XCTAssertEqual(error as? IdentityStoreError, .encodingFailed)
        }
    }

    func testSaveUpdatesExistingItemWithoutDeleteOrAdd() throws {
        let operations = MockKeychainOperations()
        let store = KeychainIdentityStore(operations: operations)

        try store.saveIdentityMaterial("new-identity")

        XCTAssertEqual(operations.updateCalls, 1)
        XCTAssertEqual(operations.addCalls, 0)
        XCTAssertEqual(operations.deleteCalls, 0)
        XCTAssertEqual(try store.loadIdentityMaterial(), "new-identity")
    }

    func testSaveAddsOnlyWhenUpdateReportsMissingItem() throws {
        let operations = MockKeychainOperations()
        operations.updateStatus = errSecItemNotFound
        operations.storedData = nil
        let store = KeychainIdentityStore(operations: operations)

        try store.saveIdentityMaterial("first-identity")

        XCTAssertEqual(operations.updateCalls, 1)
        XCTAssertEqual(operations.addCalls, 1)
        XCTAssertEqual(operations.deleteCalls, 0)
        XCTAssertEqual(try store.loadIdentityMaterial(), "first-identity")
    }

    func testUpdateFailurePreservesExistingIdentityAndNeverAddsOrDeletes() {
        let operations = MockKeychainOperations()
        operations.updateStatus = errSecInteractionNotAllowed
        let store = KeychainIdentityStore(operations: operations)

        XCTAssertThrowsError(try store.saveIdentityMaterial("replacement")) { error in
            XCTAssertEqual(error as? IdentityStoreError, .keychainStatus(errSecInteractionNotAllowed))
        }

        XCTAssertEqual(operations.updateCalls, 1)
        XCTAssertEqual(operations.addCalls, 0)
        XCTAssertEqual(operations.deleteCalls, 0)
        XCTAssertEqual(operations.storedData, Data("old-identity".utf8))
    }

    func testAddFailureNeverDeletesAnExistingIdentity() {
        let operations = MockKeychainOperations()
        operations.updateStatus = errSecItemNotFound
        operations.addStatus = errSecAuthFailed
        let store = KeychainIdentityStore(operations: operations)

        XCTAssertThrowsError(try store.saveIdentityMaterial("replacement")) { error in
            XCTAssertEqual(error as? IdentityStoreError, .keychainStatus(errSecAuthFailed))
        }

        XCTAssertEqual(operations.updateCalls, 1)
        XCTAssertEqual(operations.addCalls, 1)
        XCTAssertEqual(operations.deleteCalls, 0)
        XCTAssertEqual(operations.storedData, Data("old-identity".utf8))
    }

    func testDeletePropagatesUnexpectedKeychainFailure() {
        let operations = MockKeychainOperations()
        operations.deleteStatus = errSecInteractionNotAllowed
        let store = KeychainIdentityStore(operations: operations)

        XCTAssertThrowsError(try store.deleteIdentityMaterial()) { error in
            XCTAssertEqual(error as? IdentityStoreError, .keychainStatus(errSecInteractionNotAllowed))
        }
        XCTAssertEqual(operations.storedData, Data("old-identity".utf8))
    }
}
