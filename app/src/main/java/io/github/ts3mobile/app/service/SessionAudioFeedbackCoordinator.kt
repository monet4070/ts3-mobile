package io.github.ts3mobile.app.service

import android.content.Context
import android.media.AudioDeviceInfo
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.FeedbackPolicy
import io.github.ts3mobile.app.settings.PokeAlertDecision
import io.github.ts3mobile.app.settings.SoundCueMode
import io.github.ts3mobile.app.settings.SoundCuePreferenceState
import io.github.ts3mobile.app.settings.SoundCuePreferences
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.audio.opus.EarconPlayer
import io.github.ts3mobile.audio.opus.EarconPriority
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal class SessionAudioFeedbackCoordinator(
    context: Context,
    private val preferences: SoundCuePreferences,
    private val haptics: HapticFeedbackPlayer,
    onUnsafeRoute: () -> Unit,
) : AutoCloseable {
    private val loader = SoundCueAssetLoader(context.applicationContext)
    private val player = EarconPlayer(onUnsafeRoute)
    private val appVisible = MutableStateFlow(false)

    fun setAppVisible(visible: Boolean) {
        appVisible.value = visible
    }

    fun start(
        scope: CoroutineScope,
        state: StateFlow<TeamSpeakServiceState>,
    ) {
        val observer = SessionFeedbackObserver()
        scope.launch {
            var previousConnectionToken: String? = null
            var previousChannelId: Int? = null
            var previousPhase: ConnectionPhase? = null
            var previousTransmitting: Boolean? = null
            var previousMode: MicrophoneMode? = null
            state.distinctUntilChanged { old, new ->
                old.status == new.status &&
                    old.snapshot == new.snapshot &&
                    old.isTransmitting == new.isTransmitting &&
                    old.transmissionMode == new.transmissionMode &&
                    old.audioRouting == new.audioRouting &&
                    old.playbackMuted == new.playbackMuted &&
                    old.bookmarkConnection == new.bookmarkConnection
            }.collect { snapshot ->
                val connectionToken = snapshot.bookmarkConnection?.token
                val channelId = snapshot.snapshot.currentChannelId
                val phase = snapshot.status.phase
                val transmitting = snapshot.isTransmitting
                val mode = snapshot.transmissionMode
                if (connectionToken != previousConnectionToken || channelId != previousChannelId ||
                    phase != previousPhase || transmitting != previousTransmitting || mode != previousMode
                ) {
                    previousConnectionToken = connectionToken
                    previousChannelId = channelId
                    previousPhase = phase
                    previousTransmitting = transmitting
                    previousMode = mode
                    player.cancelIfDisallowed()
                }
                for (event in observer.observe(snapshot)) {
                    dispatchLive(event, snapshot, state)
                }
            }
        }
        scope.launch {
            preferences.state.collect { prefState ->
                if (prefState.settings.mode != SoundCueMode.EARCON_AND_HAPTIC) {
                    player.setBluetoothKeepWarm(false)
                    player.cancelAll()
                } else {
                    player.cancelIfDisallowed()
                }
            }
        }
        scope.launch {
            combine(appVisible, state, preferences.state) { visible, session, prefState ->
                visible &&
                    session.status.phase == ConnectionPhase.CONNECTED &&
                    !session.playbackMuted &&
                    !session.audioRouting.safetyMuted &&
                    !session.audioRouting.switching &&
                    prefState.settings.mode == SoundCueMode.EARCON_AND_HAPTIC
            }.distinctUntilChanged().collect { keepWarm ->
                player.setBluetoothKeepWarm(keepWarm)
            }
        }
    }

    fun onPokeReceived(
        appVisible: StateFlow<Boolean>,
        liveState: StateFlow<TeamSpeakServiceState>,
        notifications: PokeNotifications,
    ) {
        val snapshot = liveState.value
        val prefState = preferences.effectiveState()
        val decision = resolvePoke(prefState, appVisible.value, notifications, snapshot)
        if (decision.postNotification) {
            notifications.show(silent = decision.silentNotification)
        }
        if (decision.vibrateInApp) {
            haptics.vibrate(FeedbackEvent.POKE_RECEIVED)
        }
        if (decision.playInAppAudio) {
            val style = prefState.settings.style
            player.play(
                cacheKey = loader.cacheKey(FeedbackEvent.POKE_RECEIVED, style),
                shouldPlay = {
                    val latestPref = preferences.effectiveState()
                    val latestSession = liveState.value
                    latestPref.settings.style == style &&
                        isLiveCueStillRelevant(FeedbackEvent.POKE_RECEIVED, snapshot, latestSession) &&
                        resolvePoke(latestPref, appVisible.value, notifications, latestSession).playInAppAudio
                },
            ) { loader.loadPcm(FeedbackEvent.POKE_RECEIVED, style) }
        }
    }

    private fun resolvePoke(
        preferences: SoundCuePreferenceState,
        foreground: Boolean,
        notifications: PokeNotifications,
        session: TeamSpeakServiceState,
    ): PokeAlertDecision {
        val connected = session.status.phase == ConnectionPhase.CONNECTED
        return FeedbackPolicy.resolvePoke(
            preferences = preferences,
            foreground = foreground,
            customBackgroundFeedbackAllowed = !foreground && connected && notifications.allowsCustomBackgroundFeedback(),
            playbackMuted = session.playbackMuted,
            safetyMuted = session.audioRouting.safetyMuted,
            bluetoothRoutePending = session.audioRouting.switching,
            sessionConnected = connected,
        )
    }

    private fun dispatchLive(
        event: FeedbackEvent,
        snapshot: TeamSpeakServiceState,
        liveState: StateFlow<TeamSpeakServiceState>,
    ) {
        val prefState = preferences.effectiveState()
        val action =
            FeedbackPolicy.resolveLive(
                prefState,
                event,
                snapshot.playbackMuted,
                snapshot.audioRouting.safetyMuted,
                snapshot.audioRouting.switching,
            )
        if (action.vibrate) haptics.vibrate(event)
        if (action.playAudio) {
            val style = prefState.settings.style
            val priority =
                if (event == FeedbackEvent.PTT_START || event == FeedbackEvent.PTT_STOP) {
                    EarconPriority.REALTIME
                } else {
                    EarconPriority.NORMAL
                }
            player.play(
                cacheKey = loader.cacheKey(event, style),
                priority = priority,
                shouldPlay = {
                    val latestPref = preferences.effectiveState()
                    val latestSession = liveState.value
                    latestPref.settings.style == style &&
                        isLiveCueStillRelevant(event, snapshot, latestSession) &&
                        FeedbackPolicy.resolveLive(
                            latestPref,
                            event,
                            latestSession.playbackMuted,
                            latestSession.audioRouting.safetyMuted,
                            latestSession.audioRouting.switching,
                        ).playAudio
                },
            ) { loader.loadPcm(event, style) }
        }
    }

    fun preview(event: FeedbackEvent) {
        val prefState = preferences.effectiveState()
        val action = FeedbackPolicy.resolvePreview(prefState, event)
        if (action.vibrate) haptics.vibrate(event)
        if (action.playAudio) {
            val style = prefState.settings.style
            player.cancelClips()
            player.play(
                cacheKey = loader.cacheKey(event, style),
                shouldPlay = {
                    val latestPref = preferences.effectiveState()
                    latestPref.settings.style == style &&
                        FeedbackPolicy.resolvePreview(latestPref, event).playAudio
                },
            ) { loader.loadPcm(event, style) }
        }
    }

    fun updateRouting(
        routing: AudioRoutingState,
        preferred: AudioDeviceInfo?,
    ) = player.updateRouting(routing, preferred)

    fun setPlaybackMuted(muted: Boolean) = player.setPlaybackMuted(muted)

    fun cancelAll() = player.cancelAll()

    fun hasProtectedOutput(): Boolean = player.hasProtectedOutput()

    override fun close() = player.close()
}

internal fun isLiveCueStillRelevant(
    event: FeedbackEvent,
    origin: TeamSpeakServiceState,
    current: TeamSpeakServiceState,
): Boolean {
    if (current.bookmarkConnection?.token != origin.bookmarkConnection?.token) return false
    return when (event) {
        FeedbackEvent.PTT_START -> current.isTransmitting && current.transmissionMode == MicrophoneMode.PUSH_TO_TALK
        FeedbackEvent.PTT_STOP -> !current.isTransmitting
        FeedbackEvent.CHANNEL_MEMBER_JOIN,
        FeedbackEvent.CHANNEL_MEMBER_LEAVE,
        FeedbackEvent.CHANNEL_SWITCHED,
        -> current.status.phase == ConnectionPhase.CONNECTED && current.snapshot.currentChannelId == origin.snapshot.currentChannelId
        FeedbackEvent.CONNECTED,
        FeedbackEvent.RECONNECT_RESTORED,
        FeedbackEvent.POKE_RECEIVED,
        -> current.status.phase == ConnectionPhase.CONNECTED
        FeedbackEvent.RECONNECT_LOST -> current.status.phase != ConnectionPhase.CONNECTED
        FeedbackEvent.SAFETY_MUTE -> true
    }
}
