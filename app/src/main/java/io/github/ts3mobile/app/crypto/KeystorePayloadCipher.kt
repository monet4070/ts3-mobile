package io.github.ts3mobile.app.crypto

import java.security.InvalidAlgorithmParameterException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/** Legacy v1 only: keep standard Base64, provider IV, tag and absence of AAD unchanged. */
internal class KeystorePayloadCipher(private val keys: PayloadKeyAccess) {
    fun encrypt(plaintext: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keys.getOrCreateKeyForNewData())
        return encode(cipher, plaintext)
    }

    /** Re-encrypts existing ciphertext without generating a replacement key if the original key is unavailable. */
    fun encryptForExistingData(plaintext: ByteArray): String {
        val key = keys.findKeyForDecryption() ?: throw MissingLocalCipherKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return encode(cipher, plaintext)
    }

    private fun encode(
        cipher: Cipher,
        plaintext: ByteArray,
    ): String {
        val encoder = Base64.getEncoder()
        return listOf("v1", encoder.encodeToString(cipher.iv), encoder.encodeToString(cipher.doFinal(plaintext))).joinToString(":")
    }

    fun decrypt(payload: String): ByteArray {
        val parts = payload.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "v1") throw MalformedLocalCipherPayload()
        // Match legacy Android Base64's tolerance of whitespace; writes never wrap.
        val decoder = Base64.getMimeDecoder()
        val (iv, encrypted) =
            try {
                decoder.decode(parts[1]) to decoder.decode(parts[2])
            } catch (error: IllegalArgumentException) {
                throw MalformedLocalCipherPayload(error)
            }
        if (iv.isEmpty() || encrypted.size < 16) throw MalformedLocalCipherPayload()
        val key = keys.findKeyForDecryption() ?: throw MissingLocalCipherKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        } catch (error: InvalidAlgorithmParameterException) {
            throw MalformedLocalCipherPayload(error)
        }
        return cipher.doFinal(encrypted)
    }
}

internal class MalformedLocalCipherPayload(cause: Throwable? = null) : IllegalArgumentException("Malformed local ciphertext", cause)
