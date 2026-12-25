import CommonCrypto
import CryptoKit
import Foundation
import Security

public enum IdentityBackupFailure: String, Error, Equatable, Sendable {
    case invalidPassphrase
    case invalidFormat
    case unsupportedVersion
    case unsupportedAlgorithm
    case resourceLimit
    case authenticationFailed
    case cryptoUnavailable
}

/// Bounded, authenticated portable `TS3M-ID-BACKUP` container codec byte-for-byte
/// interoperable with Android's `IdentityBackupCodec.kt` and `tools/check-identity-backup-vector.mjs`.
public struct IdentityBackupCodec: Sendable {
    public static let headerBytes = 56
    public static let tagBytes = 16
    public static let exportIterations: UInt32 = 600_000
    public static let maxImportIterations: UInt32 = 2_000_000
    public static let maxPayloadBytes = 64 * 1_024
    public static let maxFileBytes = 1_024 * 1_024
    public static let maxDesktopIniFileBytes = 64 * 1_024
    public static let magic = Data("TS3M-ID-BACKUP\0\0".utf8)

    public init() {}

    /// Reads a user-selected file with a hard byte cap, checking file size before
    /// allocating the whole body and still re-checking after a bounded stream read.
    public static func readBoundedFile(at url: URL, maxBytes: Int) throws -> Data {
        let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        if values.isRegularFile == false {
            throw IdentityBackupFailure.invalidFormat
        }
        if let size = values.fileSize, size > maxBytes {
            throw IdentityBackupFailure.resourceLimit
        }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var data = Data()
        while data.count <= maxBytes {
            let remaining = maxBytes + 1 - data.count
            let chunk = try handle.read(upToCount: remaining) ?? Data()
            if chunk.isEmpty { break }
            data.append(chunk)
        }
        if data.count > maxBytes {
            throw IdentityBackupFailure.resourceLimit
        }
        return data
    }

    public static func isValidPassphrase(_ passphrase: String) -> Bool {
        do {
            try validatePassphrase(passphrase)
            return true
        } catch {
            return false
        }
    }

    /// Exact Unicode validation matching Android's `validateBackupPassphrase` (no trim/normalization).
    public static func validatePassphrase(_ passphrase: String) throws {
        guard passphrase.utf16.count <= 2_048 else {
            throw IdentityBackupFailure.invalidPassphrase
        }
        var scalarCount = 0
        var hasNonWhitespace = false
        for scalar in passphrase.unicodeScalars {
            scalarCount += 1
            if !CharacterSet.whitespacesAndNewlines.contains(scalar) {
                hasNonWhitespace = true
            }
        }
        guard (12...1_024).contains(scalarCount), hasNonWhitespace else {
            throw IdentityBackupFailure.invalidPassphrase
        }
    }

    public func encrypt(plaintext: Data, passphrase: String) throws -> Data {
        try Self.validatePassphrase(passphrase)
        guard !plaintext.isEmpty, plaintext.count <= Self.maxPayloadBytes else {
            throw IdentityBackupFailure.resourceLimit
        }
        let salt = try randomBytes(count: 16)
        let nonce = try randomBytes(count: 12)
        return try encrypt(
            plaintext: plaintext,
            passphrase: passphrase,
            salt: salt,
            nonce: nonce,
            iterations: Self.exportIterations
        )
    }

    internal func encrypt(
        plaintext: Data,
        passphrase: String,
        salt: Data,
        nonce: Data,
        iterations: UInt32
    ) throws -> Data {
        try Self.validatePassphrase(passphrase)
        guard !plaintext.isEmpty, plaintext.count <= Self.maxPayloadBytes,
              salt.count == 16, nonce.count == 12,
              (Self.exportIterations...Self.maxImportIterations).contains(iterations) else {
            throw IdentityBackupFailure.resourceLimit
        }
        let header = buildHeader(
            iterations: iterations,
            payloadBytes: UInt32(plaintext.count),
            salt: salt,
            nonce: nonce
        )
        var rawKey = try deriveKey(passphrase: passphrase, salt: salt, iterations: iterations)
        defer { wipeBytes(&rawKey) }

        do {
            let key = SymmetricKey(data: rawKey)
            let gcmNonce = try AES.GCM.Nonce(data: nonce)
            let sealed = try AES.GCM.seal(plaintext, using: key, nonce: gcmNonce, authenticating: header)
            var out = Data(capacity: header.count + sealed.ciphertext.count + sealed.tag.count)
            out.append(header)
            out.append(sealed.ciphertext)
            out.append(sealed.tag)
            return out
        } catch {
            throw IdentityBackupFailure.cryptoUnavailable
        }
    }

