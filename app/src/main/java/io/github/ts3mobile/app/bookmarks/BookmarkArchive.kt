package io.github.ts3mobile.app.bookmarks

import android.security.keystore.KeyPermanentlyInvalidatedException
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.MalformedLocalCipherPayload
import io.github.ts3mobile.app.crypto.MissingLocalCipherKey
import io.github.ts3mobile.app.crypto.UnusableLocalCipherKey
import java.io.IOException
import javax.crypto.BadPaddingException

internal fun <T> decodeBookmarkArchive(
    payload: String,
    maxChars: Int,
    cipher: KeystorePayloadCipher,
    decode: (ByteArray) -> T,
): T {
    if (payload.length > maxChars) throw UnreadableBookmarkArchive(MalformedLocalCipherPayload())
    val plaintext =
        try {
            cipher.decrypt(payload)
        } catch (error: Exception) {
            when (error) {
                is MalformedLocalCipherPayload, is MissingLocalCipherKey, is UnusableLocalCipherKey,
                is KeyPermanentlyInvalidatedException, is BadPaddingException,
                -> throw UnreadableBookmarkArchive(error)
                else -> throw error
            }
        }
    return try {
        decode(plaintext)
    } catch (error: IllegalArgumentException) {
        throw UnreadableBookmarkArchive(error)
    } catch (error: IOException) {
        throw UnreadableBookmarkArchive(error)
    } finally {
        plaintext.fill(0)
    }
}

internal class UnreadableBookmarkArchive(cause: Throwable) : IllegalStateException("Bookmark storage cannot be decoded", cause)

/** Revalidate the current ciphertext inside the same transaction that would clear it. */
internal fun canClearBookmarkArchive(
    payload: String?,
    decode: (String) -> Unit,
): Boolean {
    if (payload == null) return true
    return try {
        decode(payload)
        false
    } catch (_: UnreadableBookmarkArchive) {
        true
    }
}
