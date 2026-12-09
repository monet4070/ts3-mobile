package io.github.ts3mobile.app.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.PayloadKeyAccess
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@OptIn(ExperimentalCoroutinesApi::class)
class ParticipantAudioPreferencesTest {
    @get:Rule val temp = TemporaryFolder()

    private val keys = TestKeys()
    private val cipher = KeystorePayloadCipher(keys)

    @Test
    fun persistsStableUidsSkipsSessionKeysAndRemovesDefaults() =
        runTest {
            val file = temp.newFile("participant_audio.preferences_pb")
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val prefs = ParticipantAudioPreferences(store, scope, cipher)
            advanceUntilIdle()

            prefs.record("uid-alice", ParticipantAudioSettings(volumePercent = 65, muted = false))
            prefs.record("uid-bob", ParticipantAudioSettings(volumePercent = 100, muted = true))
            prefs.record("session:12", ParticipantAudioSettings(volumePercent = 40, muted = true))
            advanceUntilIdle()

            assertEquals(
                mapOf(
                    "uid-alice" to ParticipantAudioSettings(volumePercent = 65, muted = false),
                    "uid-bob" to ParticipantAudioSettings(volumePercent = 100, muted = true),
                ),
                prefs.state.value.entries,
            )

            assertFalse(file.readBytes().decodeToString().contains("uid-alice"))
            assertFalse(file.readBytes().decodeToString().contains("uid-bob"))

            // Reload into a fresh controller instance to verify persistence round-trip.
            val reloaded = ParticipantAudioPreferences(store, scope, cipher)
            advanceUntilIdle()
            assertEquals(prefs.state.value.entries, reloaded.state.value.entries)

            // Returning a user to default (100%, unmuted) removes them from persisted storage.
            reloaded.record("uid-alice", ParticipantAudioSettings())
            advanceUntilIdle()
            assertFalse("uid-alice" in reloaded.state.value.entries)
            assertTrue("uid-bob" in reloaded.state.value.entries)
        }

    @Test
    fun enforcesLruBoundAndStopsRecordingWhenDisabled() =
        runTest {
            val file = temp.newFile("participant_audio_lru.preferences_pb")
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val prefs = ParticipantAudioPreferences(store, scope, cipher, maxEntries = 2)
            advanceUntilIdle()

            prefs.record("uid-1", ParticipantAudioSettings(volumePercent = 50))
            prefs.record("uid-2", ParticipantAudioSettings(volumePercent = 60))
            // Touch uid-1 so uid-2 becomes the eldest.
            prefs.record("uid-1", ParticipantAudioSettings(volumePercent = 55))
            prefs.record("uid-3", ParticipantAudioSettings(volumePercent = 70))
            advanceUntilIdle()

            assertEquals(listOf("uid-1", "uid-3"), prefs.state.value.entries.keys.toList())

            prefs.setEnabled(false)
            advanceUntilIdle()
            prefs.record("uid-4", ParticipantAudioSettings(volumePercent = 80))
            advanceUntilIdle()
            assertFalse("uid-4" in prefs.state.value.entries)

            val beforeReset = prefs.state.value.resetRevision
            prefs.clearAll()
            advanceUntilIdle()
            assertTrue(prefs.state.value.entries.isEmpty())
            assertEquals(beforeReset + 1L, prefs.state.value.resetRevision)
        }

    @Test
    fun ignoresUnknownFormatAndMalformedLines() {
        assertTrue(decodeParticipantAudioEntries("v99\nuid-1\t50\t0").isEmpty())
        val decoded =
            decodeParticipantAudioEntries(
                "v1\nuid-good\t145\t0\nbad-line\nuid-bad-vol\tabc\t0\nsession:3\t20\t1\nuid-muted\t100\t1",
            )
        assertEquals(
            mapOf(
                "uid-good" to ParticipantAudioSettings(volumePercent = 145, muted = false),
                "uid-muted" to ParticipantAudioSettings(volumePercent = 100, muted = true),
            ),
            decoded,
        )
    }

    @Test
    fun writeBeforeInitialLoadPreservesExistingPersistedEntries() =
        runTest {
            val file = temp.newFile("participant_audio_cold_write.preferences_pb")
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val seed = ParticipantAudioPreferences(store, scope, cipher)
            advanceUntilIdle()
            seed.record("uid-existing", ParticipantAudioSettings(volumePercent = 60, muted = false))
            advanceUntilIdle()

            // Immediately write on a fresh instance before init reload runs.
            val fresh = ParticipantAudioPreferences(store, scope, cipher)
            fresh.record("uid-new", ParticipantAudioSettings(volumePercent = 140, muted = true))
            advanceUntilIdle()

            assertEquals(
                mapOf(
                    "uid-existing" to ParticipantAudioSettings(volumePercent = 60, muted = false),
                    "uid-new" to ParticipantAudioSettings(volumePercent = 140, muted = true),
                ),
                fresh.state.value.entries,
            )

            // When disabled on disk, a cold-start record before init reload must not overwrite or persist.
            fresh.setEnabled(false)
            advanceUntilIdle()
            val disabledFresh = ParticipantAudioPreferences(store, scope, cipher)
            disabledFresh.record("uid-blocked", ParticipantAudioSettings(volumePercent = 80, muted = false))
            advanceUntilIdle()
            assertFalse(disabledFresh.state.value.enabled)
            assertFalse("uid-blocked" in disabledFresh.state.value.entries)
        }

