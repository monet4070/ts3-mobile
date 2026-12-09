package io.github.ts3mobile.app.service

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.PayloadKeyAccess
import io.github.ts3mobile.app.settings.ParticipantAudioPreferences
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@OptIn(ExperimentalCoroutinesApi::class)
class SessionParticipantAudioTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun lateLoadPreservesSessionEditsAndNextManualSessionRestoresSavedGains() =
        runTest {
            val file = temp.newFile("manual_session.preferences_pb")
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            val key = KeyGenerator.getInstance("AES").generateKey()
            val cipher =
                KeystorePayloadCipher(
                    object : PayloadKeyAccess {
                        override fun findExistingKey(): SecretKey = key

                        override fun getOrCreateKeyForNewData(): SecretKey = key
                    },
                )
            val seed = ParticipantAudioPreferences(store, backgroundScope, cipher)
            seed.record("uid-muted", ParticipantAudioSettings(muted = true))
            seed.record("uid-adjusted", ParticipantAudioSettings(70))
            seed.state.first { it.entries.size == 2 }

            val preferences = ParticipantAudioPreferences(store, backgroundScope, cipher)
            val state = MutableStateFlow(TeamSpeakServiceState())
            var gains = emptyMap<Int, Float>()
            val controller = ParticipantAudioController(state, { gains = it }, onPersistedChange = preferences::record)
            val sessionAudio = SessionParticipantAudio(preferences, controller, {})
            val snapshot =
                SessionSnapshot(
                    participants =
                        listOf(
                            Ts3Participant(1, 3, "Fixture muted", false, false, false, "uid-muted"),
                            Ts3Participant(2, 3, "Fixture adjusted", false, false, false, "uid-adjusted"),
                        ),
                )

            fun connect() {
                sessionAudio.beginSession { state.value = TeamSpeakServiceState(participantAudioSettings = it) }
                state.value = state.value.copy(snapshot = snapshot)
                controller.applySnapshot(snapshot)
            }
            sessionAudio.start(backgroundScope)
            connect()
            controller.setVolume("uid-adjusted", 150)
            controller.setMuted("session:12", true)
            preferences.state.first { it.entries["uid-adjusted"]?.volumePercent == 150 }
            runCurrent()
            assertEquals(mapOf(1 to 0f, 2 to 1.5f), gains)

            connect()
            assertEquals(mapOf(1 to 0f, 2 to 1.5f), gains)
            assertEquals(setOf("uid-muted", "uid-adjusted"), state.value.participantAudioSettings.keys)
        }

    @Test fun newSessionUsesPendingVolumeMuteClearAndSubsequentEditsInOrder() =
        runTest {
            val file = temp.newFile("pending_session.preferences_pb")
            val delegate = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            val writing = CompletableDeferred<Unit>()
            val finishWrite = CompletableDeferred<Unit>()
            val store =
                object : DataStore<Preferences> by delegate {
                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                        writing.complete(Unit)
                        finishWrite.await()
                        return delegate.updateData(transform)
                    }
                }
            val key = KeyGenerator.getInstance("AES").generateKey()
            val cipher =
                KeystorePayloadCipher(
                    object : PayloadKeyAccess {
                        override fun findExistingKey(): SecretKey = key

                        override fun getOrCreateKeyForNewData(): SecretKey = key
                    },
                )
            val preferences = ParticipantAudioPreferences(store, backgroundScope, cipher)
            preferences.state.first { it.loaded }
            val state = MutableStateFlow(TeamSpeakServiceState())
            val controller = ParticipantAudioController(state, {}, onPersistedChange = preferences::record)
            val session = SessionParticipantAudio(preferences, controller, {})
            session.start(backgroundScope)

            fun connect() = session.beginSession { state.value = TeamSpeakServiceState(participantAudioSettings = it) }

            fun settings() = state.value.participantAudioSettings["fixture"]

            connect()
            controller.setMuted("fixture", true)
            writing.await()
            assertEquals(emptyMap<String, ParticipantAudioSettings>(), preferences.state.value.entries)
            connect()
            assertEquals(ParticipantAudioSettings(muted = true), settings())

            preferences.setPrioritySpeakerDucking(false)
            controller.setMuted("fixture", false)
            controller.setVolume("fixture", 45)
            connect()
            assertEquals(ParticipantAudioSettings(45), settings())

            preferences.setEnabled(false)
            connect()
            assertEquals(null, settings())
            preferences.setEnabled(true)
            connect()
            assertEquals(ParticipantAudioSettings(45), settings())

            preferences.clearAll()
            connect()
            assertEquals(null, settings())
            controller.setVolume("fixture", 65)
            finishWrite.complete(Unit)
            preferences.state.first { it.entries["fixture"]?.volumePercent == 65 }
            runCurrent()
            assertEquals(false, preferences.state.value.prioritySpeakerDucking)
            assertEquals(ParticipantAudioSettings(65), settings())
        }

    @Test fun priorityDuckingToggleStillAppliesWhenEncryptedEntriesFailToDecrypt() =
        runTest {
            val file = temp.newFile("damaged_ducking.preferences_pb")
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
            store.edit { it[stringPreferencesKey("participant_audio_entries_enc")] = "damaged" }
            val key = KeyGenerator.getInstance("AES").generateKey()
            val cipher =
                KeystorePayloadCipher(
                    object : PayloadKeyAccess {
                        override fun findExistingKey(): SecretKey = key

                        override fun getOrCreateKeyForNewData(): SecretKey = key
                    },
                )
            val preferences = ParticipantAudioPreferences(store, backgroundScope, cipher)
            val state = MutableStateFlow(TeamSpeakServiceState())
            val controller = ParticipantAudioController(state, {})
            val appliedDucking = mutableListOf<Boolean>()
            val sessionAudio = SessionParticipantAudio(preferences, controller) { appliedDucking += it }
            sessionAudio.start(backgroundScope)

            preferences.state.first { it.failed }
            preferences.setPrioritySpeakerDucking(false)
            preferences.state.first { !it.prioritySpeakerDucking }
            runCurrent()
            assertEquals(false, appliedDucking.last())

            preferences.setPrioritySpeakerDucking(true)
            preferences.state.first { it.prioritySpeakerDucking }
            runCurrent()
            assertEquals(true, appliedDucking.last())
        }
}
