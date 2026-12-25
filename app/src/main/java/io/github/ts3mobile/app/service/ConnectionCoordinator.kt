package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.app.chat.ChatHistoryAccount
import io.github.ts3mobile.app.chat.SessionChatController
import io.github.ts3mobile.app.identity.IdentityConnectionLease
import io.github.ts3mobile.app.identity.IdentityFailure
import io.github.ts3mobile.app.identity.IdentityOperationException
import io.github.ts3mobile.app.identity.IdentityUseGate
import io.github.ts3mobile.protocol.ChannelMoveUnconfirmedException
import io.github.ts3mobile.protocol.ConnectionFailureCategory
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.LivenessProbeResult
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3PokeEvent
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3SessionListener
import io.github.ts3mobile.protocol.Ts3TextEvent
import io.github.ts3mobile.protocol.Ts3jSessionClient
import io.github.ts3mobile.protocol.VoiceFrame
import io.github.ts3mobile.protocol.VoicePacketReadFailureReason
import io.github.ts3mobile.protocol.connectionFailureCategory
import io.github.ts3mobile.protocol.isRetryableConnectionFailure
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Service-side collaborators the connection state machine needs, exposed as
 * behavior-level operations instead of component references so the
 * coordinator can be unit-tested on the JVM with a fake host.
 */
internal interface ConnectionCoordinatorHost {
    val serviceScope: CoroutineScope
    val sessionMutex: Mutex
    val sessionGeneration: SessionGeneration
    val networkAvailable: StateFlow<Boolean>
    val mutableState: MutableStateFlow<TeamSpeakServiceState>
    val reconnectPolicy: ReconnectPolicy
    val diagnosticsRecorder: DiagnosticsRecorder

    fun conciseMessage(error: Throwable): String

    fun updateNotification()

    fun refreshDiagnostics()

    fun refreshDiagnosticsOnTick() = refreshDiagnostics()

    fun beginParticipantAudioSession(replaceState: (Map<String, ParticipantAudioSettings>) -> Unit) = replaceState(emptyMap())

    fun resetParticipantGains()

    fun resetMicrophoneForConnection()

    suspend fun stopMicrophoneCapture()

    suspend fun createIdentity(): String

    suspend fun createIdentity(identityProfileId: String?): String = createIdentity()

    fun startAudioRouting()

    fun stopAudioRouting()

    fun applySelectedPlaybackMuted()

    suspend fun startPlayback()

    fun stopPlayback()

    fun clearPlaybackMuted()

    fun attachMicrophoneTo(session: Ts3SessionClient)

    fun stopMicrophoneImmediately()

    fun invalidateFloatingPtt() = Unit

    fun reconcileMicrophone()

    fun applyParticipantAudioSettings(snapshot: SessionSnapshot)

    fun submitVoiceFrame(frame: VoiceFrame)

    fun removeForegroundNotification()

    fun requestStopSelf()

    /**
     * Records one fixed-category journal event. Categories and numeric results
     * only: no message text, address, nickname, identity or password may reach it.
     */
    fun recordDiagnostic(
        kind: DiagnosticEventKind,
        code: Long = 0L,
    ) = Unit

    /**
     * Removes the foreground notification and stops the service while [exitToken]
     * is still the newest exit request.
     *
     * The service performs the ownership check and both side effects inside one
     * main-thread action, so an exit that a newer connect or a newer exit already
     * replaced cannot stop the service under it. The default keeps hosts without a
     * main-thread seam working and delegates to the unconditional teardown.
     */
    fun finishExitOnMainThread(exitToken: Long) {
        removeForegroundNotification()
        requestStopSelf()
    }

    /** Re-checks the failed session epoch in the main-thread teardown action. */
    fun finishTerminalOnMainThread(epoch: Long) {
        removeForegroundNotification()
        requestStopSelf()
    }

    /**
     * Removes the foreground notification after a bounded recovery gave up.
     *
     * The service re-checks [epoch] on the main thread and keeps running, so the
     * user can still read the explanation and retry manually.
     */
    fun removeForegroundNotificationOnMainThread(epoch: Long) = removeForegroundNotification()

    /**
     * Called once per attempt, before the socket is opened, so a diagnostics
     * journal can record attempts even when short-lived states are conflated.
     */
    fun onConnectionAttempt(reconnecting: Boolean) = Unit

    /** A new user-requested session starts a fresh recovery power budget. */
    fun onManualConnectionStarted() = Unit

    /**
     * Called only for the current listener once an attempt is confirmed
     * established. The service persists the connected server here.
     */
    fun onConnectionSucceeded(
        config: ServerConfig,
        rememberEndpoint: Boolean,
    ) = Unit

    /**
     * Called with the failure the coordinator is acting on, after the active
     * listener and session epoch have been checked. Detail stays protocol text;
     * callers must map it to a closed category before persisting it.
     */
    fun onConnectionFailure(status: ConnectionStatus) = Unit

    /** The transport closed without delivering a protocol failure callback. */
    fun onTransportDisconnected() = Unit

    /**
     * The connected watch did not execute for at least the gap threshold. This
     * reports watch scheduling only: it never infers a CPU, freeze or network
     * root cause and never changes connection behavior.
     */
    fun onWatchExecutionGap(gapSeconds: Long) = Unit
}

/**
 * Owns the session-epoch state (session, listener, restore target, jobs) and
 * the connection/reconnect state machine extracted from TeamSpeakService per
 * ADR-0005. The service keeps the binder, notification, diagnostics recorder
 * and Android component ownership; this class never touches a Service.
 */
