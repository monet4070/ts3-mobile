package io.github.ts3mobile.app.ui

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainViewModel
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.MissingLocalCipherKey
import io.github.ts3mobile.app.crypto.PayloadKeyAccess
import io.github.ts3mobile.app.settings.ConnectionSettingsVault
import io.github.ts3mobile.app.settings.RememberedConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class ConnectionMemoryRecoveryTest {
    @Test
    fun unreadableSavedConnectionIsPreservedUntilExplicitResetThenCanBeSavedAgain() =
        runBlocking {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val originalPayload =
                "v1:${Base64.getEncoder().encodeToString(ByteArray(12) { 1 })}:" +
                    Base64.getEncoder().encodeToString(ByteArray(16) { 2 })
            val store = MemoryStore()
            store.edit { it[PAYLOAD_KEY] = originalPayload }
            val keys = FailingReadKeys()
            val vault = ConnectionSettingsVault(store, KeystorePayloadCipher(keys))

            assertThrows(MissingLocalCipherKey::class.java) {
                runBlocking {
                    vault.write(RememberedConnection("overwrite.example.invalid", "9987", "Fixture", "fixture"))
                }
            }
            assertEquals(originalPayload, store.payload())
            assertEquals(0, keys.generated)

            withContext(Dispatchers.Main.immediate) {
                val model = MainViewModel(app, vault)
                try {
                    withTimeout(5_000) { model.form.first { it.memoryRecoveryRequired } }
                    assertTrue(model.form.value.memoryError)
                    model.setHost("edited.example.invalid")
                    model.setNickname("Edited Fixture")
                    delay(400)
                    assertTrue(model.form.value.memoryError)
                    assertTrue(model.form.value.memoryRecoveryRequired)
                    assertEquals(originalPayload, store.payload())
                    assertEquals(0, keys.generated)

                    model.submitAndRemember()
                    withTimeout(5_000) { while (model.pendingConnection == null) delay(20) }
                    assertEquals("edited.example.invalid", model.pendingConnection?.config?.host)
                    delay(200)
                    assertEquals(originalPayload, store.payload())
                    assertEquals(0, keys.generated)

                    model.resetSavedConnectionMemory()
                    withTimeout(5_000) { model.form.first { !it.memoryRecoveryRequired && !it.memoryError } }
                    assertNull(store.payload())

                    model.setHost("fresh.example.invalid")
                    withTimeout(5_000) { while (store.payload() == null) delay(20) }
                    assertTrue(keys.generated > 0)
                    assertEquals(false, model.form.value.memoryError)
                } finally {
                    model.viewModelScope.cancel()
                }
            }
        }

    private class MemoryStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }

        fun payload(): String? = state.value[PAYLOAD_KEY]
    }

    private class FailingReadKeys : PayloadKeyAccess {
        private val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        var generated = 0

        override fun findExistingKey(): SecretKey? = null

        override fun findKeyForDecryption(): SecretKey? = null

        override fun getOrCreateKeyForNewData(): SecretKey {
            generated++
            return key
        }
    }

    private companion object {
        val PAYLOAD_KEY = stringPreferencesKey("encrypted_form")
    }
}
