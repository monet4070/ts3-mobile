package io.github.ts3mobile.app.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun resetCorruptPreferences(storeName: String): ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler {
        System.err.println("TS3_STORAGE: replaced corrupt $storeName preferences")
        emptyPreferences()
    }

/** Preserves the damaged personal archive until the user explicitly clears this store. */
internal class ConfirmedPreferencesReset(storeName: String) {
    private val lock = Mutex()

    @Volatile private var allowed = false
    val handler =
        ReplaceFileCorruptionHandler<Preferences> { corruption ->
            if (!allowed) throw corruption
            System.err.println("TS3_STORAGE: cleared corrupt $storeName preferences on request")
            emptyPreferences()
        }

    suspend fun clear(
        store: DataStore<Preferences>,
        key: Preferences.Key<String>,
        deleteKey: () -> Unit = {},
        canClear: (String?) -> Boolean = { true },
    ) {
        lock.withLock {
            allowed = true
            try {
                store.edit {
                    if (canClear(it[key])) {
                        deleteKey()
                        it.remove(key)
                    }
                }
            } finally {
                allowed = false
            }
        }
    }
}