    public func decrypt(container: Data, passphrase: String) throws -> Data {
        try Self.validatePassphrase(passphrase)
        let parsed = try parseHeader(container)

        var rawKey = try deriveKey(
            passphrase: passphrase,
            salt: parsed.salt,
            iterations: parsed.iterations
        )
        defer { wipeBytes(&rawKey) }

        let header = container.prefix(Self.headerBytes)
        let ciphertextStart = Self.headerBytes
        let ciphertextEnd = ciphertextStart + parsed.payloadBytes
        let ciphertext = container[ciphertextStart..<ciphertextEnd]
        let tag = container[ciphertextEnd..<(ciphertextEnd + Self.tagBytes)]

        do {
            let key = SymmetricKey(data: rawKey)
            let gcmNonce = try AES.GCM.Nonce(data: parsed.nonce)
            let box = try AES.GCM.SealedBox(nonce: gcmNonce, ciphertext: ciphertext, tag: tag)
            return try AES.GCM.open(box, using: key, authenticating: header)
        } catch CryptoKitError.authenticationFailure {
            throw IdentityBackupFailure.authenticationFailed
        } catch {
            throw IdentityBackupFailure.authenticationFailed
        }
    }

    private struct ParsedHeader {
        let iterations: UInt32
        let payloadBytes: Int
        let salt: Data
        let nonce: Data
    }

    private func buildHeader(
        iterations: UInt32,
        payloadBytes: UInt32,
        salt: Data,
        nonce: Data
    ) -> Data {
        var header = Data(capacity: Self.headerBytes)
        header.append(Self.magic)
        appendBigEndian(UInt16(1), to: &header)
        header.append(1) // KDF: PBKDF2-HMAC-SHA256
        header.append(1) // Cipher: AES-256-GCM
        appendBigEndian(iterations, to: &header)
        appendBigEndian(payloadBytes, to: &header)
        header.append(salt)
        header.append(nonce)
        return header
    }

    private func parseHeader(_ container: Data) throws -> ParsedHeader {
        guard container.count <= Self.maxFileBytes else {
            throw IdentityBackupFailure.resourceLimit
        }
        guard container.count >= Self.headerBytes + Self.tagBytes else {
            throw IdentityBackupFailure.invalidFormat
        }
        let bytes = [UInt8](container.prefix(Self.headerBytes))
        guard Data(bytes[0..<16]) == Self.magic else {
            throw IdentityBackupFailure.invalidFormat
        }
        let version = (UInt16(bytes[16]) << 8) | UInt16(bytes[17])
        guard version == 1 else {
            throw IdentityBackupFailure.unsupportedVersion
        }
        guard bytes[18] == 1, bytes[19] == 1 else {
            throw IdentityBackupFailure.unsupportedAlgorithm
        }
        let iterations = readUInt32BE(bytes, offset: 20)
        let payloadLen = readUInt32BE(bytes, offset: 24)
        guard (Self.exportIterations...Self.maxImportIterations).contains(iterations),
              payloadLen >= 1,
              Int(payloadLen) <= Self.maxPayloadBytes else {
            throw IdentityBackupFailure.resourceLimit
        }
        let expectedSize = Self.headerBytes + Int(payloadLen) + Self.tagBytes
        guard container.count == expectedSize else {
            throw IdentityBackupFailure.invalidFormat
        }
        return ParsedHeader(
            iterations: iterations,
            payloadBytes: Int(payloadLen),
            salt: Data(bytes[28..<44]),
            nonce: Data(bytes[44..<56])
        )
    }

    private func deriveKey(passphrase: String, salt: Data, iterations: UInt32) throws -> [UInt8] {
        var passwordUtf8 = Array(passphrase.utf8)
        defer { wipeBytes(&passwordUtf8) }
        var derived = [UInt8](repeating: 0, count: 32)
        let status = passwordUtf8.withUnsafeBufferPointer { pwBuf in
            salt.withUnsafeBytes { saltBuf in
                CCKeyDerivationPBKDF(
                    CCPBKDFAlgorithm(kCCPBKDF2),
                    pwBuf.baseAddress?.withMemoryRebound(to: Int8.self, capacity: pwBuf.count) { $0 },
                    pwBuf.count,
                    saltBuf.bindMemory(to: UInt8.self).baseAddress,
                    salt.count,
                    CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                    iterations,
                    &derived,
                    derived.count
                )
            }
        }
        guard status == kCCSuccess else {
            wipeBytes(&derived)
            throw IdentityBackupFailure.cryptoUnavailable
        }
        return derived
    }

    private func randomBytes(count: Int) throws -> Data {
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        guard status == errSecSuccess else {
            throw IdentityBackupFailure.cryptoUnavailable
        }
        return Data(bytes)
    }

    private func appendBigEndian<T: FixedWidthInteger>(_ value: T, to data: inout Data) {
        var be = value.bigEndian
        withUnsafeBytes(of: &be) { data.append(contentsOf: $0) }
    }

    private func readUInt32BE(_ bytes: [UInt8], offset: Int) -> UInt32 {
        (UInt32(bytes[offset]) << 24)
            | (UInt32(bytes[offset + 1]) << 16)
            | (UInt32(bytes[offset + 2]) << 8)
            | UInt32(bytes[offset + 3])
    }

    private func wipeBytes(_ buffer: inout [UInt8]) {
        for i in buffer.indices {
            buffer[i] = 0
        }
    }
}
