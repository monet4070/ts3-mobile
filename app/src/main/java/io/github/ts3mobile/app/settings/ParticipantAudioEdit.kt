package io.github.ts3mobile.app.settings

import io.github.ts3mobile.app.service.ParticipantAudioSettings

/** Pending edits are read under the store's lock until their durable snapshot is published. */
internal sealed interface ParticipantAudioEdit {
    fun applyTo(
        snapshot: ParticipantAudioPreferenceState,
        maxEntries: Int,
    ): ParticipantAudioPreferenceState

    class Batch : ParticipantAudioEdit {
        private val edits = linkedMapOf<String, ParticipantAudioSettings>()

        fun update(
            key: String,
            settings: ParticipantAudioSettings,
        ) {
            edits.remove(key)
            edits[key] = settings
        }

        override fun applyTo(
            snapshot: ParticipantAudioPreferenceState,
            maxEntries: Int,
        ): ParticipantAudioPreferenceState {
            if (!snapshot.enabled) return snapshot
            val entries =
                edits.entries.fold(snapshot.entries) { current, (key, settings) ->
                    applyParticipantAudioLruUpdate(current, key, settings, maxEntries)
                }
            return snapshot.copy(entries = entries)
        }
    }

    class Enabled(val value: Boolean) : ParticipantAudioEdit {
        override fun applyTo(
            snapshot: ParticipantAudioPreferenceState,
            maxEntries: Int,
        ): ParticipantAudioPreferenceState = snapshot.copy(enabled = value)
    }

    class Clear(private val revision: Long) : ParticipantAudioEdit {
        override fun applyTo(
            snapshot: ParticipantAudioPreferenceState,
            maxEntries: Int,
        ): ParticipantAudioPreferenceState = snapshot.copy(entries = emptyMap(), resetRevision = revision)
    }
}
