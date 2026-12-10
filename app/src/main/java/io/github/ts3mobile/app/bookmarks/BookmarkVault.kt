package io.github.ts3mobile.app.bookmarks

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.crypto.AndroidKeystoreKeys
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.settings.ConfirmedPreferencesReset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val bookmarkReset = ConfirmedPreferencesReset("bookmarks")
private val bookmarkKeys = AndroidKeystoreKeys("ts3_mobile_bookmarks_v1")
private val Context.bookmarksDataStore by preferencesDataStore(name = "ts3_bookmarks", corruptionHandler = bookmarkReset.handler)

/** One independent ciphertext snapshot. Failed decryption never overwrites the file. */
internal class BookmarkVault(
    private val store: DataStore<Preferences>,
    private val cipher: KeystorePayloadCipher,
    private val reset: ConfirmedPreferencesReset = bookmarkReset,
    private val deleteKey: () -> Unit = {},
) : BookmarkStore {
    constructor(
        context: Context,
        store: DataStore<Preferences> = context.applicationContext.bookmarksDataStore,
    ) : this(store, KeystorePayloadCipher(bookmarkKeys), deleteKey = bookmarkKeys::delete)

    private val payloadKey = stringPreferencesKey("encrypted_bookmarks")

    override suspend fun read(): List<ServerBookmark> = withContext(Dispatchers.IO) { decrypt(store.data.first()[payloadKey]) }

    override suspend fun save(entry: ServerBookmark) = mutate { BookmarkCodec.save(it, entry) }

    override suspend fun saveValidated(
        entry: ServerBookmark,
        contextValid: () -> Boolean,
    ) = mutate {
        if (!contextValid()) throw BookmarkContextChanged()
        BookmarkCodec.save(it, entry)
    }

    override suspend fun remove(entry: ServerBookmark) = mutate { BookmarkCodec.remove(it, entry) }

    override suspend fun importMerged(incoming: List<ServerBookmark>): BookmarkImportPlan =
        withContext(Dispatchers.IO) {
            lateinit var plan: BookmarkImportPlan
            store.edit { preferences ->
                val existing = decrypt(preferences[payloadKey])
                plan = planBookmarkImport(existing, incoming)
                preferences[payloadKey] = encrypt(plan.merged)
            }
            plan
        }

    override suspend fun clear() =
        withContext(Dispatchers.IO + NonCancellable) {
            reset.clear(store, payloadKey, deleteKey) { payload -> canClearBookmarkArchive(payload) { decrypt(it) } }
        }

    private suspend fun mutate(transform: (List<ServerBookmark>) -> List<ServerBookmark>): List<ServerBookmark> =
        withContext(Dispatchers.IO) {
            var updated = emptyList<ServerBookmark>()
            store.edit { preferences ->
                updated = transform(decrypt(preferences[payloadKey]))
                preferences[payloadKey] = encrypt(updated)
            }
            updated
        }

    private fun encrypt(entries: List<ServerBookmark>): String {
        val archive = BookmarkCodec.encode(entries)
        return try {
            cipher.encrypt(archive).also { require(it.length <= MAX_PAYLOAD_CHARS) { "Bookmark ciphertext exceeds its size limit" } }
        } finally {
            archive.fill(0)
        }
    }

    private fun decrypt(payload: String?): List<ServerBookmark> =
        payload?.let { decodeBookmarkArchive(it, MAX_PAYLOAD_CHARS, cipher, BookmarkCodec::decode) }.orEmpty()

    private companion object {
        const val MAX_PAYLOAD_CHARS = 512 * 1024
    }
}
