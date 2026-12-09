package io.github.ts3mobile.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.io.IOException

private val Context.soundCueDataStore by preferencesDataStore(
    name = "ts3_sound_cues",
    corruptionHandler = resetCorruptPreferences("sound_cues"),
)

internal fun soundCuePreferences(
    context: Context,
    scope: CoroutineScope,
): SoundCuePreferences = SoundCuePreferences(context.applicationContext.soundCueDataStore, scope)

internal enum class SoundCueMode {
    EARCON_AND_HAPTIC,
    HAPTIC_ONLY,
    OFF,
}

internal enum class SoundCueStyle {
    CLASSIC_VOICE,
    COMPACT_TONES,
}

enum class FeedbackEvent {
    PTT_START,
    PTT_STOP,
    SAFETY_MUTE,
    CONNECTED,
    RECONNECT_LOST,
    RECONNECT_RESTORED,
    CHANNEL_SWITCHED,
    CHANNEL_MEMBER_JOIN,
    CHANNEL_MEMBER_LEAVE,
    POKE_RECEIVED,
}

internal data class SoundCueSettings(
    val mode: SoundCueMode = SoundCueMode.EARCON_AND_HAPTIC,
    val style: SoundCueStyle = SoundCueStyle.CLASSIC_VOICE,
    val pttCues: Boolean = true,
    val safetyMuteCue: Boolean = true,
    val reconnectCues: Boolean = true,
    val channelMemberCues: Boolean = true,
    val pokeCue: Boolean = true,
) {
    fun allowsEvent(event: FeedbackEvent): Boolean =
        when (event) {
            FeedbackEvent.PTT_START, FeedbackEvent.PTT_STOP -> pttCues
            FeedbackEvent.SAFETY_MUTE -> safetyMuteCue
            FeedbackEvent.CONNECTED, FeedbackEvent.RECONNECT_LOST, FeedbackEvent.RECONNECT_RESTORED -> reconnectCues
            FeedbackEvent.CHANNEL_SWITCHED, FeedbackEvent.CHANNEL_MEMBER_JOIN, FeedbackEvent.CHANNEL_MEMBER_LEAVE -> channelMemberCues
            FeedbackEvent.POKE_RECEIVED -> pokeCue
        }
}

internal data class FeedbackAction(
    val playAudio: Boolean,
    val vibrate: Boolean,
)

internal data class PokeAlertDecision(
    val postNotification: Boolean,
    val silentNotification: Boolean,
    val playInAppAudio: Boolean,
    val vibrateInApp: Boolean,
)

/**
 * Pure JVM policy enforcing ADR-0045 privacy & safety-mute invariants:
 * - SAFETY_MUTE never emits speaker audio during live events (vibrates only).
 * - Any active playback mute, Bluetooth safety mute, or unconfirmed Bluetooth route suppresses live audio.
 */
internal object FeedbackPolicy {
    fun resolveLive(
        preferences: SoundCuePreferenceState,
        event: FeedbackEvent,
        playbackMuted: Boolean,
        safetyMuted: Boolean,
        bluetoothRoutePending: Boolean,
    ): FeedbackAction =
        if (preferences.loaded && !preferences.failed) {
            resolveLive(preferences.settings, event, playbackMuted, safetyMuted, bluetoothRoutePending)
        } else {
            FeedbackAction(playAudio = false, vibrate = false)
        }

    fun resolvePreview(
        preferences: SoundCuePreferenceState,
        event: FeedbackEvent,
    ): FeedbackAction =
        if (preferences.loaded && !preferences.failed) {
            resolvePreview(preferences.settings, event)
        } else {
            FeedbackAction(playAudio = false, vibrate = false)
        }

