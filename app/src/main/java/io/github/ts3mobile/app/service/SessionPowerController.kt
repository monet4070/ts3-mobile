package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A bounded recovery budget, independent of Android and of individual retry attempts. */
internal class SessionPowerPolicy(private val recoveryBudgetMs: Long = 120_000L) {
    private var recoveryStartedAtMs: Long? = null

    fun beginSession() {
        recoveryStartedAtMs = null
    }

    fun leaseMs(
        enabled: Boolean,
        phase: ConnectionPhase,
        networkAvailable: Boolean,
        nowMs: Long,
        speechActive: Boolean = false,
    ): Long {
        if (phase == ConnectionPhase.CONNECTED || phase in disconnectedPhases) {
            recoveryStartedAtMs = null
        } else if (phase in recoveryPhases && recoveryStartedAtMs == null) {
            recoveryStartedAtMs = nowMs
        }
        // ERROR releases the lock but retains the budget across failed retries.
        if (!networkAvailable) return 0L
        if (!enabled) return if (phase == ConnectionPhase.CONNECTED && speechActive) SPEECH_LEASE_MS else 0L
        return when (phase) {
            ConnectionPhase.CONNECTED -> MAX_LEASE_MS
            in recoveryPhases ->
                (recoveryBudgetMs - (nowMs - (recoveryStartedAtMs ?: nowMs)))
                    .coerceIn(0L, MAX_LEASE_MS)
            else -> 0L
        }
    }

    companion object {
        const val MAX_LEASE_MS = 600_000L
        const val SPEECH_LEASE_MS = 60_000L
        private val recoveryPhases = setOf(ConnectionPhase.CONNECTING, ConnectionPhase.RECONNECTING)
        private val disconnectedPhases = setOf(ConnectionPhase.DISCONNECTING, ConnectionPhase.DISCONNECTED)
    }
}

internal interface SessionCpuLock {
    val isHeld: Boolean

    fun acquire(timeoutMs: Long)

    fun release()
}

internal interface SessionWifiLock {
    val isHeld: Boolean

    fun acquire()

    fun release()
}

/** Only the service owns this controller; a timed lease is renewed while a live session needs it. */
internal class SessionPowerController(
    private val scope: CoroutineScope,
    private val cpuLock: SessionCpuLock,
    private val clockMs: () -> Long,
    private val onHeldChanged: (Boolean) -> Unit,
    private val policy: SessionPowerPolicy = SessionPowerPolicy(),
    private val isSessionActive: () -> Boolean = { true },
    private val wifiLock: SessionWifiLock? = null,
    private val onWifiLockError: (RuntimeException) -> Unit = {},
    private val onCpuLockError: (RuntimeException) -> Unit = { error ->
        System.err.println("TS3_AUDIO: CPU wake lock failed: ${error.sanitizedFailureTypes()}")
    },
) : AutoCloseable {
    private var enabled = false
    private var phase = ConnectionPhase.DISCONNECTED
    private var networkAvailable = false
    private var speechActive = false
    private var wifiConnected = false
    private var renewalJob: Job? = null
    private var closed = false
    private var lastReportedHeld = false

    @Synchronized
    fun startManualSession(
        enabled: Boolean,
        networkAvailable: Boolean,
    ) {
        if (closed) return
        policy.beginSession()
        // Start the lease before the collector observes CONNECTING; use current
        // inputs because explicit disconnect clears the controller's cache.
        update(enabled, ConnectionPhase.CONNECTING, networkAvailable)
    }

    @Synchronized
    fun update(
        enabled: Boolean,
        phase: ConnectionPhase,
        networkAvailable: Boolean,
        speechActive: Boolean = false,
        wifiConnected: Boolean = false,
    ) {
        if (closed) return
        this.enabled = enabled
        this.phase = phase
        this.networkAvailable = networkAvailable
        this.speechActive = speechActive
        this.wifiConnected = wifiConnected
        renewalJob?.cancel()
        val renewalDelay = renew()
        if (renewalDelay <= 0L) return
        renewalJob =
            scope.launch {
                var nextDelay = renewalDelay
                while (nextDelay > 0L) {
                    delay(nextDelay)
                    nextDelay = synchronized(this@SessionPowerController) { if (closed) 0L else renew() }
                }
            }
    }

    private fun renew(): Long {
        val lease = policy.leaseMs(enabled, phase, networkAvailable && isSessionActive(), clockMs(), speechActive)
        try {
            if (lease > 0L) cpuLock.acquire(lease) else releaseIfHeld()
        } catch (error: RuntimeException) {
            onCpuLockError(error)
            updateWifiLock(false)
            reportHeldState()
            return 0L
        }
        val wifiNeeded = lease > 0L && phase == ConnectionPhase.CONNECTED && speechActive && wifiConnected && cpuLock.isHeld
        val wifiReleasePending = updateWifiLock(wifiNeeded)
        reportHeldState()
        val cpuRenewalDelay = if (!enabled) lease / 2 else minOf(lease, RENEW_INTERVAL_MS)
        if (!wifiReleasePending) return cpuRenewalDelay
        return if (cpuRenewalDelay > 0L) minOf(cpuRenewalDelay, WIFI_RELEASE_RETRY_MS) else WIFI_RELEASE_RETRY_MS
    }

    @Synchronized
    override fun close() {
        closed = true
        renewalJob?.cancel()
        try {
            releaseIfHeld()
        } finally {
            if (updateWifiLock(false)) updateWifiLock(false)
        }
        reportHeldState()
    }

    /** Returns true while an unwanted lock still needs release. */
    private fun updateWifiLock(needed: Boolean): Boolean {
        val lock = wifiLock ?: return false
        try {
            if (needed && !lock.isHeld) lock.acquire()
            if (!needed && lock.isHeld) lock.release()
        } catch (error: RuntimeException) {
            if (needed && lock.isHeld) {
                runCatching(lock::release).onFailure(error::addSuppressed)
            }
            onWifiLockError(error)
        }
        return !needed && lock.isHeld
    }

    private fun releaseIfHeld() {
        if (!cpuLock.isHeld) return
        try {
            cpuLock.release()
        } catch (error: RuntimeException) {
            // A timed Android lock may expire between isHeld and release.
            // Only tolerate that race; a still-held lock is a real failure.
            if (cpuLock.isHeld) throw error
        }
    }

    private fun reportHeldState() {
        val held = cpuLock.isHeld
        if (held != lastReportedHeld) {
            lastReportedHeld = held
            onHeldChanged(held)
        }
    }

    companion object {
        private const val RENEW_INTERVAL_MS = 300_000L
        private const val WIFI_RELEASE_RETRY_MS = 1_000L
    }
}
