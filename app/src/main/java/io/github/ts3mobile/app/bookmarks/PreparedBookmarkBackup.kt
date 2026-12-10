package io.github.ts3mobile.app.bookmarks

import io.github.ts3mobile.app.identity.documents.BackupDocument
import io.github.ts3mobile.app.identity.documents.UnverifiedBackupDocument
import java.security.MessageDigest

/** Sensitive operation resource; never a data class, observable state, or persisted model. */
internal class PreparedBookmarkBackup private constructor(
    private val container: ByteArray,
    private val passphrase: CharArray,
    private val expectedDigest: ByteArray,
    val exportedCount: Int,
    val includesPasswords: Boolean,
    private val codec: BookmarkBackupCodec,
) : AutoCloseable {
    fun writeAndVerify(document: BackupDocument) {
        try {
            document.openWrite().use { it.write(container) }
            val readback = document.openRead().use(codec::readBounded)
            try {
                val plaintext = codec.decrypt(readback, passphrase)
                try {
                    if (!MessageDigest.isEqual(expectedDigest, digest(plaintext))) throw UnverifiedBackupDocument()
                } finally {
                    plaintext.fill(0)
                }
            } finally {
                readback.fill(0)
            }
        } catch (_: Exception) {
            throw UnverifiedBackupDocument()
        }
    }

    override fun close() {
        container.fill(0)
        passphrase.fill('\u0000')
        expectedDigest.fill(0)
    }

    companion object {
        fun prepare(
            entries: List<ServerBookmark>,
            includePasswords: Boolean,
            password: CharArray,
            codec: BookmarkBackupCodec = BookmarkBackupCodec(),
        ): PreparedBookmarkBackup {
            val plaintext = codec.encodePlaintext(entries, includePasswords)
            val passphrase = password.copyOf()
            try {
                val encrypted = codec.encrypt(plaintext, passphrase)
                return PreparedBookmarkBackup(
                    container = encrypted,
                    passphrase = passphrase,
                    expectedDigest = digest(plaintext),
                    exportedCount = entries.size,
                    includesPasswords = includePasswords,
                    codec = codec,
                )
            } catch (error: Exception) {
                passphrase.fill('\u0000')
                throw error
            } finally {
                plaintext.fill(0)
            }
        }

        private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