internal class ConnectionCoordinator(
    private val host: ConnectionCoordinatorHost,
    // Monotonic milliseconds. The default stays JVM-only and does not count deep
    // sleep; the Android service injects SystemClock.elapsedRealtime().
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val chat: SessionChatController? = null,
    private val identityGate: IdentityUseGate = IdentityUseGate(),
    private val sessionMutexTimeoutMs: Long = SESSION_MUTEX_TIMEOUT_MS,
    private val sessionFactory: () -> Ts3SessionClient = { Ts3jSessionClient() },
) : ReconnectEngine.Delegate {

    @Volatile
    private var session: Ts3SessionClient? = null
    private var sessionEpoch: Long? = null

    private val nextChatAttempt = AtomicLong()
    private val listenerRef = AtomicReference<SessionListener?>(null)
    private var activeListener: SessionListener?
        get() = listenerRef.get()
        set(value) = listenerRef.set(value)

    @Volatile
    private var connectedOnce = false

    private var desiredConfig: ServerConfig? = null

    @Volatile
    private var identityLease: IdentityConnectionLease? = null
    private var identityMaterial: String? = null
    private var connectionJob: Job? = null
    private var stableConnectionJob: Job? = null
    private var connectedWatchJob: Job? = null

    private val ownership = SessionRequestOwnership()
    private val exitLock = Any()
    private var exitJob: Job? = null
    private var activeExitToken: Long? = null
    private val exitJobs = mutableSetOf<Job>()

    @Volatile
    private var closed = false

    @Volatile
    private var deferredAudioCleanupPending = false

    private val exitRunner =
        SessionExitRunner(
            host,
            ownership,
            clockMs,
            { closed },
            onDeferredCleanupPending = { deferredAudioCleanupPending = true },
            onAudioReclaimed = { deferredAudioCleanupPending = false },
        )

    @Volatile
    private var exitSession: Ts3SessionClient? = null

    /** True while [exitToken] is still the newest exit request. */
    fun isLatestExit(exitToken: Long): Boolean = ownership.isLatestExit(exitToken)

    @Volatile
    private var livenessJob: Job? = null

    @Volatile
    private var networkLossJob: Job? = null

    private val monitor = ConnectionMonitor(clockMs)
    private val reconnectEngine =
        ReconnectEngine(host, this) { block ->
            identityLease?.prepare(host.serviceScope, block)
        }

    @Volatile
    private var refusedEpoch: Long? = null
    private val channelRestore = ChannelRestoreTracker()
    private var rememberEndpoint = true
    private var activeIdentityProfileId: String? = null

    fun beginConnection(
        config: ServerConfig,
        rememberEndpoint: Boolean = true,
        identityProfileId: String? = null,
    ): Boolean {
        if (closed) return false
        val lease = IdentityConnectionLease.acquire(identityGate) ?: return false
        activeIdentityProfileId = identityProfileId
        // Registered first and synchronously: a connect always takes ownership away
        // from an exit that is still finishing, so that exit can no longer stop the
        // service or clear this request's state.
        val epoch =
            synchronized(exitLock) {
                identityLease?.retire()
                identityLease = lease
                ownership.beginConnect()
                host.sessionGeneration.beginSession()
            }
        chat?.begin(epoch)
        host.onManualConnectionStarted()
        connectedOnce = false
        reconnectEngine.resetAttemptCount()
        host.diagnosticsRecorder.resetSession()
        desiredConfig = config
        this.rememberEndpoint = rememberEndpoint
        identityMaterial = null
        channelRestore.reset()
        config.defaultChannelId?.let { channelRestore.rememberManualJoin(it, config.channelPassword) }
        listenerRef.getAndSet(null)?.cancelChannelMove()
        cancelConnectionObservers()
        reconnectEngine.cancel()
        connectionJob?.cancel()

        val selectedMicrophoneMode = host.mutableState.value.microphoneMode
        val selectedMicrophoneSettings = host.mutableState.value.microphoneSettings
        val selectedPlaybackMuted = host.mutableState.value.playbackMuted
        host.resetParticipantGains()
        host.resetMicrophoneForConnection()
        host.beginParticipantAudioSession { participantSettings ->
            host.mutableState.update { current ->
                TeamSpeakServiceState(
                    status = ConnectionStatus(ConnectionPhase.CONNECTING),
                    serverLabel = "${config.host}:${config.port}",
                    microphoneMode = selectedMicrophoneMode,
                    microphoneSettings = selectedMicrophoneSettings,
                    playbackMuted = selectedPlaybackMuted,
                    participantAudioSettings = participantSettings,
                    audioRouting = current.audioRouting,
                    diagnostics = host.diagnosticsRecorder.snapshot(),
                    audioDiagnostics = current.audioDiagnostics,
                    backgroundRuntime = current.backgroundRuntime,
                    bookmarkConnection =
                        BookmarkConnection(
                            UUID.randomUUID().toString(),
                            config.host.trim(),
                            config.port,
                            config.nickname.trim(),
                            identityProfileId,
                        ),
                )
            }
        }
        // A session captured by an in-flight exit is already out of `session`, so
        // this never closes the socket that exit is still using.
        val previousSession =
            synchronized(exitLock) {
                if (sessionEpoch != epoch) {
                    sessionEpoch = null
                    session.also { session = null }
                } else {
                    null
                }
            }
        runCatching { previousSession?.close() }

        val previousExit = synchronized(exitLock) { exitJob }
        connectionJob =
            lease.prepare(host.serviceScope) {
                // Request order is established before IO scheduling, not by which
                // coroutine happens to acquire the session mutex first.
                val waitStartedMs = clockMs()
                val exitSettled =
                    if (previousExit != null && !previousExit.isCompleted) {
                        withTimeoutOrNull(sessionMutexTimeoutMs) {
                            previousExit.join()
                            true
                        } == true
                    } else {
                        true
                    }
                if (!isEpochActive(epoch)) return@prepare
                if (!exitSettled) {
                    finishSessionBusyFailure(epoch)
                    return@prepare
                }
                val remainingMutexTimeoutMs =
                    (sessionMutexTimeoutMs - (clockMs() - waitStartedMs).coerceAtLeast(0L)).coerceAtLeast(0L)
                when (
                    val result =
                        performConnectionAttempt(
                            config,
                            epoch,
                            reconnecting = false,
                            mutexTimeoutMs = remainingMutexTimeoutMs,
                        )
                ) {
                    AttemptResult.Success,
                    AttemptResult.Stale,
                    -> Unit

                    is AttemptResult.Failed -> {
                        when {
                            connectedOnce && result.retryable -> reconnectEngine.launch(result.status, epoch)
                            else -> finishTerminalFailure(result.status, epoch, result.message)
                        }
                    }
                }
            }
        connectionJob?.start()
        return true
    }

    /** User-visible disconnect; the same single exit as task removal. */
    fun requestDisconnect() = requestExit(ExitTrigger.USER_DISCONNECT)

    /**
     * Starts the one bounded exit for the current session.
     *
     * Everything up to the job launch runs synchronously on the caller's thread —
     * the main thread for task removal and notification actions — so the exit is
     * registered before any IO starts and a connect that arrives immediately after
     * is registered after it and owns the service again.
     *
     * The captured session leaves [session] here: from this point only this exit
     * may touch it, so [beginConnection] cannot close the socket it is using and
     * cannot cancel this job. Reconnect, liveness, the stable-connection reset and
     * the connected watch are cancelled at once, and no further voice frame can
     * leave the captured socket. The blocking capture stop, the protocol exit and
     * the local release then run on IO inside one monotonic budget.
     */
    fun requestExit(trigger: ExitTrigger) {
        if (closed) return
        val exitLease = IdentityConnectionLease.acquire(identityGate) ?: return
        val captured: Ts3SessionClient?
        val handshaking: Boolean
        val deadlineMs: Long
        val firstExit: Boolean
        val exitToken: Long
        val previousLease: IdentityConnectionLease?
        synchronized(exitLock) {
            if (closed) {
                exitLease.retire()
                return
            }
            exitToken = ownership.beginExit()
            captured = session
            session = null
            sessionEpoch = null
            if (captured != null) exitSession = captured
            handshaking = host.mutableState.value.status.phase in interruptibleConnectionPhases
            deadlineMs = clockMs() + EXIT_BUDGET_MS
            // A second request for the same session joins the running exit instead
            // of sending a second leave command.
            firstExit = exitToken != activeExitToken || exitJob == null
            if (firstExit) {
                host.sessionGeneration.invalidate()
                previousLease = identityLease.also { identityLease = null }
            } else {
                previousLease = null
            }
        }
        previousLease?.retire()
        if (!firstExit) {
            exitLease.retire()
            return
        }
        chat?.clear()
        listenerRef.getAndSet(null)?.cancelChannelMove()
        connectionJob?.cancel()
        reconnectEngine.cancel()
        cancelConnectionObservers()
        // Best effort and non-blocking: detaching the voice source stops the old
        // socket's microphone timer, so no further frame can be sent while the
        // exit is still being prepared. A failure here is not fatal because the
        // socket is closed unconditionally below.
        runCatching { captured?.setVoiceSource(null) }
        host.mutableState.update { current ->
            current
                .withStatus(ConnectionStatus(ConnectionPhase.DISCONNECTING))
                .copy(isTransmitting = false, snapshot = SessionSnapshot.Empty)
        }
        host.updateNotification()
        val job =
            synchronized(exitLock) {
                if (closed) {
                    if (exitSession === captured) exitSession = null
                    null
                } else {
                    val previous = exitJob
                    checkNotNull(
                        exitLease.prepare(host.serviceScope) {
                            previous?.join()
                            exitRunner.run(trigger, captured, handshaking, deadlineMs, exitToken) {
                                if (exitSession === captured) exitSession = null
                            }
                        },
                    ).also {
                        exitJob = it
                        activeExitToken = exitToken
                        exitJobs += it
                    }
                }
            }
        if (job == null) {
            runCatching { captured?.close() }
            exitLease.retire()
            return
        }
        job.invokeOnCompletion { synchronized(exitLock) { exitJobs.remove(job) } }
        identityMaterial = null
        exitLease.retire()
        job.start()
    }

    fun joinChannel(
        channelId: Int,
        password: String,
        expectedConnectionToken: String? = null,
    ) {
        val current = host.mutableState.value
        if (current.status.phase != ConnectionPhase.CONNECTED) return
        if (expectedConnectionToken != null &&
            (current.bookmarkConnection?.token != expectedConnectionToken || current.snapshot.channels.count { it.id == channelId } != 1)
        ) {
            host.mutableState.update { it.copy(channelError = UserMessage.ChannelTargetChanged) }
            return
        }
        if (current.switchingChannelId != null) return
        if (current.snapshot.currentChannelId == channelId) return
        val listener = activeListener ?: return
        val captured = session ?: return
        host.diagnosticsRecorder.recordChannelJoinAttempt()
        host.refreshDiagnostics()
        withChannelSession(listener, captured) {
            host.mutableState.update {
                it.copy(
                    switchingChannelId = channelId,
                    channelError = null,
                    voiceChannelVisit = it.voiceChannelVisit + 1,
                    channelBeforeReconnect = null,
                    networkCheck = it.networkCheck?.takeIf { check -> check == NetworkCheck.CHECKING },
                )
            }
            host.stopMicrophoneImmediately()
            host.invalidateFloatingPtt()
            host.updateNotification()
            syncChatContext(listener)
            moveToChannel(listener, captured, ChannelRestoreTarget(channelId, password), restoring = false)
        }
    }

    /**
     * Identity-aware default-network update fed by [DefaultNetworkMonitor].
     *
     * Android can briefly have no default network during a handoff. Leave a live
     * session intact during that gap and probe the same transport once the
     * replacement is usable. Pending capabilities alone do not start recovery.
     */
    fun onNetworkChanged(state: DefaultNetworkState) {
        val epoch = host.sessionGeneration.activeEpoch
        when (monitor.networkChanged(state)) {
            NetworkTransition.PENDING, NetworkTransition.UNCHANGED -> Unit
            NetworkTransition.UNAVAILABLE -> if (epoch != null) onNetworkUnavailable(state, epoch)
            NetworkTransition.SWITCHED -> {
                networkLossJob?.cancel()
                verifySessionAfterNetworkSwitch(state.generation)
            }
        }
    }

    /**
     * Boolean compatibility path for callers that do not track network identity
     * yet. Only a genuine availability transition advances the generation, so a
     * duplicate capability callback cannot be mistaken for a network switch.
     */
    fun onNetworkChanged(available: Boolean) {
        val previous = monitor.networkState
        val generation =
            if (available && !previous.isAvailable) previous.generation + 1 else previous.generation
        onNetworkChanged(
            DefaultNetworkState(
                isAvailable = available,
                isBlocked = previous.isBlocked,
                networkKey = previous.networkKey,
                generation = generation,
            ),
        )
    }

    private fun onNetworkUnavailable(
        state: DefaultNetworkState,
        epoch: Long,
    ) {
        if (host.mutableState.value.status.phase == ConnectionPhase.CONNECTED && monitor.networkState == state) {
            livenessJob?.cancel()
            activeListener?.takeIf { it.epoch == epoch && it.connected }?.let { listener ->
                if (state.isBlocked) {
                    endSessionForNetworkLoss(listener) { monitor.networkState == state }
                } else if (networkLossJob?.isActive != true) {
                    val checking = markNetworkCheckPending(listener, state)
                    networkLossJob =
                        launchIdentityWork(epoch) {
                            delay(ConnectionLivenessPolicy.DEFAULT_NETWORK_LOSS_GRACE_MS)
                            endSessionForNetworkLoss(listener) { isActive && !monitor.networkState.isAvailable }
                        }
                    if (checking) host.updateNotification()
                }
            }
        }
        if (host.mutableState.value.status.phase == ConnectionPhase.RECONNECTING) {
            val updated =
                host.sessionGeneration.withActive(epoch) {
                    host.mutableState.update { current ->
                        if (current.status.phase == ConnectionPhase.RECONNECTING && monitor.networkState == state) {
                            current.withStatus(
                                ConnectionStatus(ConnectionPhase.RECONNECTING, retryable = true),
                                UserMessage.WaitingForNetwork,
                            )
                        } else {
                            current
                        }
                    }
                }
            if (updated) host.updateNotification()
        }
    }

    private fun markNetworkCheckPending(
        listener: SessionListener,
        network: DefaultNetworkState,
    ): Boolean {
        var changed = false
        host.sessionGeneration.withActive(listener.epoch) {
            if (activeListener !== listener || !listener.connected || monitor.networkState != network) return@withActive
            if (host.mutableState.value.networkCheck == NetworkCheck.CHECKING) return@withActive
            host.mutableState.update { it.copy(networkCheck = NetworkCheck.CHECKING) }
            changed = true
        }
        return changed
    }

    private fun endSessionForNetworkLoss(
        listener: SessionListener,
        lossStillCurrent: () -> Boolean,
    ) = onEstablishedSessionEnded(
        listener,
        ConnectionStatus(ConnectionPhase.DISCONNECTED, ConnectionLivenessPolicy.NETWORK_LOST_DETAIL, retryable = true),
        canEndSession = lossStillCurrent,
    )

    /**
     * Verifies a session that survived a default-network switch with one bounded
     * control round trip. The result is discarded when the listener was replaced
     * or the user disconnected first, so a late probe can never revive a session
     * that is already gone.
     */
    private fun verifySessionAfterNetworkSwitch(generation: Long) {
        val listener = activeListener?.takeIf { it.connected } ?: return
        if (host.mutableState.value.status.phase != ConnectionPhase.CONNECTED) return
        val probeSession = session ?: return
        val binding = MonitoredSession(listener.epoch, probeSession, listener)
        val network = monitor.networkState.takeIf { it.generation == generation && it.isAvailable } ?: return
        livenessJob?.cancel()
        val checking = markNetworkCheckPending(listener, network)
        livenessJob =
            launchIdentityWork(listener.epoch) {
                val observation = monitor.probe(binding, generation)
                if (!isActive) return@launchIdentityWork
                if (!isMonitoredSessionActive(observation.binding) || !listener.connected) return@launchIdentityWork
                if (!monitor.isCurrentNetwork(observation.networkGeneration)) return@launchIdentityWork
                if (observation.retried) host.recordDiagnostic(DiagnosticEventKind.NETWORK_PROBE_NOT_SUBMITTED)
                host.recordDiagnostic(
                    when (observation.result) {
                        LivenessProbeResult.SERVER_REPLIED -> DiagnosticEventKind.NETWORK_PROBE_REPLIED
                        LivenessProbeResult.NOT_SUBMITTED -> DiagnosticEventKind.NETWORK_PROBE_NOT_SUBMITTED
                        LivenessProbeResult.UNCONFIRMED -> DiagnosticEventKind.NETWORK_PROBE_UNCONFIRMED
                        LivenessProbeResult.TRANSPORT_CLOSED -> DiagnosticEventKind.NETWORK_PROBE_TRANSPORT_CLOSED
                    },
                )
                // The local watchdog remains responsible for a transport that never
                // got a chance to probe this network.
                if (observation.result == LivenessProbeResult.NOT_SUBMITTED || observation.result == LivenessProbeResult.SERVER_REPLIED) {
                    val replied = observation.result == LivenessProbeResult.SERVER_REPLIED
                    val check = if (replied) NetworkCheck.SERVER_REPLIED else NetworkCheck.NOT_SUBMITTED
                    var updated = false
                    host.sessionGeneration.withActive(listener.epoch) {
                        if (isActive && activeListener === listener && monitor.isCurrentNetwork(observation.networkGeneration)) {
                            if (replied) listener.establishedNetworkGeneration = generation
                            host.mutableState.update { it.copy(networkCheck = check) }
                            updated = true
                        }
                    }
                    if (updated) host.updateNotification()
                } else {
                    onEstablishedSessionEnded(
                        listener,
                        ConnectionStatus(
                            ConnectionPhase.DISCONNECTED,
                            ConnectionLivenessPolicy.NETWORK_SWITCH_UNVERIFIED_DETAIL,
                            retryable = true,
                        ),
                        canEndSession = { isActive && monitor.isCurrentNetwork(observation.networkGeneration) },
                    )
                }
            }
        if (checking) host.updateNotification()
    }

    fun close() {
        closed = true
        ownership.invalidate()
        host.sessionGeneration.invalidate()
        chat?.clear()
        listenerRef.getAndSet(null)?.cancelChannelMove()
        connectionJob?.cancel()
        reconnectEngine.cancel()
        cancelConnectionObservers()
        synchronized(exitLock) { exitJobs.toList() }.forEach { it.cancel() }
        // Destruction releases local resources only: the session an exit captured is
        // closed here instead of starting a new network exit on a scope that is
        // about to be cancelled, and nothing waits for the server.
        val capturedExit = synchronized(exitLock) { exitSession.also { exitSession = null } }
        runCatching { capturedExit?.close() }
        val current =
            synchronized(exitLock) {
                sessionEpoch = null
                session.also { session = null }
            }
        runCatching { current?.close() }
        identityMaterial = null
        identityLease?.retire()
    }

    override suspend fun performAttempt(epoch: Long): AttemptResult {
        val config = desiredConfig ?: return AttemptResult.Stale
        return performConnectionAttempt(config, epoch, reconnecting = true)
    }

    override fun confirmedNetworkGeneration(): Long? = monitor.confirmedNetworkGeneration()

    /** Stop a refused handshake immediately, even if the blocking call ignores interruption. */
    private fun stopRefusedAttempt(epoch: Long) {
        val captured =
            synchronized(exitLock) {
                if (!isEpochActive(epoch)) return
                activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                val previous =
                    if (sessionEpoch == epoch) {
                        sessionEpoch = null
                        session.also { session = null }
                    } else {
                        null
                    }
                previous to connectionJob
            }
        // No mutex acquisition or cancellation join before the socket is closed.
        runCatching { captured.first?.close() }
        captured.second?.cancel()
    }

    private suspend fun performConnectionAttempt(
        config: ServerConfig,
        epoch: Long,
        reconnecting: Boolean,
        mutexTimeoutMs: Long = sessionMutexTimeoutMs,
    ): AttemptResult {
        if (!host.sessionMutex.tryLockBounded(mutexTimeoutMs)) {
            if (isEpochActive(epoch)) finishSessionBusyFailure(epoch)
            return AttemptResult.Stale
        }
        var pendingCaptureFailure: UserMessage.MicrophoneFailed? = null
        var pendingReclaimFailure: Throwable? = null
        val attemptResult =
            try {
                val needsDegradedAudioReclaim = deferredAudioCleanupPending
                if (!isEpochActive(epoch)) {
                    AttemptResult.Stale
                } else {
                    val captureFailure = if (!reconnecting) host.releaseCapture() else null
                    if (captureFailure != null) {
                        pendingCaptureFailure = captureFailure
                        AttemptResult.Stale
                    } else {
                        var reclaimedOk = true
                        if (needsDegradedAudioReclaim) {
                            reclaimedOk =
                                try {
                                    reclaimAudioResourcesLocked()
                                    deferredAudioCleanupPending = false
                                    true
                                } catch (error: Throwable) {
                                    if (error is CancellationException) throw error
                                    pendingReclaimFailure = error
                                    false
                                }
                        }
                        if (!reclaimedOk || !isEpochActive(epoch)) {
                            AttemptResult.Stale
                        } else {
                            executeLockedConnectionAttempt(config, epoch, reconnecting)
                        }
                    }
                }
            } finally {
                host.sessionMutex.unlock()
            }
        pendingCaptureFailure?.let { failure ->
            finishTerminalFailure(ConnectionStatus(ConnectionPhase.ERROR), epoch, failure)
        }
        pendingReclaimFailure?.let { failure ->
            finishReclaimFailure(epoch, failure)
        }
        return attemptResult
    }

    private suspend fun executeLockedConnectionAttempt(
        config: ServerConfig,
        epoch: Long,
        reconnecting: Boolean,
    ): AttemptResult {
        host.diagnosticsRecorder.recordConnectionAttempt(reconnecting)
        host.onConnectionAttempt(reconnecting)
        host.refreshDiagnostics()

        val priorSession =
            synchronized(exitLock) {
                if (!isEpochActive(epoch)) return AttemptResult.Stale
                activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                if (sessionEpoch == null || sessionEpoch == epoch) {
                    sessionEpoch = null
                    session.also { session = null }
                } else {
                    null
                }
            }
        priorSession?.close()

        var attemptListener: SessionListener? = null
        var newSession: Ts3SessionClient? = null
        val profileId = activeIdentityProfileId
        return try {
            host.startAudioRouting()
            val identity = identityMaterial ?: host.createIdentity(profileId)
            if (!isEpochActive(epoch)) return AttemptResult.Stale
            identityMaterial = identity
            host.mutableState.update { it.copy(identityReady = true) }

            host.applySelectedPlaybackMuted()
            host.resetParticipantGains()
            host.startPlayback()

            val createdSession = sessionFactory()
            newSession = createdSession
            val listener = SessionListener(epoch, reconnecting, chat?.historyAccount(config, identity))
            attemptListener = listener
            val accepted =
                synchronized(exitLock) {
                    if (!isEpochActive(epoch) || refusedEpoch == epoch) {
                        false
                    } else {
                        activeListener = listener
                        session = createdSession
                        sessionEpoch = epoch
                        true
                    }
                }
            if (!accepted) {
                createdSession.close()
                return AttemptResult.Stale
            }
            host.attachMicrophoneTo(createdSession)
            runInterruptible { createdSession.connect(config, identity, listener) }
            listener.reconnectRefusal?.let { refusal ->
                listener.retire()
                takeOwnedSession(epoch)?.close()
                return reportFailedAttempt(refusal, epoch, reconnecting)
            }
            if (!isListenerActive(listener)) {
                createdSession.close()
                synchronized(exitLock) {
                    if (session === createdSession) {
                        session = null
                        if (sessionEpoch == epoch) sessionEpoch = null
                    }
                }
                return if (refusedEpoch == epoch) {
                    AttemptResult.Stale
                } else if (isEpochActive(epoch)) {
                    val status = host.mutableState.value.status
                    AttemptResult.Failed(status, status.retryable)
                } else {
                    AttemptResult.Stale
                }
            }
            if (host.mutableState.value.status.phase == ConnectionPhase.CONNECTED) {
                AttemptResult.Success
            } else {
                val status = host.mutableState.value.status
                listener.retire()
                createdSession.close()
                synchronized(exitLock) {
                    if (session === createdSession) {
                        session = null
                        if (sessionEpoch == epoch) sessionEpoch = null
                    }
                }
                AttemptResult.Failed(status, status.retryable && reconnecting)
            }
        } catch (error: Throwable) {
            if (error is CancellationException) {
                val owned = takeOwnedSession(epoch)
                if (owned != null) {
                    runCatching { owned.close() }
                } else {
                    runCatching { newSession?.close() }
                }
                activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                throw error
            }
            val failedSession = takeOwnedSession(epoch)
            activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
            failedSession?.close()
            if (!isEpochActive(epoch)) return AttemptResult.Stale
            if (refusedEpoch == epoch) return AttemptResult.Stale

            val identityMessage =
                if (profileId != null) {
                    when ((error as? IdentityOperationException)?.failure) {
                        IdentityFailure.EMPTY -> UserMessage.BoundIdentityMissing
                        IdentityFailure.UNREADABLE, IdentityFailure.STORAGE_FAILED -> UserMessage.BoundIdentityUnreadable
                        else -> null
                    }
                } else {
                    null
                }
            if (identityMessage != null) {
                return reportFailedAttempt(ConnectionStatus(ConnectionPhase.ERROR, retryable = false), epoch, reconnecting, identityMessage)
            }
            val status =
                attemptListener?.reconnectRefusal ?: ConnectionStatus(
                    ConnectionPhase.ERROR,
                    host.conciseMessage(error),
                    retryable = error.isRetryableConnectionFailure(),
                    category = error.connectionFailureCategory(),
                )
            reportFailedAttempt(status, epoch, reconnecting)
        }
    }

    private fun reportFailedAttempt(
        status: ConnectionStatus,
        epoch: Long,
        reconnecting: Boolean,
        statusMessage: UserMessage? = null,
    ): AttemptResult {
        val reported =
            host.sessionGeneration.withActive(epoch) {
                if (!reconnecting || status.category != ConnectionFailureCategory.CLONES_LIMIT) {
                    val message = statusMessage ?: failureMessageFor(status, reconnecting)
                    val display = if (reconnecting && status.retryable) status.copy(phase = ConnectionPhase.RECONNECTING) else status
                    host.mutableState.update { current -> current.withStatus(display, message).copy(snapshot = SessionSnapshot.Empty) }
                }
                host.diagnosticsRecorder.recordConnectionFailure(status.retryable)
                host.onConnectionFailure(status)
            }
        if (!reported) return AttemptResult.Stale
        host.refreshDiagnostics()
        return AttemptResult.Failed(status, status.retryable && reconnecting, statusMessage)
    }

    private inner class SessionListener(
        val epoch: Long,
        val reconnecting: Boolean,
        val historyAccount: ChatHistoryAccount?,
    ) : Ts3SessionListener {

        @Volatile
        var connected = false
        var establishedNetworkGeneration: Long? = null

        @Volatile
        var reconnectRefusal: ConnectionStatus? = null
            private set
        val chatAttempt = nextChatAttempt.incrementAndGet()
        private val channelMove = AtomicReference<Job?>(null)

        fun retire(): Boolean {
            if (!listenerRef.compareAndSet(this, null)) return false
            cancelChannelMove()
            return true
        }

        fun trackChannelMove(move: Job) {
            channelMove.getAndSet(move)?.cancel()
            move.invokeOnCompletion { channelMove.compareAndSet(move, null) }
            if (!isListenerActive(this)) move.cancel()
        }

        fun cancelChannelMove() {
            channelMove.getAndSet(null)?.cancel()
        }

        override fun onTextMessage(event: Ts3TextEvent) {
            withCurrentListener {
                if (connected) chat?.receive(epoch, chatAttempt, event)
            }
        }

        override fun onPoke(event: Ts3PokeEvent) {
            withCurrentListener { if (connected) chat?.receivePoke(epoch, chatAttempt, event) }
        }

        override fun onStatusChanged(status: ConnectionStatus) {
            if (!isListenerActive(this) || reconnectRefusal != null) return
            when (status.phase) {
                ConnectionPhase.CONNECTING -> {
                    if (!reconnecting) withCurrentListener { host.mutableState.update { it.withStatus(status) } }
                }

                ConnectionPhase.CONNECTED -> {
                    onSessionConnected(this)
                }

                ConnectionPhase.DISCONNECTED,
                ConnectionPhase.ERROR,
                -> {
                    when {
                        reconnecting && !connected && status.category == ConnectionFailureCategory.CLONES_LIMIT -> {
                            withCurrentListener { reconnectRefusal = status.copy(phase = ConnectionPhase.ERROR, retryable = false) }
                        }

                        status.category == ConnectionFailureCategory.CLONES_LIMIT -> onConnectionRefused(this, status)

                        connected -> onEstablishedSessionEnded(this, status)

                        else -> {
                            withCurrentListener {
                                host.mutableState.update { current ->
                                    val next = current.withStatus(status)
                                    next.copy(snapshot = SessionSnapshot.Empty, isTransmitting = false)
                                }
                            }
                        }
                    }
                }

                ConnectionPhase.DISCONNECTING -> {
                    withCurrentListener {
                        host.mutableState.update { it.withStatus(status) }
                        host.updateNotification()
                    }
                }

                ConnectionPhase.RECONNECTING -> Unit
            }
        }

        override fun onOwnChannelMoved(targetChannelId: Int) {
            if (!isListenerActive(this) || !connected) return
            val current = host.mutableState.value
            val previous = current.snapshot.currentChannelId ?: return
            if (previous <= 0 || previous == targetChannelId) return
            if (current.switchingChannelId != targetChannelId) {
                host.stopMicrophoneImmediately()
            }
        }

        override fun onSnapshotChanged(snapshot: SessionSnapshot) {
            if (!isListenerActive(this)) return
            withCurrentListener {
                val previous = host.mutableState.value
                val channelChanged = previous.snapshot.currentChannelId != snapshot.currentChannelId
                if (channelChanged) host.diagnosticsRecorder.resetVoiceReception()
                host.mutableState.update { it.observeVoiceChannel(snapshot) }
                if (channelChanged && !previous.isRecoveringFloatingPttChannel) host.invalidateFloatingPtt()
                if (connected && channelChanged && previous.switchingChannelId == null) {
                    if ((previous.snapshot.currentChannelId ?: 0) > 0) {
                        host.stopMicrophoneImmediately()
                    } else if (host.mutableState.value.canUseChannelMicrophone) {
                        host.reconcileMicrophone()
                    }
                }
                host.applyParticipantAudioSettings(snapshot)
                if (connected) syncChatContext(this)
                if (connected) channelRestore.rememberSnapshot(snapshot.currentChannelId)
            }
            // The notification reads the latest service state. Building and delivering it can
            // take a Binder round trip, so it must not delay admission of the next voice frame.
            if (isListenerActive(this)) host.updateNotification()
        }

        override fun onVoiceFrame(frame: VoiceFrame) {
            if (frame.encodedData.isEmpty()) return
            if (!isListenerActive(this) || !connected) {
                host.diagnosticsRecorder.recordVoiceFrameDropped()
                return
            }
            withCurrentListener {
                host.diagnosticsRecorder.recordVoiceFrameReceived()
                host.submitVoiceFrame(frame)
            }
        }

        override fun onVoicePacketReadFailure(
            reason: VoicePacketReadFailureReason,
            reportDiagnostic: Boolean,
        ) {
            if (!isListenerActive(this) || !connected) return
            withCurrentListener {
                val firstStall = host.diagnosticsRecorder.recordVoicePacketReadFailure(reason)
                if (reportDiagnostic) host.recordDiagnostic(DiagnosticEventKind.VOICE_PACKET_READ_FAILED, reason.diagnosticCode)
                if (firstStall) host.recordDiagnostic(DiagnosticEventKind.VOICE_RECEIVE_STALLED, reason.diagnosticCode)
            }
        }

        /** Registration and callback mutation share one short atomic epoch boundary. */
        private fun withCurrentListener(action: () -> Unit) {
            host.sessionGeneration.withActive(epoch) {
                if (activeListener === this && reconnectRefusal == null) action()
            }
        }
    }

    private fun onSessionConnected(listener: SessionListener) {
        if (!isListenerActive(listener)) return
        host.sessionGeneration.withActive(listener.epoch) {
            if (activeListener !== listener || listener.reconnectRefusal != null) return@withActive
            listener.connected = true
            listener.establishedNetworkGeneration = monitor.confirmedNetworkGeneration()
            connectedOnce = true
            host.diagnosticsRecorder.recordConnectionSuccess()
            val channelId = host.mutableState.value.snapshot.currentChannelId
            channelRestore.endRestore()
            channelRestore.seedFromCurrentChannel(channelId)
            val restoreTarget = channelRestore.targetToRestore(channelId)
            if (restoreTarget != null) channelRestore.beginRestore()
            host.mutableState.update { current ->
                current.withStatus(ConnectionStatus(ConnectionPhase.CONNECTED)).copy(
                    switchingChannelId = restoreTarget?.channelId,
                    voiceChannelVisit = current.voiceChannelVisit + 1,
                    channelError = null,
                    restoringChannelAfterReconnect = listener.reconnecting && restoreTarget != null,
                )
            }
            desiredConfig?.let { host.onConnectionSucceeded(it, rememberEndpoint) }
            scheduleStableConnectionReset(listener)
            startConnectedWatch(listener)
            host.refreshDiagnostics()
            host.updateNotification()
            if (restoreTarget != null) {
                session?.let { moveToChannel(listener, it, restoreTarget, restoring = true) }
            } else if (host.mutableState.value.canUseChannelMicrophone) {
                host.reconcileMicrophone()
            }
            syncChatContext(listener)
        }
    }

    fun currentChannelFiles(): io.github.ts3mobile.protocol.ChannelFiles? {
        val listener = activeListener?.takeIf { it.connected } ?: return null
        val captured = session ?: return null
        val current = host.mutableState.value
        if (current.status.phase != ConnectionPhase.CONNECTED || current.switchingChannelId != null) return null
        val channelId = current.snapshot.currentChannelId ?: return null
        val files = captured.channelFiles(channelId, channelRestore.passwordForCurrentVisit(channelId)) ?: return null
        return object : io.github.ts3mobile.protocol.ChannelFiles by files {
            override fun isCurrent(): Boolean =
                isListenerActive(listener) && session === captured && files.isCurrent() &&
                    host.mutableState.value.let { latest ->
                        latest.status.phase == ConnectionPhase.CONNECTED && latest.switchingChannelId == null &&
                            latest.snapshot.currentChannelId == channelId
                    }
        }.takeIf { it.isCurrent() }
    }

    fun currentServerImages(expectedToken: String) = connectionMedia(expectedToken, Ts3SessionClient::serverImages)

    fun currentOwnAvatar(expectedToken: String) = connectionMedia(expectedToken, Ts3SessionClient::ownAvatarControl)

    private fun <Port> connectionMedia(
        expectedToken: String,
        open: (Ts3SessionClient) -> Port?,
    ): Port? {
        val listener = activeListener?.takeIf { it.connected } ?: return null
        val captured = session ?: return null

        fun currentConnection(): Boolean =
            host.mutableState.value.let { state ->
                state.status.phase == ConnectionPhase.CONNECTED && state.bookmarkConnection?.token == expectedToken
            }
        if (!currentConnection()) return null
        return open(captured)?.takeIf { isListenerActive(listener) && session === captured && currentConnection() }
    }

    fun isChatAttemptCurrent(attempt: Long): Boolean =
        activeListener?.let { it.chatAttempt == attempt && it.connected && isListenerActive(it) } == true

    fun chatImageFiles(binding: ChatBinding): io.github.ts3mobile.protocol.ChannelFiles? {
        fun matchesVisit(): Boolean =
            isChatAttemptCurrent(binding.attempt) && chat?.state?.value?.binding == binding &&
                host.mutableState.value.snapshot.currentChannelId == binding.channelId
        if (!matchesVisit()) return null
        return currentChannelFiles()?.takeIf { matchesVisit() && it.isCurrent() }
    }

    fun openChatAttachment(
        token: String,
        attempt: Long,
        attachment: io.github.ts3mobile.protocol.ChannelAttachment,
    ): io.github.ts3mobile.protocol.AttachmentDownload? {
        val listener = activeListener?.takeIf { it.connected && it.chatAttempt == attempt } ?: return null
        val captured = session ?: return null
        val channelId = attachment.channelId

        fun channelPassword(state: TeamSpeakServiceState): String =
            if (state.snapshot.currentChannelId == channelId && state.switchingChannelId == null) {
                channelRestore.passwordForCurrentVisit(channelId)
            } else {
                ""
            }
        val password = channelPassword(host.mutableState.value)

        fun isCurrent(): Boolean =
            isListenerActive(listener) && session === captured &&
                host.mutableState.value.let { state ->
                    state.status.phase == ConnectionPhase.CONNECTED && state.bookmarkConnection?.token == token &&
                        (password.isEmpty() || channelPassword(state) == password)
                }
        if (!isCurrent()) return null
        return captured.attachmentDownload(attachment, password, ::isCurrent)?.takeIf { isCurrent() }
    }

    private fun syncChatContext(listener: SessionListener) {
        if (activeListener !== listener || !listener.connected) return
        val captured = session ?: return
        val current = host.mutableState.value
        val channel = current.snapshot.currentChannelId
        val binding = ChatBinding(listener.epoch, listener.chatAttempt, channel, current.snapshot.ownClientId)
        chat?.bindWithHistory(
            binding,
            captured,
            current.switchingChannelId != null,
            current.snapshot.participants,
            listener.historyAccount,
        ) {
            // No generation lock: chat callbacks can run under the short epoch
            // boundary. Atomic listener identity rejects replacements as well.
            !closed && activeListener === listener && session === captured &&
                host.mutableState.value.let {
                    it.status.phase == ConnectionPhase.CONNECTED
                }
        }
    }

    private fun onEstablishedSessionEnded(
        listener: SessionListener,
        status: ConnectionStatus,
        transportSession: Ts3SessionClient? = null,
        canEndSession: () -> Boolean = { true },
    ) {
        val epoch = listener.epoch
        if (!isEpochActive(epoch)) return
        var claimed = false
        var shouldReconnect = false
        var recovery: Job? = null
        host.sessionGeneration.withActive(epoch) {
            if (!canEndSession()) return@withActive
            if (transportSession != null && session !== transportSession) return@withActive
            if (!listener.retire()) return@withActive
            chat?.pause(epoch, listener.chatAttempt)
            if (!status.retryable) chat?.clear(epoch)
            cancelConnectionObservers()
            host.diagnosticsRecorder.recordConnectionFailure(status.retryable)
            host.stopMicrophoneImmediately()
            shouldReconnect = status.retryable && connectedOnce
            if (shouldReconnect) recovery = reconnectEngine.reserveLoss(status, epoch, listener.establishedNetworkGeneration)
            claimed = true
        }
        if (!claimed) return
        if (shouldReconnect) {
            recovery?.start()
            host.updateNotification()
        } else {
            launchIdentityWork(epoch) { finishTerminalFailure(status, epoch) }
        }
        if (transportSession != null) host.onTransportDisconnected()
        host.onConnectionFailure(status)
        host.refreshDiagnostics()
    }

    override suspend fun suspendAudioForReconnect(epoch: Long): Boolean {
        // Loss has retired the listener. Close its transport before waiting for
        // audio ownership, so blocking socket work can unwind during that wait.
        val lost = takeOwnedSession(epoch, requireRetiredListener = true)
        if (lost != null) {
            runCatching { lost.close() }.onFailure { error ->
                System.err.println("TS3_SERVICE: failed to close lost session: ${error.sanitizedFailureTypes()}")
            }
        }
        if (!host.sessionMutex.tryLockBounded(sessionMutexTimeoutMs)) {
            if (isEpochActive(epoch)) finishSessionBusyFailure(epoch)
            return false
        }
        val failure =
            try {
                try {
                    if (!isEpochActive(epoch)) return false
                    val releaseFailure = host.releaseCapture()
                    if (releaseFailure == null && isEpochActive(epoch)) runInterruptible { host.stopPlayback() }
                    releaseFailure
                } finally {
                    host.sessionMutex.unlock()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                finishTerminalFailure(ConnectionStatus(ConnectionPhase.ERROR, host.conciseMessage(error)), epoch)
                return false
            }
        if (failure != null) finishTerminalFailure(ConnectionStatus(ConnectionPhase.ERROR), epoch, failure)
        return failure == null && isEpochActive(epoch)
    }

    private fun cancelConnectionObservers() {
        stableConnectionJob?.cancel()
        connectedWatchJob?.cancel()
        livenessJob?.cancel()
        networkLossJob?.cancel()
    }

    private fun onConnectionRefused(
        listener: SessionListener,
        status: ConnectionStatus,
    ) {
        val epoch = listener.epoch
        if (!isEpochActive(epoch) || !listener.retire()) return
        refusedEpoch = epoch
        chat?.clear(epoch)
        reconnectEngine.cancel()
        val terminal = status.copy(phase = ConnectionPhase.ERROR, retryable = false)
        host.sessionGeneration.withActive(epoch) {
            host.mutableState.update { current ->
                current.withStatus(terminal, UserMessage.ConnectionLimitWait)
                    .copy(snapshot = SessionSnapshot.Empty, isTransmitting = false)
            }
            host.diagnosticsRecorder.recordConnectionFailure(false)
            host.onConnectionFailure(terminal)
        }
        launchIdentityWork(epoch) {
            stopRefusedAttempt(epoch)
            finishTerminalFailure(terminal, epoch)
        }
    }

    /**
     * The app message for a failed attempt. A clone refusal keeps its own wording
     * whether it happened on the first connect or during network recovery; every
     * other reconnect failure keeps the existing generic text.
     */
    private fun failureMessageFor(
        status: ConnectionStatus,
        reconnecting: Boolean,
    ): UserMessage? =
        when {
            status.category == ConnectionFailureCategory.CLONES_LIMIT -> UserMessage.ConnectionLimitWait
            status.category == ConnectionFailureCategory.BANNED -> null
            status.category == ConnectionFailureCategory.INSUFFICIENT_IDENTITY_SECURITY_LEVEL -> null
            reconnecting -> UserMessage.ReconnectFailed(status.detail?.takeIf(String::isNotBlank))
            else -> null
        }

    override suspend fun finishTerminalFailure(
        status: ConnectionStatus,
        epoch: Long,
        message: UserMessage?,
    ) = finishTerminalFailure(status, epoch, captureFailure = null, statusMessage = message)

    private suspend fun finishTerminalFailure(
        status: ConnectionStatus,
        epoch: Long,
        captureFailure: UserMessage.MicrophoneFailed?,
        statusMessage: UserMessage? = null,
    ) {
        if (!isEpochActive(epoch)) return
        if (!host.sessionMutex.tryLockBounded(TERMINAL_CLEANUP_MUTEX_TIMEOUT_MS)) {
            val updated =
                host.sessionGeneration.withActive(epoch) {
                    if (!isEpochActive(epoch)) return@withActive
                    chat?.clear(epoch)
                    activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                    cancelConnectionObservers()
                    runCatching { host.stopMicrophoneImmediately() }
                    deferredAudioCleanupPending = true
                    host.mutableState.update { current ->
                        val message = captureFailure ?: statusMessage ?: failureMessageFor(status, reconnecting = false)
                        current.withStatus(status.copy(retryable = false), message).copy(
                            snapshot = SessionSnapshot.Empty,
                            isTransmitting = false,
                            switchingChannelId = null,
                            microphoneError = captureFailure ?: current.microphoneError,
                        )
                    }
                }
            if (!updated) return
            val staleSession = takeOwnedSession(epoch)
            runCatching { staleSession?.close() }
            host.refreshDiagnostics()
            host.finishTerminalOnMainThread(epoch)
            synchronized(exitLock) {
                if (host.sessionGeneration.isActive(epoch)) {
                    identityMaterial = null
                    identityLease?.retire()
                }
            }
            if (!closed) scheduleDeferredSessionAudioReclamation(epoch)
            return
        }
        try {
            if (!isEpochActive(epoch)) return
            val ownsCleanup =
                host.sessionGeneration.withActive(epoch) {
                    chat?.clear(epoch)
                    activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                    cancelConnectionObservers()
                }
            if (!ownsCleanup) return
            val staleSession = takeOwnedSession(epoch)
            runCatching { staleSession?.close() }
            // Publish the terminal phase before releasing capture so a late PTT/mode request
            // cannot see CONNECTED after stopSerialized releases its microphone mutex.
            val terminalMessage = captureFailure ?: statusMessage ?: failureMessageFor(status, reconnecting = false)
            val initialUpdated =
                host.sessionGeneration.withActive(epoch) {
                    host.mutableState.update { current ->
                        current.withStatus(status.copy(retryable = false), terminalMessage).copy(
                            snapshot = SessionSnapshot.Empty,
                            isTransmitting = false,
                            switchingChannelId = null,
                            microphoneError = captureFailure ?: current.microphoneError,
                        )
                    }
                }
            if (!initialUpdated) return
            // New attempts acquire this same mutex before starting shared audio.
            val releaseFailure = captureFailure ?: host.releaseCapture()
            try {
                reclaimAudioResourcesLocked()
                deferredAudioCleanupPending = false
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                deferredAudioCleanupPending = true
            }
            if (releaseFailure != null) {
                host.sessionGeneration.withActive(epoch) {
                    host.mutableState.update { current -> current.copy(microphoneError = releaseFailure) }
                }
            }
            host.refreshDiagnostics()
            host.finishTerminalOnMainThread(epoch)
            synchronized(exitLock) {
                if (host.sessionGeneration.isActive(epoch)) {
                    identityMaterial = null
                    identityLease?.retire()
                }
            }
        } finally {
            host.sessionMutex.unlock()
        }
    }

    private fun finishSessionBusyFailure(epoch: Long) {
        finishWithoutMutexOrReclaim(
            epoch = epoch,
            status = ConnectionStatus(ConnectionPhase.ERROR, retryable = false),
            message = UserMessage.PreviousSessionBusy,
            scheduleDeferredCleanup = true,
        )
    }

    private fun finishReclaimFailure(
        epoch: Long,
        failure: Throwable,
    ) {
        finishWithoutMutexOrReclaim(
            epoch = epoch,
            status = ConnectionStatus(ConnectionPhase.ERROR, host.conciseMessage(failure), retryable = false),
            message = null,
            scheduleDeferredCleanup = false,
        )
    }

    private fun finishWithoutMutexOrReclaim(
        epoch: Long,
        status: ConnectionStatus,
        message: UserMessage?,
        scheduleDeferredCleanup: Boolean,
    ) {
        if (!isEpochActive(epoch)) return
        val updated =
            host.sessionGeneration.withActive(epoch) {
                if (scheduleDeferredCleanup) {
                    deferredAudioCleanupPending = true
                    runCatching { host.stopMicrophoneImmediately() }
                }
                chat?.clear(epoch)
                activeListener?.takeIf { it.epoch == epoch }?.let { it.retire() }
                cancelConnectionObservers()
                host.mutableState.update { current ->
                    current.withStatus(status, message).copy(
                        snapshot = SessionSnapshot.Empty,
                        isTransmitting = false,
                        switchingChannelId = null,
                    )
                }
                host.diagnosticsRecorder.recordConnectionFailure(false)
            }
        if (!updated) return
        host.onConnectionFailure(status)
        val staleSession = takeOwnedSession(epoch)
        runCatching { staleSession?.close() }
        host.refreshDiagnostics()
        host.finishTerminalOnMainThread(epoch)
        synchronized(exitLock) {
            if (host.sessionGeneration.isActive(epoch)) {
                identityMaterial = null
                identityLease?.retire()
            }
        }
        if (scheduleDeferredCleanup && deferredAudioCleanupPending && !closed) {
            scheduleDeferredSessionAudioReclamation(epoch)
        }
    }

    private fun takeOwnedSession(
        epoch: Long,
        requireRetiredListener: Boolean = false,
    ): Ts3SessionClient? =
        synchronized(exitLock) {
            if (sessionEpoch == epoch && host.sessionGeneration.isActive(epoch) && (!requireRetiredListener || activeListener == null)) {
                sessionEpoch = null
                session.also { session = null }
            } else {
                null
            }
        }

    private suspend fun reclaimAudioResourcesLocked() {
        runInterruptible {
            host.stopPlayback()
            host.clearPlaybackMuted()
            if (!closed) host.stopAudioRouting()
        }
    }

    private fun scheduleDeferredSessionAudioReclamation(epoch: Long) {
        host.serviceScope.launch {
            host.sessionMutex.withLock {
                if (closed || !deferredAudioCleanupPending || !host.sessionGeneration.isActive(epoch)) return@withLock
                val captureFailed =
                    try {
                        host.releaseCapture() != null
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        true
                    }
                val playbackFailed =
                    try {
                        reclaimAudioResourcesLocked()
                        false
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        true
                    }
                if (!captureFailed && !playbackFailed) {
                    deferredAudioCleanupPending = false
                }
            }
        }
    }

    private fun launchIdentityWork(
        epoch: Long,
        onPrepared: (Job) -> Unit = {},
        block: suspend CoroutineScope.() -> Unit,
    ): Job? {
        val lease = identityLease ?: return null
        if (!isEpochActive(epoch)) return null
        // prepare refuses retired owners atomically. Avoid exitLock here: listener callbacks
        // may already hold the generation boundary, whose lock precedes lease ownership.
        return lease.prepare(host.serviceScope, block)?.also { job ->
            onPrepared(job)
            job.start()
        }
    }

    private fun scheduleStableConnectionReset(listener: SessionListener) {
        stableConnectionJob?.cancel()
        stableConnectionJob =
            launchIdentityWork(listener.epoch) {
                delay(STABLE_CONNECTION_MS)
                if (isListenerActive(listener) && listener.connected) {
                    reconnectEngine.resetAttemptCount()
                }
            }
    }

    private fun startConnectedWatch(listener: SessionListener) {
        val watchedSession = session ?: return
        val binding = MonitoredSession(listener.epoch, watchedSession, listener)
        connectedWatchJob?.cancel()
        connectedWatchJob =
            launchIdentityWork(listener.epoch) {
                monitor.watch(binding, ::isMonitoredSessionActive) { observation ->
                    if (isMonitoredSessionActive(observation.binding)) {
                        when (observation) {
                            is ConnectionWatchObservation.ExecutionGap -> host.onWatchExecutionGap(observation.seconds)
                            is ConnectionWatchObservation.Tick -> host.refreshDiagnosticsOnTick()
                            is ConnectionWatchObservation.TransportClosed ->
                                onEstablishedSessionEnded(
                                    listener,
                                    ConnectionStatus(
                                        ConnectionPhase.ERROR,
                                        ConnectionLivenessPolicy.TRANSPORT_LOST_DETAIL,
                                        retryable = true,
                                    ),
                                    transportSession = observation.binding.session,
                                )
                        }
                    }
                }
            }
    }

    private fun isMonitoredSessionActive(binding: MonitoredSession): Boolean {
        val listener = activeListener ?: return false
        return listener === binding.listener && listener.epoch == binding.epoch &&
            session === binding.session && isListenerActive(listener)
    }

    private fun moveToChannel(
        listener: SessionListener,
        captured: Ts3SessionClient,
        target: ChannelRestoreTarget,
        restoring: Boolean,
    ) {
        launchIdentityWork(listener.epoch, onPrepared = listener::trackChannelMove) {
            val failure =
                try {
                    host.sessionMutex.withLock {
                        if (!isListenerActive(listener) || session !== captured) return@launchIdentityWork
                        if (host.mutableState.value.status.phase != ConnectionPhase.CONNECTED) throw NotConnectedException()
                        runInterruptible {
                            captured.joinChannelIfCurrent(target.channelId, target.password) {
                                isListenerActive(listener) && session === captured
                            }
                        }
                    }
                    host.mutableState.awaitOwnChannel(target.channelId)
                    null
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    error
                }
            withChannelSession(listener, captured) {
                if (restoring) channelRestore.endRestore()
                val arrived = host.mutableState.value.snapshot.currentChannelId == target.channelId
                if (arrived && (failure == null || failure is ChannelMoveUnconfirmedException)) {
                    channelRestore.rememberManualJoin(target.channelId, target.password)
                    host.mutableState.update {
                        it.copy(switchingChannelId = null, channelError = null, restoringChannelAfterReconnect = false)
                    }
                    if (host.mutableState.value.canUseChannelMicrophone) host.reconcileMicrophone()
                } else {
                    finishChannelMoveFailure(failure ?: ChannelMoveUnconfirmedException(), target, restoring)
                }
                syncChatContext(listener)
                host.updateNotification()
            }
        }
    }

    private fun finishChannelMoveFailure(
        error: Throwable,
        target: ChannelRestoreTarget,
        restoring: Boolean,
    ) {
        val observed = host.mutableState.value.snapshot.currentChannelId
        if (error is ChannelMoveUnconfirmedException) {
            if (observed == target.channelId) {
                channelRestore.rememberManualJoin(target.channelId, target.password)
            } else {
                if (target.password.isNotEmpty()) channelRestore.rememberUnconfirmedTarget(target)
                channelRestore.useObservedChannel(observed)
            }
        }
        val message = channelMoveMessage(error, target.channelId, observed, restoring) { host.conciseMessage(error) }
        if (message != null) {
            host.diagnosticsRecorder.recordChannelJoinFailure()
            host.refreshDiagnostics()
        }
        host.mutableState.update {
            it.copy(
                switchingChannelId = null,
                channelError = message,
                restoringChannelAfterReconnect = false,
                microphonePausedForChannel = it.microphoneMode.requiresContinuousCapture,
                microphonePausedByServerMove = false,
            )
        }
    }

    private fun withChannelSession(
        listener: SessionListener,
        captured: Ts3SessionClient,
        action: () -> Unit,
    ) {
        host.sessionGeneration.withActive(listener.epoch) {
            if (activeListener === listener && session === captured) action()
        }
    }

    private fun isListenerActive(listener: SessionListener): Boolean =
        activeListener === listener && isEpochActive(listener.epoch) && refusedEpoch != listener.epoch

    override fun isEpochActive(epoch: Long): Boolean = host.sessionGeneration.isActive(epoch) && identityLease?.isActive == true

    private companion object {
        const val STABLE_CONNECTION_MS = 30_000L

        /** Total budget for one exit: capture stop, mutex wait, protocol exit and release. */
        const val EXIT_BUDGET_MS = 2_000L

        /** Bounded wait for the shared session mutex when starting or recovering a session. */
        const val SESSION_MUTEX_TIMEOUT_MS = 2_000L

        /** Short wait before degrading terminal audio cleanup onto a background reclamation task. */
        const val TERMINAL_CLEANUP_MUTEX_TIMEOUT_MS = 500L

        val interruptibleConnectionPhases =
            setOf(
                ConnectionPhase.CONNECTING,
                ConnectionPhase.RECONNECTING,
            )
    }
}

/** Outcome of one connection attempt, consumed by the coordinator and the reconnect engine. */
internal sealed interface AttemptResult {
    data object Success : AttemptResult

    data object Stale : AttemptResult

    data class Failed(
        val status: ConnectionStatus,
        val retryable: Boolean,
        val message: UserMessage? = null,
    ) : AttemptResult
}
