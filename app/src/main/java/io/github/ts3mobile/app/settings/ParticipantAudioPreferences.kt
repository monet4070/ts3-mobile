package io.github.ts3mobile.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.crypto.AndroidKeystoreKeys
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.MalformedLocalCipherPayload
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException

private val Context.participantAudioDataStore by preferencesDataStore(
    name = "ts3_participant_audio",
    corruptionHandler = resetCorruptPreferences("participant_audio"),
)

internal fun participantAudioPreferences(
    context: Context,
    scope: CoroutineScope,
): ParticipantAudioPreferences =
    ParticipantAudioPreferences(
        context.applicationContext.participantAudioDataStore,
        scope,
        KeystorePayloadCipher(AndroidKeystoreKeys("ts3_mobile_participant_audio_v1")),
    )

internal data class ParticipantAudioPreferenceState(
    val enabled: Boolean = true,
    val prioritySpeakerDucking: Boolean = true,
    val entries: Map<String, ParticipantAudioSettings> = emptyMap(),
    val loaded: Boolean = false,
    val revision: Long = 0L,
    val resetRevision: Long = 0L,
    val failed: Boolean = false,
)

/**
 * Bounded LRU persistence for local per-participant volume and mute settings.
 * Stores only opaque stable UIDs (skipping transient `session:` keys) and never logs UIDs.
 */
