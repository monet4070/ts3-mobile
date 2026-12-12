package io.github.ts3mobile.app.bookmarks

import io.github.ts3mobile.app.identity.backup.IdentityBackupException
import io.github.ts3mobile.app.identity.backup.deriveBackupKey
import io.github.ts3mobile.app.identity.backup.validateBackupPassphrase
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class BookmarkBackupFailure {
    EMPTY_BOOKMARKS,
    INVALID_PASSPHRASE,
    WRONG_FILE_IDENTITY_BACKUP,
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    UNSUPPORTED_ALGORITHM,
    RESOURCE_LIMIT,
    AUTHENTICATION_FAILED,
    CRYPTO_UNAVAILABLE,
}

/** Fixed category only. Never retain provider exception text, server details, or passphrases. */
internal class BookmarkBackupException(val failure: BookmarkBackupFailure) :
    Exception("Bookmark backup: ${failure.name}")

/**
 * Bounded, authenticated portable container for server bookmarks (`.ts3mbkm`).
 * Physically isolated from identity backups (`.ts3mbak`) by a distinct 16-byte header magic.
 */
internal class BookmarkBackupCodec(
    private val random: SecureRandom = SecureRandom(),
    private val deriveKey: (CharArray, ByteArray, Int) -> SecretKey = ::deriveBackupKey,
) {
    fun prepareEntriesForBackup(
        entries: List<ServerBookmark>,
        includePasswords: Boolean,
    ): List<ServerBookmark> {
        if (entries.isEmpty()) throw BookmarkBackupException(BookmarkBackupFailure.EMPTY_BOOKMARKS)
        if (entries.size > BookmarkCodec.MAX_ENTRIES) {
            throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
        }
        return entries.map { entry ->
            val normalized = entry.normalizedForSave().copy(identityProfileId = null)
            if (includePasswords) {
                normalized
            } else {
                normalized.copy(rememberPasswords = false, password = "", channelPassword = "")
            }
        }
    }

    fun encodePlaintext(
        entries: List<ServerBookmark>,
        includePasswords: Boolean,
    ): ByteArray {
        val prepared = prepareEntriesForBackup(entries, includePasswords)
        return try {
            BookmarkCodec.encode(prepared)
        } catch (_: IllegalArgumentException) {
            throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
        }
    }

    fun decodePlaintext(plaintext: ByteArray): List<ServerBookmark> =
        try {
            BookmarkCodec.decode(plaintext)
        } catch (_: IllegalArgumentException) {
            throw BookmarkBackupException(BookmarkBackupFailure.INVALID_FORMAT)
        } catch (_: IOException) {
            throw BookmarkBackupException(BookmarkBackupFailure.INVALID_FORMAT)
        }

    fun encrypt(
        plaintext: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        validatePassphrase(passphrase)
        if (plaintext.isEmpty() || plaintext.size > MAX_PAYLOAD_BYTES) {
            throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
        }
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val header =
            ByteBuffer.allocate(HEADER_BYTES)
                .put(MAGIC)
                .putShort(1)
                .put(1)
                .put(1)
                .putInt(EXPORT_ITERATIONS)
                .putInt(plaintext.size)
                .put(salt)
                .put(nonce)
                .array()
        return crypto {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, EXPORT_ITERATIONS), GCMParameterSpec(128, nonce))
            cipher.updateAAD(header)
            header + cipher.doFinal(plaintext)
        }
    }

    fun decrypt(
        container: ByteArray,
        passphrase: CharArray,
    ): ByteArray {
        validatePassphrase(passphrase)
        val parsed = parse(container)
        return crypto {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, parsed.salt, parsed.iterations), GCMParameterSpec(128, parsed.nonce))
            cipher.updateAAD(container, 0, HEADER_BYTES)
            cipher.doFinal(container, HEADER_BYTES, container.size - HEADER_BYTES)
        }
    }

    /** Do not close caller-owned document streams. Bound actual reads, not provider metadata. */
    fun readBounded(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        while (true) {
            val remaining = MAX_FILE_BYTES - output.size()
            val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
            if (count < 0) return output.toByteArray()
            if (count == 0) {
                val byte = input.read()
                if (byte < 0) return output.toByteArray()
                if (remaining == 0) throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
                output.write(byte)
            } else {
                if (count > remaining) throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
                output.write(buffer, 0, count)
            }
        }
    }

    private fun validatePassphrase(passphrase: CharArray) {
        try {
            validateBackupPassphrase(passphrase)
        } catch (_: IdentityBackupException) {
            throw BookmarkBackupException(BookmarkBackupFailure.INVALID_PASSPHRASE)
        }
    }

    private fun parse(container: ByteArray): Header {
        if (container.size > MAX_FILE_BYTES) throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
        if (container.size >= IDENTITY_BACKUP_MAGIC.size) {
            val prefix = container.copyOfRange(0, IDENTITY_BACKUP_MAGIC.size)
            if (prefix.contentEquals(IDENTITY_BACKUP_MAGIC)) {
                throw BookmarkBackupException(BookmarkBackupFailure.WRONG_FILE_IDENTITY_BACKUP)
            }
        }
        if (container.size < HEADER_BYTES + TAG_BYTES) throw BookmarkBackupException(BookmarkBackupFailure.INVALID_FORMAT)
        val bytes = ByteBuffer.wrap(container)
        val magic = ByteArray(MAGIC.size).also(bytes::get)
        if (!magic.contentEquals(MAGIC)) throw BookmarkBackupException(BookmarkBackupFailure.INVALID_FORMAT)
        if (bytes.short.toInt() != 1) throw BookmarkBackupException(BookmarkBackupFailure.UNSUPPORTED_VERSION)
        if (bytes.get().toInt() != 1 || bytes.get().toInt() != 1) {
            throw BookmarkBackupException(BookmarkBackupFailure.UNSUPPORTED_ALGORITHM)
        }
        val iterations = bytes.int
        val payloadBytes = bytes.int
        if (iterations !in EXPORT_ITERATIONS..MAX_IMPORT_ITERATIONS || payloadBytes !in 1..MAX_PAYLOAD_BYTES) {
            throw BookmarkBackupException(BookmarkBackupFailure.RESOURCE_LIMIT)
        }
        if (container.size.toLong() != HEADER_BYTES.toLong() + payloadBytes + TAG_BYTES) {
            throw BookmarkBackupException(BookmarkBackupFailure.INVALID_FORMAT)
        }
        return Header(iterations, ByteArray(16).also(bytes::get), ByteArray(12).also(bytes::get))
    }

    private fun <T> crypto(operation: () -> T): T =
        try {
            operation()
        } catch (_: BadPaddingException) {
            throw BookmarkBackupException(BookmarkBackupFailure.AUTHENTICATION_FAILED)
        } catch (_: GeneralSecurityException) {
            throw BookmarkBackupException(BookmarkBackupFailure.CRYPTO_UNAVAILABLE)
        }

    private class Header(val iterations: Int, val salt: ByteArray, val nonce: ByteArray)

    companion object {
        const val HEADER_BYTES = 56
        const val TAG_BYTES = 16
        const val EXPORT_ITERATIONS = 600_000
        const val MAX_IMPORT_ITERATIONS = 2_000_000
        const val MAX_PAYLOAD_BYTES = BookmarkCodec.MAX_ARCHIVE_BYTES
        const val MAX_FILE_BYTES = 1_024 * 1_024
        const val DEFAULT_FILE_NAME = "ts3-mobile-bookmarks.ts3mbkm"
        private val MAGIC = "TS3M-BOOKMARKS\u0000\u0000".toByteArray(Charsets.US_ASCII)
        private val IDENTITY_BACKUP_MAGIC = "TS3M-ID-BACKUP\u0000\u0000".toByteArray(Charsets.US_ASCII)
    }
}
