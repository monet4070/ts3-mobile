package io.github.ts3mobile.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class QuickTileSnapshot(
    val connected: Boolean = false,
    val channelName: String? = null,
    val playbackMuted: Boolean = false,
    val safetyMuted: Boolean = false,
)

internal enum class QuickTileClickAction {
    OPEN_APP,
    TOGGLE_MUTE,
    OPEN_APP_FOR_SAFETY_MUTE,
}

internal object QuickTilePolicy {
    /** Bluetooth safety mute must never be bypassed from outside the app. */
    fun resolveClick(snapshot: QuickTileSnapshot): QuickTileClickAction =
        when {
            !snapshot.connected -> QuickTileClickAction.OPEN_APP
            snapshot.safetyMuted -> QuickTileClickAction.OPEN_APP_FOR_SAFETY_MUTE
            else -> QuickTileClickAction.TOGGLE_MUTE
        }
}

/** Application-owned bridge between TeamSpeakService and Ts3QuickTileService. */
internal class QuickTileBridge {
    private val mutableSnapshot = MutableStateFlow(QuickTileSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    @Volatile
    private var toggleHandler: (() -> Boolean)? = null

    fun attachToggleHandler(handler: (() -> Boolean)?) {
        toggleHandler = handler
    }

    /** Returns true when the published tile snapshot changed. */
    fun update(next: QuickTileSnapshot): Boolean {
        val previous = mutableSnapshot.value
        if (previous == next) return false
        mutableSnapshot.value = next
        return true
    }

    fun clear() {
        toggleHandler = null
        mutableSnapshot.value = QuickTileSnapshot()
    }

    fun requestMuteToggle(): Boolean {
        val current = mutableSnapshot.value
        if (QuickTilePolicy.resolveClick(current) != QuickTileClickAction.TOGGLE_MUTE) return false
        return toggleHandler?.invoke() == true
    }
}

internal fun TeamSpeakServiceState.quickTileSnapshot(connected: Boolean): QuickTileSnapshot =
    if (connected) {
        QuickTileSnapshot(
            connected = true,
            channelName = snapshot.channels.firstOrNull { it.id == snapshot.currentChannelId }?.name,
            playbackMuted = playbackMuted,
            safetyMuted = audioRouting.safetyMuted,
        )
    } else {
        QuickTileSnapshot()
    }