internal class ParticipantAudioPreferences(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
    private val cipher: KeystorePayloadCipher,
    private val maxEntries: Int = MAX_PERSISTED_PARTICIPANT_AUDIO,
) {
    private val writes = PreferenceWrites(scope)
    private val pendingLock = Any()
    private val pendingEdits = ArrayDeque<ParticipantAudioEdit>()
    private var openBatch: ParticipantAudioEdit.Batch? = null
    private var nextResetRevision = 0L
    private val mutableState = MutableStateFlow(ParticipantAudioPreferenceState())
    val state = mutableState.asStateFlow()

    init {
        reload()
    }

    /** Includes edits queued or writing to disk, in submission order. */
    fun sessionSnapshot(): ParticipantAudioPreferenceState =
        synchronized(pendingLock) {
            pendingEdits.fold(mutableState.value) { snapshot, edit -> edit.applyTo(snapshot, maxEntries) }
        }

    fun reload() {
        synchronized(pendingLock) {
            openBatch = null
            writes.submit { load() }
        }
    }

    private suspend fun load() {
        storageOperation {
            val stored = store.data.first()
            val previous =
                synchronized(pendingLock) {
                    mutableState.value.copy(
                        enabled = stored[enabledKey] ?: true,
                        prioritySpeakerDucking = stored[priorityDuckingKey] ?: true,
                    ).also { mutableState.value = it.copy(entries = emptyMap(), loaded = false) }
                }
            val encrypted = stored[encryptedEntriesKey]
            val legacy = stored[legacyEntriesKey]
            val entries =
                when {
                    encrypted != null -> {
                        val plaintext = cipher.decrypt(encrypted)
                        try {
                            decodeParticipantAudioEntries(plaintext.decodeToString(), maxEntries)
                        } finally {
                            plaintext.fill(0)
                        }
                    }
                    legacy != null -> decodeParticipantAudioEntries(legacy, maxEntries)
                    else -> emptyMap()
                }
            if (legacy != null) {
                store.edit { preferences ->
                    if (encrypted == null) writeEntries(preferences, entries) else preferences.remove(legacyEntriesKey)
                }
            }
            synchronized(pendingLock) {
                mutableState.value = previous.copy(entries = entries, loaded = true, revision = previous.revision + 1, failed = false)
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        synchronized(pendingLock) {
            openBatch = null
            enqueue(ParticipantAudioEdit.Enabled(enabled))
        }
    }

    fun setPrioritySpeakerDucking(enabled: Boolean) {
        synchronized(pendingLock) {
            writes.submit {
                storageOperation {
                    store.edit { it[priorityDuckingKey] = enabled }
                    synchronized(pendingLock) {
                        mutableState.value = mutableState.value.copy(prioritySpeakerDucking = enabled)
                    }
                }
            }
        }
    }

    fun record(
        key: String,
        settings: ParticipantAudioSettings,
    ) {
        if (!isPersistableParticipantAudioKey(key)) return
        synchronized(pendingLock) {
            val existing = openBatch
            if (existing != null) {
                existing.update(key, settings)
            } else {
                val batch = ParticipantAudioEdit.Batch()
                batch.update(key, settings)
                openBatch = batch
                enqueue(batch)
            }
        }
    }

    fun clearAll() {
        synchronized(pendingLock) {
            openBatch = null
            enqueue(ParticipantAudioEdit.Clear(++nextResetRevision))
        }
    }

    // Called while submitting under pendingLock, so the snapshot and writer see the same order.
    private fun enqueue(edit: ParticipantAudioEdit) {
        pendingEdits.addLast(edit)
        writes.submit {
            var committed: ParticipantAudioPreferenceState? = null
            var failed = false
            try {
                synchronized(pendingLock) {
                    if (openBatch === edit) openBatch = null
                }
                storageOperation(onFailure = { failed = true }) {
                    committed = writeEdit(edit)
                }
            } finally {
                synchronized(pendingLock) {
                    pendingEdits.removeFirst()
                    committed?.let { mutableState.value = it }
                    if (failed) storageFailure()
                }
            }
        }
    }

    private suspend fun writeEdit(edit: ParticipantAudioEdit): ParticipantAudioPreferenceState {
        if (edit is ParticipantAudioEdit.Batch && (!mutableState.value.loaded || mutableState.value.failed)) load()
        val before = mutableState.value
        val after = edit.applyTo(before, maxEntries)
        return when (edit) {
            is ParticipantAudioEdit.Enabled -> {
                store.edit { it[enabledKey] = edit.value }
                after
            }
            is ParticipantAudioEdit.Clear -> {
                val stored = store.edit { writeEntries(it, emptyMap()) }
                after.copy(
                    enabled = stored[enabledKey] ?: true,
                    prioritySpeakerDucking = stored[priorityDuckingKey] ?: true,
                    loaded = true,
                    revision = before.revision + 1,
                    failed = false,
                )
            }
            is ParticipantAudioEdit.Batch -> {
                if (!before.loaded || before.failed || after.entries.entries.toList() == before.entries.entries.toList()) return before
                store.edit { writeEntries(it, after.entries) }
                after.copy(revision = before.revision + 1)
            }
        }
    }

    private fun writeEntries(
        preferences: androidx.datastore.preferences.core.MutablePreferences,
        entries: Map<String, ParticipantAudioSettings>,
    ) {
        if (entries.isEmpty()) {
            preferences.remove(encryptedEntriesKey)
        } else {
            val plaintext = encodeParticipantAudioEntries(entries).encodeToByteArray()
            try {
                preferences[encryptedEntriesKey] = cipher.encrypt(plaintext)
            } finally {
                plaintext.fill(0)
            }
        }
        preferences.remove(legacyEntriesKey)
    }

    private inline fun storageOperation(
        onFailure: () -> Unit = ::storageFailure,
        operation: () -> Unit,
    ) {
        try {
            operation()
        } catch (_: IOException) {
            onFailure()
        } catch (_: GeneralSecurityException) {
            onFailure()
        } catch (_: MalformedLocalCipherPayload) {
            onFailure()
        } catch (_: ProviderException) {
            onFailure()
        }
    }

    private fun storageFailure() {
        System.err.println("TS3_STORAGE: participant audio preferences unavailable")
        synchronized(pendingLock) { mutableState.value = mutableState.value.copy(failed = true) }
    }

    private companion object {
        val enabledKey = booleanPreferencesKey("participant_audio_persist_enabled")
        val priorityDuckingKey = booleanPreferencesKey("participant_audio_priority_ducking")
        val legacyEntriesKey = stringPreferencesKey("participant_audio_entries")
        val encryptedEntriesKey = stringPreferencesKey("participant_audio_entries_enc")
    }
}
