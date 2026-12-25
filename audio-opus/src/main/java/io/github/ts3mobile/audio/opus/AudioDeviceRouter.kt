package io.github.ts3mobile.audio.opus

import android.content.Context
import android.media.AudioDeviceInfo
import io.github.ts3mobile.protocol.sanitizedFailureTypes

class AudioDeviceRouter internal constructor(
    private val platform: AudioRoutePlatform,
    private val onRoutingChanged: (AudioRoutingState) -> Unit,
    private val hasProtectedPlayback: () -> Boolean,
    private val protectedPlayback: () -> Pair<AudioRouteKind, Int>? = { null },
) : AutoCloseable {
    internal constructor(platform: AudioRoutePlatform, onRoutingChanged: (AudioRoutingState) -> Unit) :
        this(platform, onRoutingChanged, { false })

    constructor(context: Context, onRoutingChanged: (AudioRoutingState) -> Unit) :
        this(AndroidAudioRoutePlatform(context), onRoutingChanged)

    constructor(context: Context, onRoutingChanged: (AudioRoutingState) -> Unit, hasProtectedPlayback: () -> Boolean) :
        this(AndroidAudioRoutePlatform(context), onRoutingChanged, hasProtectedPlayback)

    constructor(
        context: Context,
        onRoutingChanged: (AudioRoutingState) -> Unit,
        hasProtectedPlayback: () -> Boolean,
        protectedPlayback: () -> Pair<AudioRouteKind, Int>?,
    ) : this(AndroidAudioRoutePlatform(context), onRoutingChanged, hasProtectedPlayback, protectedPlayback)

    private data class PrivateOutput(val kind: AudioRouteKind, val id: Int)

    private val lifecycleLock = Any()
    private var started = false
    private var monitoring = false
    private var keepMonitoring = false
    private var pendingOutput: Int? = null
    private var knownBluetoothIds: Set<Int>? = null
    private var lastPrivateOutput: PrivateOutput? = null

    @Volatile private var playbackActive = false

    @Volatile
    var state: AudioRoutingState = AudioRoutingState.Default
        private set

    fun watchDevices() =
        synchronized(lifecycleLock) {
            ensureMonitoring()
            keepMonitoring = true
            refreshDevices()
        }

    fun start() =
        synchronized(lifecycleLock) {
            if (started) return
            started = true
            try {
                ensureMonitoring()
                refreshDevices()
            } catch (error: RuntimeException) {
                started = false
                try {
                    if (keepMonitoring) platform.clearBluetoothCall() else stopMonitoring()
                } catch (cleanup: RuntimeException) {
                    error.addSuppressed(cleanup)
                }
                knownBluetoothIds = null
                lastPrivateOutput = null
                playbackActive = false
                state = AudioRoutingState.Default
                throw error
            }
        }

    fun selectRoute(routeId: Int) =
        synchronized(lifecycleLock) {
            if (!monitoring) return
            refreshDevices()
            val routes = state.routes
            val route = routes.firstOrNull { it.id == routeId }
            if (route == null) {
                publish(state.copy(routes = routes, error = AudioRoutingError(AudioRoutingErrorKind.DEVICE_UNAVAILABLE)))
                return
            }
            rememberSelection(route)
            if (started) {
                switchRoute(routeId, state, error = null)
            } else {
                pendingOutput = routeId
                publish(state.copy(selectedRouteId = routeId, error = null))
            }
        }

    fun selectInput(routeId: Int) =
        synchronized(lifecycleLock) {
            if (!monitoring) return
            refreshDevices()
            if (state.selectedRoute.bluetoothCall) return
            val input = state.input
            publish(
                state.copy(
                    input =
                        if (input.routes.any { it.id == routeId }) {
                            input.copy(selectedId = routeId, error = null)
                        } else {
                            input.copy(error = AudioRoutingErrorKind.DEVICE_UNAVAILABLE)
                        },
                ),
            )
        }

    fun preferredOutputDevice(): AudioDeviceInfo? = synchronized(lifecycleLock) { platform.preferredOutput(state.selectedRouteId) }

    fun isBluetoothCallActive(): Boolean = synchronized(lifecycleLock) { started && state.selectedRoute.bluetoothCall }

    fun preferredInputDevice(): AudioDeviceInfo? =
        synchronized(lifecycleLock) {
            if (started && state.selectedRoute.bluetoothCall) return null
            val selected = state.input.selectedId
            val automatic = if (started || pendingOutput != null) state.selectedRouteId else SYSTEM_AUDIO_ROUTE_ID
            val explicit = if (selected != SYSTEM_AUDIO_ROUTE_ID) platform.inputDevice(selected) else null
            explicit ?: platform.preferredInput(automatic)
        }

    fun setPlaybackActive(active: Boolean) {
        playbackActive = active
    }

    fun prepareForPlayback() = prepareForPlayback {}

    fun prepareForPlayback(onBluetoothCallRecovery: () -> Unit) =
        synchronized(lifecycleLock) {
            if (!started || state.safetyMuted) return
            val route = state.selectedRoute
            if (!platform.isAvailable(route.id)) {
                refreshDevices()
            } else if (route.bluetoothCall && !platform.canReuseBluetoothCall(route.id)) {
                // No output exists yet. Renew the route attempt without revoking the incoming talkspurt.
                onBluetoothCallRecovery()
                switchRoute(route.id, state, error = null, recoveringCall = true)
            }
        }

    private fun onBecomingNoisy() =
        synchronized(lifecycleLock) {
            val protectedSelected = state.selectedRoute.kind.isProtectedOutput
            val observedProtected =
                protectedPlayback()?.takeIf { (kind, id) ->
                    kind.isProtectedOutput && state.routes.any { it.id == id }
                } != null
            val confirmedProtected = lastPrivateOutput != null || observedProtected || hasProtectedPlayback()
            if (started && !state.safetyMuted && (playbackActive && protectedSelected || confirmedProtected)) {
                onBluetoothRouteLost()
            }
        }

    /** Also called by playback when its actual output disagrees with Bluetooth protection. */
    fun onBluetoothRouteLost() =
        synchronized(lifecycleLock) {
            if (!started) return
            val error = AudioRoutingError(AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST)
            val muted = state.copy(safetyMuted = true, error = error)
            publish(muted)
            if (muted.selectedRoute.bluetoothCall) {
                val routes = platform.routes()
                val media = routes.firstOrNull { it.kind == AudioRouteKind.BLUETOOTH && !it.bluetoothCall }
                switchRoute(media?.id ?: SYSTEM_AUDIO_ROUTE_ID, muted.copy(routes = routes), error)
            }
        }

    /** Compatibility entry point for a deliberate acknowledgement of the current route. */
    fun acknowledgeSafetyMute() {
        val current = state
        if (current.safetyMuted) resumePlayback(current) {}
    }

    /** Use the snapshot shown at confirmation. Apply only a short, synchronous unmute under the routing lock. */
    fun resumePlayback(
        expected: AudioRoutingState,
        onReady: () -> Unit,
    ) {
        synchronized(lifecycleLock) {
            if (state.switching || expected.switching || expected.safetyMuted != state.safetyMuted) return
            // A different selection, even a round trip to the same ID, needs a new confirmation.
            if (started && (state !== expected || !verifyOutput(expected))) return
            if (state.safetyMuted) {
                if (!started) return
                val target = expected.selectedRoute
                if (target.id != expected.selectedRouteId || target !in expected.routes) return
                if (target.kind == AudioRouteKind.BLUETOOTH) {
                    // Retry while still muted. A refused request must never publish a temporary unmute.
                    switchRoute(target.id, state, error = null)
                    if (state.error != null || state.selectedRoute != target || state.switching) return
                }
                lastPrivateOutput = target.takeIf { it.kind.isProtectedOutput }?.let { PrivateOutput(it.kind, it.id) }
                publish(state.copy(safetyMuted = false, error = null))
            }
            if (!state.safetyMuted && !state.switching) onReady()
        }
    }

    private fun verifyOutput(expected: AudioRoutingState): Boolean {
        val routes: List<AudioRouteOption>
        val inputs: List<AudioInputOption>
        try {
            routes = platform.routes()
            if (routes == expected.routes) return state === expected
            inputs = platform.inputRoutes()
        } catch (cause: RuntimeException) {
            val error = AudioRoutingError(AudioRoutingErrorKind.SWITCH_FAILED, cause.sanitizedFailureTypes())
            publish(state.copy(safetyMuted = true, error = error))
            return false
        }
        updateDevices(routes, inputs)
        return false
    }

    override fun close() =
        synchronized(lifecycleLock) {
            keepMonitoring = false
            started = false
            pendingOutput = null
            knownBluetoothIds = null
            lastPrivateOutput = null
            playbackActive = false
            state = AudioRoutingState.Default
            stopMonitoring()
        }

    fun stop() =
        synchronized(lifecycleLock) {
            if (!started) return
            started = false
            knownBluetoothIds = null
            lastPrivateOutput = null
            playbackActive = false
            if (keepMonitoring) {
                try {
                    platform.clearBluetoothCall()
                } finally {
                    refreshDevices()
                }
            } else {
                state = AudioRoutingState.Default
                stopMonitoring()
            }
        }

    private fun ensureMonitoring() {
        if (monitoring) return
        try {
            platform.start(::refreshDevices, ::onBecomingNoisy)
            monitoring = true
        } catch (error: RuntimeException) {
            try {
                platform.stop()
            } catch (cleanup: RuntimeException) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private fun stopMonitoring() {
        if (!monitoring) return
        monitoring = false
        platform.stop()
    }

    private fun refreshDevices() =
        synchronized(lifecycleLock) {
            if (!monitoring) return
            updateDevices(platform.routes(), platform.inputRoutes())
        }

    private fun updateDevices(
        routes: List<AudioRouteOption>,
        inputs: List<AudioInputOption>,
    ) {
        val input = state.input
        val inputRemoved = inputs.none { it.id == input.selectedId }
        val updatedInput =
            if (inputRemoved) {
                AudioInputRouting(inputs, error = AudioRoutingErrorKind.DEVICE_DISCONNECTED)
            } else {
                input.copy(routes = inputs)
            }
        val stagedOutput = pendingOutput?.takeIf { requested -> routes.any { it.id == requested } }
        if (!started) {
            pendingOutput = stagedOutput
            if (stagedOutput == null) lastPrivateOutput = null
            publish(AudioRoutingState(routes, stagedOutput ?: SYSTEM_AUDIO_ROUTE_ID, input = updatedInput))
            return
        }
        pendingOutput = null
        val bluetooth = routes.filter { it.kind == AudioRouteKind.BLUETOOTH && !it.bluetoothCall }
        val previousBluetooth = knownBluetoothIds
        knownBluetoothIds = bluetooth.map { it.id }.toSet()
        val observed =
            protectedPlayback()
                ?.takeIf { it.first.isProtectedOutput }
                ?.let { PrivateOutput(it.first, it.second) }
        val observedLost = !state.safetyMuted && observed != null && routes.none { it.id == observed.id }
        val previousPrivateLost =
            !state.safetyMuted && lastPrivateOutput?.let { previous -> routes.none { it.id == previous.id } } == true
        val removed =
            state.selectedRouteId != resolveSelectedRouteId(state.selectedRouteId, routes) ||
                observedLost || previousPrivateLost
        val newBluetooth = bluetooth.filter { previousBluetooth == null || it.id !in previousBluetooth }
        val selectedBluetooth = bluetooth.firstOrNull { it.id == state.selectedRouteId }
        val automaticBluetooth =
            if (previousBluetooth == null || newBluetooth.isNotEmpty() || removed) {
                selectedBluetooth ?: newBluetooth.firstOrNull() ?: bluetooth.firstOrNull()
            } else {
                null
            }
        val selectedCall = routes.firstOrNull { it.id == state.selectedRouteId && it.bluetoothCall }
        val target = stagedOutput ?: selectedCall?.id ?: automaticBluetooth?.id ?: resolveSelectedRouteId(state.selectedRouteId, routes)
        val error = if (removed) AudioRoutingError(AudioRoutingErrorKind.DEVICE_DISCONNECTED) else state.error
        val updated = state.copy(routes = routes, input = updatedInput, safetyMuted = state.safetyMuted || removed, error = error)
        val selectedTarget = routes.firstOrNull { it.id == target }
        val targetPrivate =
            selectedTarget
                ?.takeIf { it.id != SYSTEM_AUDIO_ROUTE_ID && it.kind.isProtectedOutput }
                ?.let { PrivateOutput(it.kind, it.id) }
        val availableObserved = observed?.takeIf { candidate -> routes.any { it.id == candidate.id } }
        val singleProtectedCandidate =
            if (availableObserved == null && target == SYSTEM_AUDIO_ROUTE_ID && hasProtectedPlayback()) {
                routes.filter { it.id != SYSTEM_AUDIO_ROUTE_ID && it.kind.isProtectedOutput }
                    .singleOrNull()
                    ?.let { PrivateOutput(it.kind, it.id) }
            } else {
                null
            }
        when {
            observedLost || previousPrivateLost -> lastPrivateOutput = null
            availableObserved != null -> lastPrivateOutput = availableObserved
            singleProtectedCandidate != null -> lastPrivateOutput = singleProtectedCandidate
            targetPrivate != null && playbackActive -> lastPrivateOutput = targetPrivate
            target != SYSTEM_AUDIO_ROUTE_ID && selectedTarget != null && !selectedTarget.kind.isProtectedOutput -> {
                lastPrivateOutput = null
            }
        }
        if (removed) {
            // Mute before requesting fallback; Android itself may already have rerouted.
            publish(updated)
        }
        if (target != state.selectedRouteId || previousBluetooth == null) {
            switchRoute(target, updated, error)
        } else {
            publish(updated)
        }
    }

    private fun rememberSelection(route: AudioRouteOption) {
        when {
            route.id != SYSTEM_AUDIO_ROUTE_ID && route.kind.isProtectedOutput -> {
                lastPrivateOutput = PrivateOutput(route.kind, route.id)
            }
            route.id != SYSTEM_AUDIO_ROUTE_ID -> {
                lastPrivateOutput = null
            }
            state.selectedRouteId != SYSTEM_AUDIO_ROUTE_ID && state.selectedRoute.kind.isProtectedOutput -> {
                lastPrivateOutput = PrivateOutput(state.selectedRoute.kind, state.selectedRouteId)
            }
        }
    }

    private fun switchRoute(
        routeId: Int,
        base: AudioRoutingState,
        error: AudioRoutingError?,
        recoveringCall: Boolean = false,
    ) {
        val bluetoothCall = base.routes.any { it.id == routeId && it.bluetoothCall }
        if (!recoveringCall) publish(base.copy(selectedRouteId = routeId, switching = true, error = error))
        val failure =
            try {
                val accepted =
                    if (bluetoothCall) {
                        platform.selectBluetoothCall(routeId)
                    } else {
                        platform.clearBluetoothCall()
                        platform.isAvailable(routeId)
                    }
                if (accepted) null else AudioRoutingError(AudioRoutingErrorKind.SWITCH_DENIED)
            } catch (cause: RuntimeException) {
                AudioRoutingError(AudioRoutingErrorKind.SWITCH_FAILED, cause.sanitizedFailureTypes())
            }
        if (bluetoothCall && failure != null) {
            val cleanupFailure =
                try {
                    platform.clearBluetoothCall()
                    null
                } catch (cause: RuntimeException) {
                    AudioRoutingError(AudioRoutingErrorKind.SWITCH_FAILED, cause.sanitizedFailureTypes())
                }
            val fallback = base.selectedRouteId.takeUnless { base.selectedRoute.bluetoothCall } ?: SYSTEM_AUDIO_ROUTE_ID
            publish(state.copy(selectedRouteId = fallback, switching = false, safetyMuted = true, error = cleanupFailure ?: failure))
            return
        }
        publish(state.copy(switching = false, safetyMuted = state.safetyMuted || failure != null, error = failure ?: state.error))
    }

    private fun publish(updated: AudioRoutingState) {
        // StateFlow ignores equivalent updates. Keep its snapshot valid on a no-op platform refresh.
        if (updated != state) state = updated
        onRoutingChanged(state)
    }

    companion object {
        internal fun routeKindForDeviceType(type: Int): AudioRouteKind = AudioRouteDevices.routeKindForDeviceType(type)

        fun routeOrder(kind: AudioRouteKind): Int = AudioRouteDevices.routeOrder(kind)

        fun inputTypesFor(outputType: Int): List<Int> = AudioRouteDevices.inputTypesFor(outputType)
    }
}