    fun resolveLive(
        settings: SoundCueSettings,
        event: FeedbackEvent,
        playbackMuted: Boolean,
        safetyMuted: Boolean,
        bluetoothRoutePending: Boolean,
    ): FeedbackAction {
        if (settings.mode == SoundCueMode.OFF || !settings.allowsEvent(event)) {
            return FeedbackAction(playAudio = false, vibrate = false)
        }
        if (settings.mode == SoundCueMode.HAPTIC_ONLY) {
            return FeedbackAction(playAudio = false, vibrate = true)
        }
        val audioBlocked = playbackMuted || safetyMuted || bluetoothRoutePending || event == FeedbackEvent.SAFETY_MUTE
        return FeedbackAction(playAudio = !audioBlocked, vibrate = true)
    }

    fun resolvePreview(
        settings: SoundCueSettings,
        event: FeedbackEvent,
        safetyMuted: Boolean = false,
    ): FeedbackAction =
        when (settings.mode) {
            SoundCueMode.OFF -> FeedbackAction(playAudio = false, vibrate = false)
            SoundCueMode.HAPTIC_ONLY -> FeedbackAction(playAudio = false, vibrate = true)
            SoundCueMode.EARCON_AND_HAPTIC ->
                FeedbackAction(
                    playAudio = !safetyMuted && event != FeedbackEvent.SAFETY_MUTE,
                    vibrate = true,
                )
        }

    /**
     * Unified poke alert policy for foreground and background arrivals:
     * - Foreground pokes stay in-app. A poke accepted before reconnect can still post a system notification.
     * - Android handles background feedback when the system channel, ringer or interruption filter restricts it.
     * - When in-app voice/haptics or safety/playback mute owns the background alert, the system notification is
     *   posted silently so visual banners stay visible without playing a duplicate system ringtone.
     */
    fun resolvePoke(
        preferences: SoundCuePreferenceState,
        foreground: Boolean,
        customBackgroundFeedbackAllowed: Boolean,
        playbackMuted: Boolean,
        safetyMuted: Boolean,
        bluetoothRoutePending: Boolean,
        sessionConnected: Boolean,
    ): PokeAlertDecision {
        val inApp =
            if (sessionConnected) {
                resolveLive(preferences, FeedbackEvent.POKE_RECEIVED, playbackMuted, safetyMuted, bluetoothRoutePending)
            } else {
                FeedbackAction(playAudio = false, vibrate = false)
            }
        if (foreground) {
            return PokeAlertDecision(
                postNotification = false,
                silentNotification = false,
                playInAppAudio = inApp.playAudio,
                vibrateInApp = inApp.vibrate,
            )
        }
        val speakerBlocked = playbackMuted || safetyMuted || bluetoothRoutePending
        if (!customBackgroundFeedbackAllowed) {
            return PokeAlertDecision(
                postNotification = true,
                silentNotification = speakerBlocked,
                playInAppAudio = false,
                vibrateInApp = false,
            )
        }
        val inAppOwnsFeedback = inApp.playAudio || inApp.vibrate
        return PokeAlertDecision(
            postNotification = true,
            silentNotification = inAppOwnsFeedback || speakerBlocked,
            playInAppAudio = inApp.playAudio,
            vibrateInApp = inApp.vibrate,
        )
    }
}

