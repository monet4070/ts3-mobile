package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.settings.ParticipantAudioPreferenceState
import io.github.ts3mobile.app.settings.ParticipantAudioPreferences
import io.github.ts3mobile.audio.opus.OpusAudioPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Serializes applying stored values with replacement of the manual session. */
internal class SessionParticipantAudio(
    private val preferences: ParticipantAudioPreferences,
    val controller: ParticipantAudioController,
    private val setPrioritySpeakerDucking: (Boolean) -> Unit,
) {
    constructor(
        preferences: ParticipantAudioPreferences,
        player: OpusAudioPlayer,
        state: MutableStateFlow<TeamSpeakServiceState>,
    ) : this(
        preferences,
        ParticipantAudioController(state, player::replaceParticipantGains, player::replacePrioritySpeakers, preferences::record),
        player::setPrioritySpeakerDuckingEnabled,
    )

    private val lock = Any()
    private var mergedEnabled = false
    private var seenReset = preferences.state.value.resetRevision

    fun beginSession(replaceState: (Map<String, ParticipantAudioSettings>) -> Unit) =
        synchronized(lock) {
            controller.beginSession({
                val stored = preferences.sessionSnapshot()
                mergedEnabled = stored.loaded && stored.enabled
                seenReset = stored.resetRevision
                if (stored.loaded || stored.failed) setPrioritySpeakerDucking(stored.prioritySpeakerDucking)
                stored.entries.takeIf { mergedEnabled }.orEmpty()
            }, replaceState)
        }

    fun start(scope: CoroutineScope) {
        scope.launch {
            preferences.state.collect { synchronized(lock) { applyPreferenceChanges(preferences.state.value) } }
        }
    }

    private fun applyPreferenceChanges(stored: ParticipantAudioPreferenceState) {
        if (stored.loaded || stored.failed) setPrioritySpeakerDucking(stored.prioritySpeakerDucking)
        if (!stored.loaded) return
        val effective = preferences.sessionSnapshot()
        if (stored.resetRevision > seenReset) {
            seenReset = stored.resetRevision
            controller.replaceAll(effective.entries.takeIf { effective.enabled }.orEmpty())
        }
        if (effective.enabled && !mergedEnabled) controller.mergeLoaded(effective.entries)
        mergedEnabled = effective.enabled
    }
}
