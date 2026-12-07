package io.github.ts3mobile.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.BuildConfig
import io.github.ts3mobile.audio.opus.PlaybackComparison
import io.github.ts3mobile.audio.opus.ReceiveDelayProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.playbackDataStore by preferencesDataStore(
    name = "ts3_playback",
    corruptionHandler = resetCorruptPreferences("playback"),
)

internal fun playbackPreferences(
    context: Context,
    scope: CoroutineScope,
): PlaybackPreferences = PlaybackPreferences(context.applicationContext.playbackDataStore, scope, BuildConfig.AUDIO_COMPARISON)

internal data class PlaybackSelection(val profile: ReceiveDelayProfile, val comparison: PlaybackComparison?)

internal data class PlaybackPreferenceState(
    val profile: ReceiveDelayProfile? = null,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val comparison: PlaybackComparison? = null,
)

internal class PlaybackPreferences(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
    private val comparisonEnabled: Boolean = false,
) {
    private val mutableState = MutableStateFlow(PlaybackPreferenceState())
    val state = mutableState.asStateFlow()
    val defaultSelection = PlaybackSelection(DEFAULT_PROFILE, PlaybackComparison.BASELINE.takeIf { comparisonEnabled })

    init {
        reload()
    }

    suspend fun read(): ReceiveDelayProfile = readSelection().profile

    suspend fun readSelection(): PlaybackSelection {
        val preferences = store.data.first()
        val profile =
            preferences[profileKey]?.let { stored ->
                ReceiveDelayProfile.entries.firstOrNull { it.name == stored } ?: throw IOException("Unsupported receive delay preference")
            } ?: DEFAULT_PROFILE
        val comparison =
            if (comparisonEnabled) {
                preferences[comparisonKey]?.let { stored ->
                    PlaybackComparison.entries.firstOrNull { it.name == stored } ?: throw IOException("Unsupported playback comparison")
                } ?: PlaybackComparison.BASELINE
            } else {
                null
            }
        return PlaybackSelection(profile, comparison)
    }

    fun reload() =
        update {
            val selection = readSelection()
            PlaybackPreferenceState(profile = selection.profile, comparison = selection.comparison)
        }

    fun select(profile: ReceiveDelayProfile) {
        val previous = state.value
        if (previous.profile == null || profile == previous.profile) return
        update {
            store.edit { it[profileKey] = profile.name }
            previous.copy(profile = profile)
        }
    }

    fun selectComparison(comparison: PlaybackComparison) {
        val previous = state.value
        if (!comparisonEnabled || previous.comparison == null || previous.comparison == comparison) return
        update {
            store.edit { it[comparisonKey] = comparison.name }
            previous.copy(comparison = comparison)
        }
    }

    private fun update(operation: suspend () -> PlaybackPreferenceState) {
        val previous = mutableState.value
        if (previous.busy) return
        mutableState.value = previous.copy(busy = true, failed = false)
        scope.launch {
            mutableState.value =
                try {
                    operation().copy(busy = false, failed = false)
                } catch (_: IOException) {
                    previous.copy(busy = false, failed = true)
                }
        }
    }

    companion object {
        val DEFAULT_PROFILE = ReceiveDelayProfile.STABILITY
        private val profileKey = stringPreferencesKey("receive_delay_profile")
        private val comparisonKey = stringPreferencesKey("receive_comparison")
    }
}
