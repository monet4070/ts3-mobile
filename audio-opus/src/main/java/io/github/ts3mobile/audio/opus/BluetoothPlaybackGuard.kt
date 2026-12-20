package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo

/** One live output observation. Port IDs are local to the current connection. */
internal class RoutedOutput(val type: Int, val id: Int) {
    val kind = AudioRouteDevices.routeKindForDeviceType(type)
}

internal enum class PlaybackRouteDecision { ALLOW, WAIT_FOR_BLUETOOTH, MUTE }

/** Shared across talkspurts, so recreating an AudioTrack cannot bypass protection. */
internal class BluetoothPlaybackGuard {
    private var routeId = SYSTEM_AUDIO_ROUTE_ID
    private var required = false
    private var bluetoothCall = false
    private var bluetoothSeen = false
    private var generation = 0L

    @Synchronized
    fun revision(): Long = generation

    @Synchronized
    fun expectsBluetooth(): Boolean = required || bluetoothSeen

    @Synchronized
    fun expectsBluetoothCall(): Boolean = bluetoothCall

    /** Auto system routes and Bluetooth-protected routes must sample live to detect silent transitions. */
    @Synchronized
    fun requiresLiveRouteCheck(): Boolean = required || bluetoothSeen || routeId == SYSTEM_AUDIO_ROUTE_ID

    @Synchronized
    fun acknowledgeSafetyMute() {
        if (!required) bluetoothSeen = false
    }

    /** A new, explicitly requested Bluetooth attempt must not inherit the retired track's route. */
    @Synchronized
    fun beginBluetoothAttempt() {
        if (!required) return
        bluetoothSeen = false
        generation++
    }

    @Synchronized
    fun select(
        routeId: Int,
        requireBluetooth: Boolean,
        bluetoothCall: Boolean = false,
    ): Boolean {
        if (this.routeId == routeId && required == requireBluetooth && this.bluetoothCall == bluetoothCall) return false
        this.routeId = routeId
        required = requireBluetooth
        this.bluetoothCall = bluetoothCall
        bluetoothSeen = false
        generation++
        return true
    }

    @Synchronized
    fun evaluate(
        actual: RoutedOutput?,
        revision: Long = generation,
        timedOut: Boolean = false,
    ): PlaybackRouteDecision {
        if (revision != generation) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        val matchesPort = !required || routeId == SYSTEM_AUDIO_ROUTE_ID || actual?.id == routeId
        if (actual?.kind == AudioRouteKind.BLUETOOTH && matchesPort &&
            (!bluetoothCall || actual.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        ) {
            if (required || routeId == SYSTEM_AUDIO_ROUTE_ID) bluetoothSeen = true
            return PlaybackRouteDecision.ALLOW
        }
        if (timedOut && (required || bluetoothSeen)) return PlaybackRouteDecision.MUTE
        if (actual == null && (required || bluetoothSeen)) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        if (bluetoothSeen) return PlaybackRouteDecision.MUTE
        return if (required) PlaybackRouteDecision.WAIT_FOR_BLUETOOTH else PlaybackRouteDecision.ALLOW
    }
}
