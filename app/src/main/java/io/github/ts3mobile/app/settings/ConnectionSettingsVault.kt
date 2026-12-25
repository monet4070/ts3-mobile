package io.github.ts3mobile.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.crypto.AndroidKeystoreKeys
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

// The delegate owns one serialized DataStore per process; all form fields are ciphertext.
private val connectionSettingsReset = ConfirmedPreferencesReset("connection form")
private val connectionSettingsKeys = AndroidKeystoreKeys("ts3_mobile_connection_settings_v1")
private val Context.connectionSettingsDataStore by preferencesDataStore(
    name = "ts3_connection_settings",
    corruptionHandler = connectionSettingsReset.handler,
)

class ConnectionSettingsVault internal constructor(
    private val store: DataStore<Preferences>,
    private val cipher: KeystorePayloadCipher,
    private val reset: ConfirmedPreferencesReset? = null,
    private val deleteKey: () -> Unit = {},
) {
    constructor(context: Context) : this(
        context.applicationContext.connectionSettingsDataStore,
        KeystorePayloadCipher(connectionSettingsKeys),
        connectionSettingsReset,
        connectionSettingsKeys::delete,
    )

    suspend fun read(): RememberedConnection? =
        withContext(Dispatchers.IO) {
            val payload = store.data.first()[payloadKey] ?: return@withContext null
            RememberedConnectionCodec.decode(cipher.decrypt(payload))
        }

    suspend fun write(value: RememberedConnection) =
        withContext(Dispatchers.IO) {
            store.edit { preferences ->
                val plaintext = RememberedConnectionCodec.encode(value)
                try {
                    preferences[payloadKey] =
                        if (preferences[payloadKey] != null) {
                            cipher.encryptForExistingData(plaintext)
                        } else {
                            cipher.encrypt(plaintext)
                        }
                } finally {
                    plaintext.fill(0)
                }
            }
            Unit
        }

    internal suspend fun clear() {
        withContext(Dispatchers.IO + NonCancellable) {
            val handler = reset
            if (handler != null) {
                handler.clear(store, payloadKey, deleteKey)
            } else {
                try {
                    deleteKey()
                } finally {
                    store.edit { it.remove(payloadKey) }
                }
            }
        }
    }

    private companion object {
        val payloadKey = stringPreferencesKey("encrypted_form")
    }
}
