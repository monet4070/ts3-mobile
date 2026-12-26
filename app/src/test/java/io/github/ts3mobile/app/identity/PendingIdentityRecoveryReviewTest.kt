package io.github.ts3mobile.app.identity

import androidx.datastore.preferences.core.edit
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.PayloadKeyAccess
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException

class PendingIdentityRecoveryReviewTest {
    @Test
    fun temporaryReadFailureMustNotPromoteTheOldUid() =
        runBlocking {
            val fixture = IdentityStoreFixture()
            val original = fixture.storage.getOrCreate()
            val revision = fixture.storage.snapshot().revision
            val replacement = Ts3IdentityCodec.generate()
            assertTrue(Ts3IdentityCodec.inspect(original).uid != Ts3IdentityCodec.inspect(replacement).uid)
            val failAt = fixture.calls + 2
            fixture.before = { if (it == failAt) throw IOException() }
            val interrupted = runCatching { fixture.storage.replace(replacement, revision) }
            assertEquals(IdentityFailure.STORAGE_FAILED, (interrupted.exceptionOrNull() as IdentityOperationException).failure)
            val pending = fixture.values.value
            assertNotNull(pending[IdentityStore.PENDING])
            assertTrue(String(fixture.cipher.decrypt(checkNotNull(pending[IdentityStore.ACTIVE]))) == replacement)
            val keys =
                object : PayloadKeyAccess by fixture {
                    private var reads = 0

                    override fun findKeyForDecryption() = if (++reads == 1) throw KeyStoreException() else fixture.existing
                }
            val store = IdentityStore(fixture, KeystorePayloadCipher(keys))
            val result = runCatching { store.getOrCreate() }
            assertEquals(IdentityFailure.STORAGE_FAILED, (result.exceptionOrNull() as IdentityOperationException).failure)
            assertTrue(pending == fixture.values.value)
            assertTrue(fixture.storage.readMaterial() == replacement)
        }

    @Test
    fun unavailableRecoveryCopyPreservesPendingStateUntilRetry() =
        runBlocking {
            for (key in listOf(IdentityStore.ROLLBACK, IdentityStore.UPGRADE_PREVIOUS)) {
                val fixture = IdentityStoreFixture()
                val original = fixture.storage.getOrCreate()
                fixture.edit {
                    it[key] = checkNotNull(it[IdentityStore.ACTIVE])
                    it[IdentityStore.ACTIVE] = "damaged"
                    it[IdentityStore.PENDING] = "interrupted"
                    it[IdentityStore.EVIDENCE] = "prior evidence"
                }
                val pending = fixture.values.value
                fixture.decryptionKeyFailure = KeyStoreException()
                val error = runCatching { fixture.storage.getOrCreate() }.exceptionOrNull()
                assertEquals(IdentityFailure.STORAGE_FAILED, (error as IdentityOperationException).failure)
                assertTrue(pending == fixture.values.value)
                fixture.decryptionKeyFailure = null
                assertTrue(fixture.storage.getOrCreate() == original)
                assertEquals("damaged", fixture.values.value[IdentityStore.EVIDENCE])
            }
        }
}
