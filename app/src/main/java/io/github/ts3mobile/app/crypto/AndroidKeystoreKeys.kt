package io.github.ts3mobile.app.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Alias remains a Vault-owned constant. No cache, read-time generation or unusable-alias replacement. */
internal class AndroidKeystoreKeys(private val alias: String) : PayloadKeyAccess {
    override fun findExistingKey(): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(alias, null) ?: return null
        return key as? SecretKey ?: throw UnusableLocalCipherKey()
    }

    override fun findKeyForDecryption(): SecretKey? {
        val key = findExistingKey()
        // Legacy AndroidKeyStore checks key existence via a boolean that can also indicate a service failure.
        if (key == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            throw KeyStoreException("Unable to verify whether the local encryption key exists")
        }
        return key
    }

    fun delete() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }

    override fun getOrCreateKeyForNewData(): SecretKey {
        findExistingKey()?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }
}

internal class UnusableLocalCipherKey : InvalidKeyException("Stored local encryption key is unusable")
