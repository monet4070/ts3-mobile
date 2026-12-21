package io.github.ts3mobile.audio.opus

/**
 * Owns output route validation, bluetooth wait/safety mute enforcement, volume deduplication,
 * and steady-state polling throttling shared cleanly across [PlaybackOutput.routeReady] and writes.
 */
internal class PlaybackRouteController(
    private val routeGuard: BluetoothPlaybackGuard,
    private val routeRevision: Long = routeGuard.revision(),
    private val lock: Any = Any(),
    private val clockMs: () -> Long,
    private val readRoutedDevice: () -> RoutedOutput?,
    private val setTrackVolume: (Float) -> Unit,
    private val onUnsafeRoute: () -> Unit,
    private val stats: ReceiveStats? = null,
    private val onAllowedRouteObserved: (AudioRouteKind) -> Unit = {},
    private val routeThrottle: PlaybackRouteCheckThrottle = PlaybackRouteCheckThrottle(),
    private val upgradeOnBluetooth: Boolean = false,
) {
    private enum class Check { READINESS, WRITE, CALLBACK }

    private var silenced = false
    private var writeStarted = false

    @Volatile
    var isClosed = false
        private set
    private var appliedVolume = Float.NaN
    private var bluetoothWaitStartedAt: Long? = null

    @Volatile
    var requiresBluetoothUpgrade = false
        private set

    @Volatile
    private var observedOutput: RoutedOutput? = null
    val routedKind: AudioRouteKind? get() = observedOutput?.kind

    fun initializeVolume() {
        synchronized(lock) { applyVolumeLocked(0f) }
    }

    fun isRouteReady(): Boolean {
        val decision = synchronized(lock) { evaluateIfDueLocked(clockMs(), Check.READINESS) }
        if (decision == PlaybackRouteDecision.MUTE) onUnsafeRoute()
        return decision == PlaybackRouteDecision.ALLOW
    }

    /** Return only the port approved by this callback, without a second platform query. */
    fun onRoutingChanged(): Int? {
        val decision: PlaybackRouteDecision
        val port: Int?
        synchronized(lock) {
            decision = evaluateIfDueLocked(clockMs(), Check.CALLBACK)
            port = observedOutput?.id
        }
        if (decision == PlaybackRouteDecision.MUTE) onUnsafeRoute()
        return if (decision == PlaybackRouteDecision.ALLOW) port else null
    }

    fun invalidateForPreferredDevice() {
        synchronized(lock) { routeThrottle.invalidate() }
    }

    fun muteImmediately() {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            applyVolumeLocked(0f)
            stats?.confirmOutputDevice(null)
        }
    }

    fun writeGuarded(writeSamples: () -> Int): Int {
        var unsafeRoute = false
        val written =
            synchronized(lock) {
                val decision = evaluateIfDueLocked(clockMs(), Check.WRITE)
                if (decision == PlaybackRouteDecision.ALLOW) {
                    writeSamples()
                } else {
                    unsafeRoute = decision == PlaybackRouteDecision.MUTE
                    0
                }
            }
        if (unsafeRoute) onUnsafeRoute()
        return written
    }

    fun discard(afterMute: () -> Unit) {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            applyVolumeLocked(0f)
            afterMute()
            stats?.confirmOutputDevice(null)
        }
    }

    fun close(
        beforeRelease: () -> Unit,
        release: () -> Unit,
    ) {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            beforeRelease()
            try {
                applyVolumeLocked(0f)
            } finally {
                release()
                isClosed = true
                observedOutput = null
                stats?.observeRoute(null)
                stats?.confirmOutputDevice(null)
            }
        }
    }

    private fun evaluateIfDueLocked(
        nowMs: Long,
        check: Check,
    ): PlaybackRouteDecision {
        if (isClosed || silenced) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        if (check == Check.CALLBACK) routeThrottle.invalidate()
        val live = routeGuard.requiresLiveRouteCheck()
        val due = routeGuard.revision() != routeRevision || routeThrottle.shouldCheck(nowMs, if (live) LIVE_ROUTE_REUSE_MS else null)
        // A partial write or prefill can cross a device change before Android sends a callback.
        if (check == Check.WRITE) writeStarted = true
        val verifyWrite = live && check == Check.WRITE
        if (!due && !verifyWrite) return PlaybackRouteDecision.ALLOW
        val output = readRoutedDevice()
        val kind = output?.kind
        observedOutput = output
        stats?.observeRoute(kind)
        val waitStarted = bluetoothWaitStartedAt
        val timedOut = waitStarted != null && nowMs - waitStarted >= BLUETOOTH_ROUTE_TIMEOUT_MS
        val decision = routeGuard.evaluate(output, routeRevision, timedOut)
        // An interrupted timeline may contain a partially written frame. Keep it muted until
        // PlaybackSession retires it, even if the route recovers before the next worker tick.
        // A concrete fallback must still reach the MUTE branch below.
        if (writeStarted && waitStarted != null && decision == PlaybackRouteDecision.ALLOW) {
            return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        }
        if (decision == PlaybackRouteDecision.ALLOW && upgradeOnBluetooth && kind == AudioRouteKind.BLUETOOTH &&
            routeGuard.expectsBluetooth()
        ) {
            requiresBluetoothUpgrade = true
            silenced = true
            applyVolumeLocked(0f)
            stats?.confirmOutputDevice(null)
            return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        }
        return decision.also {
            val allowed = decision == PlaybackRouteDecision.ALLOW
            if (decision == PlaybackRouteDecision.MUTE) silenced = true
            // An extra write check must not defer the next readiness check during drain.
            if (due || !allowed) routeThrottle.record(allowed, nowMs)
            bluetoothWaitStartedAt = if (decision == PlaybackRouteDecision.WAIT_FOR_BLUETOOTH) waitStarted ?: nowMs else null
            applyVolumeLocked(if (allowed) 1f else 0f)
            stats?.confirmOutputDevice(if (allowed) actualAudioDevice(output?.type) else null)
            if (allowed && kind != null) onAllowedRouteObserved(kind)
        }
    }

    private fun applyVolumeLocked(targetVolume: Float) {
        if (appliedVolume == targetVolume) return
        setTrackVolume(targetVolume)
        appliedVolume = targetVolume
    }

    private companion object {
        const val BLUETOOTH_ROUTE_TIMEOUT_MS = 5_000L

        // Only readiness probes may reuse an approval on protected or automatic routes.
        const val LIVE_ROUTE_REUSE_MS = 8L
    }
}

/**
 * Limits steady-state synchronous `track.routedDevice` polling on hot playback writes
 * while still verifying immediately on startup, invalidation, or unsafe/pending routes.
 */
internal class PlaybackRouteCheckThrottle(
    private val intervalMs: Long = STEADY_ROUTE_CHECK_INTERVAL_MS,
) {
    private var dirty = true
    private var lastAllowed = false
    private var lastCheckedAtMs = Long.MIN_VALUE

    fun shouldCheck(
        nowMs: Long,
        maxIntervalMs: Long? = null,
    ): Boolean =
        dirty || !lastAllowed || lastCheckedAtMs == Long.MIN_VALUE ||
            nowMs - lastCheckedAtMs >= minOf(intervalMs, maxIntervalMs ?: intervalMs)

    fun record(
        allowed: Boolean,
        nowMs: Long,
    ) {
        lastAllowed = allowed
        lastCheckedAtMs = nowMs
        dirty = !allowed
    }

    fun invalidate() {
        dirty = true
        lastAllowed = false
    }

    companion object {
        const val STEADY_ROUTE_CHECK_INTERVAL_MS = 250L
    }
}