    @Test
    fun orderedEditsAndResetSurviveReopeningOnTheIoDispatcher() =
        runBlocking {
            val file = temp.newFile("ordered.preferences_pb")
            val firstJob = Job()
            val firstScope = CoroutineScope(Dispatchers.IO + firstJob)
            val expected = mapOf("uid-kept" to ParticipantAudioSettings(volumePercent = 75))
            try {
                val store = PreferenceDataStoreFactory.create(scope = firstScope) { file }
                val preferences = ParticipantAudioPreferences(store, firstScope, cipher)
                for (volume in 51..180) preferences.record("uid-cleared", ParticipantAudioSettings(volumePercent = volume))
                preferences.clearAll()
                preferences.record("uid-kept", expected.getValue("uid-kept"))
                withTimeout(10_000) { preferences.state.first { it.resetRevision == 1L && it.entries == expected } }
            } finally {
                firstJob.cancelAndJoin()
            }
            val readJob = Job()
            val readScope = CoroutineScope(Dispatchers.IO + readJob)
            try {
                val reader = ParticipantAudioPreferences(PreferenceDataStoreFactory.create(scope = readScope) { file }, readScope, cipher)
                assertEquals(expected, withTimeout(10_000) { reader.state.first { it.loaded } }.entries)
            } finally {
                readJob.cancelAndJoin()
            }
        }

    @Test
    fun migratesPlaintextAndPreservesEncryptedEvidenceUntilReset() =
        runTest {
            val file = temp.newFile("legacy.preferences_pb")
            val scope = backgroundScope
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val legacy = stringPreferencesKey("participant_audio_entries")
            val encrypted = stringPreferencesKey("participant_audio_entries_enc")
            store.edit { it[legacy] = "v1\nfixture-stable-uid\t75\t1" }
            val migrated = ParticipantAudioPreferences(store, scope, cipher)
            assertEquals(ParticipantAudioSettings(75, true), migrated.state.first { it.loaded }.entries["fixture-stable-uid"])
            val saved = store.data.first()
            assertFalse(saved.contains(legacy))
            assertFalse(file.readBytes().decodeToString().contains("fixture-stable-uid"))

            val missing = ParticipantAudioPreferences(store, scope, KeystorePayloadCipher(TestKeys()))
            assertTrue(missing.state.first { it.failed }.entries.isEmpty())
            assertEquals(saved[encrypted], store.data.first()[encrypted])

            store.edit { it[encrypted] = "damaged" }
            val corrupt = ParticipantAudioPreferences(store, scope, cipher)
            assertTrue(corrupt.state.first { it.failed }.entries.isEmpty())
            assertEquals("damaged", store.data.first()[encrypted])
            corrupt.clearAll()
            assertFalse(corrupt.state.first { it.resetRevision == 1L }.failed)
            assertFalse(store.data.first().contains(encrypted))
        }

    @Test
    fun damagedDataStoreFileUsesTheExistingCorruptionHandler() =
        runTest {
            val file = temp.newFile("damaged.preferences_pb").apply { writeBytes(byteArrayOf(-1, -1, -1)) }
            val store =
                PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    corruptionHandler = resetCorruptPreferences("participant_audio"),
                ) { file }
            val prefs = ParticipantAudioPreferences(store, backgroundScope, cipher)
            assertTrue(prefs.state.first { it.loaded }.entries.isEmpty())
            prefs.record("uid-recovered", ParticipantAudioSettings(140))
            assertEquals(140, prefs.state.first { it.entries.isNotEmpty() }.entries["uid-recovered"]?.volumePercent)
        }

    @Test
    fun rapidVolumeUpdatesCoalesceToLatestValue() =
        runTest {
            val file = temp.newFile("coalesce.preferences_pb")
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            val prefs = ParticipantAudioPreferences(store, backgroundScope, cipher)
            prefs.state.first { it.loaded }
            val startRevision = prefs.state.value.revision
            for (volume in 105..180) {
                prefs.record("uid-drag", ParticipantAudioSettings(volumePercent = volume))
            }
            val settled = prefs.state.first { it.entries["uid-drag"]?.volumePercent == 180 }
            assertEquals(180, settled.entries["uid-drag"]?.volumePercent)
            assertTrue("Expected coalesced writes, got ${settled.revision - startRevision}", settled.revision - startRevision < 20L)
        }

    private class TestKeys : PayloadKeyAccess {
        private var key: SecretKey? = null

        override fun findExistingKey(): SecretKey? = key

        override fun getOrCreateKeyForNewData(): SecretKey =
            key ?: KeyGenerator.getInstance("AES").run {
                init(256)
                generateKey()
            }.also { key = it }
    }
}
