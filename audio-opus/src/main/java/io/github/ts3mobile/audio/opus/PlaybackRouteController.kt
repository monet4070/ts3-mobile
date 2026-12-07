package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo

/**
 * Owns output route validation, bluetooth wait/safety mute enforcement, volume deduplication,
 * and steady-state polling throttling shared cleanly across [PlaybackOutput.routeReady] and writes.
 */
internal class PlaybackRouteController(
    private val routeGuard: BluetoothPlaybackGuard,
    private val routeRevision: Long = routeGuard.revision(),
    private val lock: Any = Any(),
    private val clockMs: () -> Long,
    private val readRoutedDeviceType: () -> Int?,
    private val setTrackVolume: (Float) -> Unit,
    private val onUnsafeRoute: () -> Unit,
    private val stats: ReceiveStats? = null,
    private val onAllowedRouteObserved: (AudioRouteKind) -> Unit = {},
    private val routeThrottle: PlaybackRouteCheckThrottle = PlaybackRouteCheckThrottle(),
    private val upgradeOnBluetooth: Boolean = false,
) {
    private var silenced = false

    @Volatile
    var isClosed = false
        private set
    private var appliedVolume = Float.NaN
    private var bluetoothWaitStartedAt: Long? = null

    @Volatile
    var requiresBluetoothUpgrade = false
        private set

    @Volatile
    var routedKind: AudioRouteKind? = null
        private set

    fun initializeVolume() {
        synchronized(lock) { applyVolumeLocked(0f) }
    }

    fun isRouteReady(): Boolean = checkRoute(forceCheck = false)

    fun onRoutingChanged(): Boolean {
        synchronized(lock) { routeThrottle.invalidate() }
        return checkRoute(forceCheck = true)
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
                val decision = evaluateIfDueLocked(clockMs(), forceCheck = false)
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
                routedKind = null
                stats?.observeRoute(null)
                stats?.confirmOutputDevice(null)
            }
        }
    }

    private fun checkRoute(forceCheck: Boolean): Boolean {
        val decision =
            synchronized(lock) {
                evaluateIfDueLocked(clockMs(), forceCheck = forceCheck)
            }
        if (decision == PlaybackRouteDecision.MUTE) onUnsafeRoute()
        return decision == PlaybackRouteDecision.ALLOW
    }

    private fun evaluateIfDueLocked(
        nowMs: Long,
        forceCheck: Boolean,
    ): PlaybackRouteDecision {
        if (isClosed || silenced) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        val routeIntervalMs = if (routeGuard.requiresLiveRouteCheck()) LIVE_ROUTE_REUSE_MS else null
        if (!forceCheck && routeGuard.revision() == routeRevision && !routeThrottle.shouldCheck(nowMs, routeIntervalMs)) {
            return PlaybackRouteDecision.ALLOW
        }
        val deviceType = readRoutedDeviceType()
        val kind = deviceType?.let(AudioRouteDevices::routeKindForDeviceType)
        routedKind = kind
        stats?.observeRoute(kind)
        val waitStarted = bluetoothWaitStartedAt
        val timedOut = waitStarted != null && nowMs - waitStarted >= BLUETOOTH_ROUTE_TIMEOUT_MS
        val decision = routeGuard.evaluate(kind, routeRevision, timedOut, deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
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
            routeThrottle.record(allowed, nowMs)
            bluetoothWaitStartedAt = if (decision == PlaybackRouteDecision.WAIT_FOR_BLUETOOTH) waitStarted ?: nowMs else null
            applyVolumeLocked(if (allowed) 1f else 0f)
            stats?.confirmOutputDevice(if (allowed) actualAudioDevice(deviceType) else null)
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

        // Reuse approval for writes in the same tick, with a fresh check on the next normal tick.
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
