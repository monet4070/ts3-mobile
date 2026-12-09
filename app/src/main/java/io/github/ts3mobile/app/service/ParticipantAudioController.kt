package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.SessionSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Owns local per-participant volume/mute state transitions and maps the active
 * [SessionSnapshot] into playback gain multipliers without coupling those rules
 * into [TeamSpeakService].
 */
internal class ParticipantAudioController(
    private val state: MutableStateFlow<TeamSpeakServiceState>,
    private val replacePlayerGains: (Map<Int, Float>) -> Unit,
    private val replacePrioritySpeakers: (IntArray) -> Unit = {},
    private val onPersistedChange: (String, ParticipantAudioSettings) -> Unit = { _, _ -> },
    private val maxVolumePercent: Int = MAX_PARTICIPANT_VOLUME_PERCENT,
) {
    private val lock = Any()
    private val touchedKeys = mutableSetOf<String>()

    fun setMuted(
        key: String,
        muted: Boolean,
    ): Boolean = update(key) { copy(muted = muted) }

    fun setVolume(
        key: String,
        volumePercent: Int,
    ): Boolean = update(key) { copy(volumePercent = volumePercent.coerceIn(0, maxVolumePercent)) }

    /** Merges asynchronously loaded persisted entries without overwriting in-session edits. */
    fun mergeLoaded(persisted: Map<String, ParticipantAudioSettings>) {
        if (persisted.isEmpty()) return
        val changed =
            synchronized(lock) {
                val updates = mutableMapOf<String, ParticipantAudioSettings>()
                val existing = state.value.participantAudioSettings
                for ((key, value) in persisted) {
                    if (key.isBlank() || key in touchedKeys || key in existing) continue
                    val normalized = value.copy(volumePercent = value.volumePercent.coerceIn(0, maxVolumePercent))
                    if (normalized != ParticipantAudioSettings()) {
                        updates[key] = normalized
                    }
                }
                if (updates.isEmpty()) {
                    false
                } else {
                    state.update { current ->
                        val merged = current.participantAudioSettings.toMutableMap()
                        for ((key, value) in updates) {
                            if (key !in merged) merged[key] = value
                        }
                        if (merged == current.participantAudioSettings) current else current.copy(participantAudioSettings = merged)
                    }
                    true
                }
            }
        if (changed) applySnapshot(state.value.snapshot)
    }

    fun beginSession(
        readPersisted: () -> Map<String, ParticipantAudioSettings>,
        replaceState: (Map<String, ParticipantAudioSettings>) -> Unit,
    ) = synchronized(lock) {
        touchedKeys.clear()
        clearPlayerGains()
        replaceState(readPersisted())
    }

    fun replaceAll(settings: Map<String, ParticipantAudioSettings>) {
        val normalized =
            settings.entries
                .asSequence()
                .filter { (key, value) -> key.isNotBlank() && value != ParticipantAudioSettings() }
                .associate { (key, value) ->
                    key to value.copy(volumePercent = value.volumePercent.coerceIn(0, maxVolumePercent))
                }
        synchronized(lock) {
            touchedKeys.clear()
            state.update { current ->
                if (current.participantAudioSettings == normalized) current else current.copy(participantAudioSettings = normalized)
            }
        }
        applySnapshot(state.value.snapshot)
    }

    fun resetAll() {
        replaceAll(emptyMap())
    }

    fun applySnapshot(snapshot: SessionSnapshot) =
        synchronized(lock) {
            val settings = state.value.participantAudioSettings
            replacePlayerGains(
                snapshot.participants.associate { participant ->
                    participant.id to (settings[participant.audioControlKey()]?.gain ?: 1f)
                },
            )
            val channel = snapshot.currentChannelId
            replacePrioritySpeakers(
                if (channel == null) {
                    IntArray(0)
                } else {
                    snapshot.participants.filter { it.isPrioritySpeaker && it.channelId == channel }.map { it.id }.toIntArray()
                },
            )
        }

    fun clearPlayerGains() =
        synchronized(lock) {
            replacePlayerGains(emptyMap())
            replacePrioritySpeakers(IntArray(0))
        }

    private inline fun update(
        key: String,
        transform: ParticipantAudioSettings.() -> ParticipantAudioSettings,
    ): Boolean {
        if (key.isBlank()) return false
        synchronized(lock) {
            val previous = state.value.participantAudioSettings[key] ?: ParticipantAudioSettings()
            val updated = previous.transform()
            if (updated == previous) return false
            touchedKeys += key
            state.update { current ->
                val settings = current.participantAudioSettings.toMutableMap()
                if (updated == ParticipantAudioSettings()) {
                    settings.remove(key)
                } else {
                    settings[key] = updated
                }
                current.copy(participantAudioSettings = settings)
            }
            onPersistedChange(key, updated)
            applySnapshot(state.value.snapshot)
            return true
        }
    }
}
