package io.github.ts3mobile.app.bookmarks

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.MissingLocalCipherKey
import io.github.ts3mobile.app.crypto.PayloadKeyAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class BookmarkArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
    private val writer = cipher { key }
    private val payload = writer.encrypt(byteArrayOf(3))

    @Test fun transientKeystoreFailuresRemainRetryableAndDoNotOfferAReset() {
        var available = false
        val provider = ProviderException("fixture provider temporarily unavailable")
        val reader = cipher { if (available) key else throw provider }
        assertSame(provider, assertThrows(ProviderException::class.java) { read(reader) })
        assertThrows(KeyStoreException::class.java) { read(cipher { throw KeyStoreException("fixture key service temporarily busy") }) }

        available = true

        assertEquals(3, read(reader))
    }

    @Test fun missingKeyWrongKeyAndInvalidPayloadOfferReset() {
        val missing = assertThrows(UnreadableBookmarkArchive::class.java) { read(cipher { null }) }
        assertTrue(missing.cause is MissingLocalCipherKey)
        assertThrows(UnreadableBookmarkArchive::class.java) { read(cipher { SecretKeySpec(ByteArray(32), "AES") }) }
        assertThrows(UnreadableBookmarkArchive::class.java) { decodeBookmarkArchive("fixture", 2048, writer) { it.size } }
        assertThrows(UnreadableBookmarkArchive::class.java) {
            decodeBookmarkArchive(payload, 2048, writer, BookmarkCodec::decode)
        }
    }

    @Test fun confirmedClearRevalidatesTheCurrentBookmarkCiphertextBeforeDeletingItsKey() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = folder.root.resolve("bookmarks.preferences_pb")
            var readKey: () -> SecretKey? = { key }
            var deletions = 0
            val vault =
                BookmarkVault(
                    PreferenceDataStoreFactory.create(scope = scope) { file },
                    cipher { readKey() },
                    deleteKey = { deletions++ },
                )
            try {
                val saved = vault.save(ServerBookmark("fixture", name = "Fixture", host = "voice.example.invalid"))
                val original = file.readBytes().toList()
                readKey = { null }
                assertTrue(runCatching { vault.read() }.exceptionOrNull() is UnreadableBookmarkArchive)

                readKey = { throw KeyStoreException("fixture query failure") }
                assertTrue(runCatching { vault.clear() }.exceptionOrNull() is KeyStoreException)
                assertEquals(0, deletions)

                readKey = { key }
                vault.clear()

                assertEquals(0, deletions)
                assertEquals(saved, vault.read())
                assertEquals(original, file.readBytes().toList())
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }

    private fun read(cipher: KeystorePayloadCipher): Int = decodeBookmarkArchive(payload, 2048, cipher) { it.single().toInt() }

    private fun cipher(findKey: () -> SecretKey?) =
        KeystorePayloadCipher(
            object : PayloadKeyAccess {
                override fun findExistingKey(): SecretKey? = findKey()

                override fun getOrCreateKeyForNewData(): SecretKey = checkNotNull(findKey())
            },
        )
}
