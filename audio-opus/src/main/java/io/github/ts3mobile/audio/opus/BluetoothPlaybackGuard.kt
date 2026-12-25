package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo

/** One live output observation. Port IDs are local to the current connection. */
internal class RoutedOutput(val type: Int, val id: Int) {
    val kind = AudioRouteDevices.routeKindForDeviceType(type)
}

internal enum class PlaybackRouteDecision { ALLOW, WAIT_FOR_BLUETOOTH, MUTE }

/** Private outputs that must not silently fall back to the built-in speaker or earpiece. */
internal val AudioRouteKind.isProtectedOutput: Boolean
    get() = this == AudioRouteKind.BLUETOOTH || this == AudioRouteKind.WIRED || this == AudioRouteKind.USB

/** Shared across talkspurts, so recreating an AudioTrack cannot bypass protection. */
internal class BluetoothPlaybackGuard {
    private var routeId = SYSTEM_AUDIO_ROUTE_ID
    private var requiredKind: AudioRouteKind? = null
    private var bluetoothCall = false
    private var bluetoothSeen = false
    private var privateSeen = false
    private var lastProtectedOutput: RoutedOutput? = null
    private var generation = 0L

    @Synchronized
    fun revision(): Long = generation

    @Synchronized
    fun expectsBluetooth(): Boolean = requiredKind == AudioRouteKind.BLUETOOTH || bluetoothSeen

    @Synchronized
    fun expectsProtectedOutput(): Boolean = requiredKind != null || privateSeen || bluetoothSeen

    @Synchronized
    fun expectsBluetoothCall(): Boolean = bluetoothCall

    @Synchronized
    fun protectedOutput(): RoutedOutput? = lastProtectedOutput

    /** Auto system routes and protected routes must sample live to detect silent transitions. */
    @Synchronized
    fun requiresLiveRouteCheck(): Boolean =
        requiredKind != null || privateSeen || bluetoothSeen || routeId == SYSTEM_AUDIO_ROUTE_ID

    /**
     * A confirmed router unmute retires attempt state for both automatic and explicit protected routes.
     * The replacement output must observe its route again before treating a built-in fallback as unsafe.
     */
    @Synchronized
    fun acknowledgeSafetyMute() {
        bluetoothSeen = false
        privateSeen = false
        lastProtectedOutput = null
        generation++
    }

    /** A new, explicitly requested Bluetooth attempt must not inherit the retired track's route. */
    @Synchronized
    fun beginBluetoothAttempt() {
        if (requiredKind == null) return
        bluetoothSeen = false
        privateSeen = false
        lastProtectedOutput = null
        generation++
    }

    @Synchronized
    fun select(
        routeId: Int,
        requireBluetooth: Boolean,
        bluetoothCall: Boolean = false,
        selectedKind: AudioRouteKind = if (requireBluetooth) AudioRouteKind.BLUETOOTH else AudioRouteKind.SYSTEM,
    ): Boolean {
        val nextRequired =
            when {
                requireBluetooth -> AudioRouteKind.BLUETOOTH
                routeId != SYSTEM_AUDIO_ROUTE_ID && selectedKind.isProtectedOutput -> selectedKind
                else -> null
            }
        if (this.routeId == routeId && requiredKind == nextRequired && this.bluetoothCall == bluetoothCall) return false
        this.routeId = routeId
        requiredKind = nextRequired
        this.bluetoothCall = bluetoothCall
        bluetoothSeen = false
        privateSeen = false
        lastProtectedOutput = null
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
        val required = requiredKind
        val kind = actual?.kind
        val matchesPort = required == null || routeId == SYSTEM_AUDIO_ROUTE_ID || actual?.id == routeId
        val requiredMatched =
            when (required) {
                null -> false
                AudioRouteKind.BLUETOOTH ->
                    actual?.kind == AudioRouteKind.BLUETOOTH && matchesPort &&
                        (!bluetoothCall || actual.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
                AudioRouteKind.WIRED, AudioRouteKind.USB -> kind == required && matchesPort
                else -> false
            }
        if (requiredMatched) {
            if (required == AudioRouteKind.BLUETOOTH) bluetoothSeen = true
            privateSeen = true
            if (actual != null && kind != null && kind.isProtectedOutput) lastProtectedOutput = actual
            return PlaybackRouteDecision.ALLOW
        }
        if (required != null) {
            if (timedOut) return PlaybackRouteDecision.MUTE
            if (actual == null) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
            if (privateSeen || bluetoothSeen) return PlaybackRouteDecision.MUTE
            return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        }
        if (routeId != SYSTEM_AUDIO_ROUTE_ID) {
            // An explicit non-protected route (such as speaker) intentionally allows built-in output.
            return PlaybackRouteDecision.ALLOW
        }
        if (actual == null) {
            return if (privateSeen || bluetoothSeen) {
                PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
            } else {
                PlaybackRouteDecision.ALLOW
            }
        }
        if (kind != null && kind.isProtectedOutput) {
            if (kind == AudioRouteKind.BLUETOOTH &&
                (!bluetoothCall || actual.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            ) {
                bluetoothSeen = true
            }
            privateSeen = true
            lastProtectedOutput = actual
            return PlaybackRouteDecision.ALLOW
        }
        if (timedOut && (privateSeen || bluetoothSeen)) return PlaybackRouteDecision.MUTE
        if (privateSeen || bluetoothSeen) return PlaybackRouteDecision.MUTE
        return PlaybackRouteDecision.ALLOW
    }
}
