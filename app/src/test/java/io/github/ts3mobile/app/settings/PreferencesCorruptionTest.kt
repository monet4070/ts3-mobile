package io.github.ts3mobile.app.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PreferencesCorruptionTest {
    @get:Rule val folder = TemporaryFolder()
    private val damaged = byteArrayOf(0)
    private val payload = stringPreferencesKey("payload")

    @Test fun damagedSettingsReopenAndAcceptWrites() =
        withDamagedFile { file, scope ->
            val store = PreferenceDataStoreFactory.create(resetCorruptPreferences("fixture"), scope = scope) { file }
            assertNull(store.data.first()[payload])
            store.edit { it[payload] = "replacement" }
            assertEquals("replacement", store.data.first()[payload])
        }

    @Test fun personalArchivePreservesCorruptBytesUntilConfirmedClear() =
        withDamagedFile { file, scope ->
            val reset = ConfirmedPreferencesReset("fixture")
            val store = PreferenceDataStoreFactory.create(reset.handler, scope = scope) { file }
            assertTrue(runCatching { store.data.first() }.exceptionOrNull() is CorruptionException)
            assertArrayEquals(damaged, file.readBytes())

            reset.clear(store, payload)

            assertNull(store.data.first()[payload])
            store.edit { it[payload] = "replacement" }
            assertEquals("replacement", store.data.first()[payload])
        }

    private fun withDamagedFile(test: suspend (File, CoroutineScope) -> Unit) =
        runBlocking {
            val file = File(folder.root, "damaged.preferences_pb").apply { writeBytes(damaged) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                test(file, scope)
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
}