internal data class SoundCuePreferenceState(
    val settings: SoundCueSettings = SoundCueSettings(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
)

internal class SoundCuePreferences(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
) {
    private val writes = PreferenceWrites(scope)
    private val pendingLock = Any()
    private val pendingUpdates = ArrayDeque<SoundCueSettings.() -> SoundCueSettings>()
    private val mutableState = MutableStateFlow(SoundCuePreferenceState())
    val state = mutableState.asStateFlow()

    /** Includes queued edits not yet flushed to disk, in submission order. */
    fun effectiveState(): SoundCuePreferenceState =
        synchronized(pendingLock) {
            val current = mutableState.value
            if (pendingUpdates.isEmpty()) return current
            current.copy(settings = pendingUpdates.fold(current.settings) { settings, transform -> settings.transform() })
        }

    init {
        reload()
    }

    fun reload() = writes.submit { loadFromStore() }

    private suspend fun loadFromStore() {
        try {
            val prefs = store.data.first()
            val mode =
                prefs[modeKey]?.let { name -> SoundCueMode.entries.firstOrNull { it.name == name } }
                    ?: SoundCueMode.EARCON_AND_HAPTIC
            val style =
                prefs[styleKey]?.let { name -> SoundCueStyle.entries.firstOrNull { it.name == name } }
                    ?: SoundCueStyle.CLASSIC_VOICE
            val settings =
                SoundCueSettings(
                    mode = mode,
                    style = style,
                    pttCues = prefs[pttKey] ?: true,
                    safetyMuteCue = prefs[safetyMuteKey] ?: true,
                    reconnectCues = prefs[reconnectKey] ?: true,
                    channelMemberCues = prefs[channelMemberKey] ?: true,
                    pokeCue = prefs[pokeKey] ?: true,
                )
            mutableState.value = SoundCuePreferenceState(settings = settings, loaded = true, failed = false)
        } catch (_: IOException) {
            System.err.println("TS3_STORAGE: could not read sound cue preferences")
            mutableState.value = mutableState.value.copy(loaded = true, failed = true)
        }
    }

    fun setMode(mode: SoundCueMode) = update { copy(mode = mode) }

    fun setStyle(style: SoundCueStyle) = update { copy(style = style) }

    fun setPttCues(enabled: Boolean) = update { copy(pttCues = enabled) }

    fun setSafetyMuteCue(enabled: Boolean) = update { copy(safetyMuteCue = enabled) }

    fun setReconnectCues(enabled: Boolean) = update { copy(reconnectCues = enabled) }

    fun setChannelMemberCues(enabled: Boolean) = update { copy(channelMemberCues = enabled) }

    fun setPokeCue(enabled: Boolean) = update { copy(pokeCue = enabled) }

    private fun update(transform: SoundCueSettings.() -> SoundCueSettings) {
        synchronized(pendingLock) {
            pendingUpdates.addLast(transform)
            writes.submit {
                var committed: SoundCuePreferenceState? = null
                var failed = false
                try {
                    if (!mutableState.value.loaded || mutableState.value.failed) loadFromStore()
                    val previous = mutableState.value
                    val updated = previous.settings.transform()
                    if (!previous.failed && updated != previous.settings) {
                        store.edit { prefs ->
                            prefs[modeKey] = updated.mode.name
                            prefs[styleKey] = updated.style.name
                            prefs[pttKey] = updated.pttCues
                            prefs[safetyMuteKey] = updated.safetyMuteCue
                            prefs[reconnectKey] = updated.reconnectCues
                            prefs[channelMemberKey] = updated.channelMemberCues
                            prefs[pokeKey] = updated.pokeCue
                        }
                        committed = SoundCuePreferenceState(settings = updated, loaded = true, failed = false)
                    }
                } catch (_: IOException) {
                    System.err.println("TS3_STORAGE: could not save sound cue preferences")
                    failed = true
                } finally {
                    synchronized(pendingLock) {
                        pendingUpdates.removeFirst()
                        committed?.let { mutableState.value = it }
                        if (failed) mutableState.value = mutableState.value.copy(failed = true)
                    }
                }
            }
        }
    }

    private companion object {
        val modeKey = stringPreferencesKey("sound_cue_mode")
        val styleKey = stringPreferencesKey("sound_cue_style")
        val pttKey = booleanPreferencesKey("sound_cue_ptt")
        val safetyMuteKey = booleanPreferencesKey("sound_cue_safety_mute")
        val reconnectKey = booleanPreferencesKey("sound_cue_reconnect")
        val channelMemberKey = booleanPreferencesKey("sound_cue_channel_member")
        val pokeKey = booleanPreferencesKey("sound_cue_poke")
    }
}
