package io.github.ts3mobile.audio.opus

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Looper
import android.os.Process
import io.github.ts3mobile.protocol.VoiceFrame
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class OpusAudioPlayer internal constructor(
    context: Context,
    private val reference: PlaybackReferenceSink?,
    private val onRouteChanged: () -> Unit = {},
    private val onStatusChanged: (PlaybackStatus) -> Unit = {},
    private val outputFactory: (() -> PlaybackOutput)? = null,
    private val onUnsafeRoute: () -> Unit = {},
    private val prepareOutputRoute: () -> Unit = {},
) : AutoCloseable {
    constructor(context: Context) : this(context, null)
    constructor(context: Context, onRouteChanged: () -> Unit) : this(context, null, onRouteChanged)
    constructor(context: Context, onRouteChanged: () -> Unit, onStatusChanged: (PlaybackStatus) -> Unit) :
        this(context, null, onRouteChanged, onStatusChanged)
    constructor(context: Context, onRouteChanged: () -> Unit, onStatusChanged: (PlaybackStatus) -> Unit, onUnsafeRoute: () -> Unit) :
        this(context, null, onRouteChanged, onStatusChanged, onUnsafeRoute = onUnsafeRoute)
    constructor(
        context: Context,
        onRouteChanged: () -> Unit,
        onStatusChanged: (PlaybackStatus) -> Unit,
        onUnsafeRoute: () -> Unit,
        prepareOutputRoute: () -> Unit,
    ) : this(context, null, onRouteChanged, onStatusChanged, onUnsafeRoute = onUnsafeRoute, prepareOutputRoute = prepareOutputRoute)

    private val routeGuard = BluetoothPlaybackGuard()
    private val inputQueue = VoiceReceiveQueue(bluetoothExpected = routeGuard::expectsBluetooth)
    private val receiveDiagnostics = PlaybackDiagnostics(inputQueue.budget.stats)
    private val participantGains = ConcurrentHashMap<Int, Float>()

    @Volatile private var prioritySpeakers = IntArray(0)

    @Volatile private var priorityDuckingEnabled = true
    private val userMuted = AtomicBoolean(false)
    private val standardBluetoothExperiment = context.resources.getBoolean(R.bool.bluetooth_standard_output_experiment)
    private val dynamicSpeechPlayoutExperiment = context.resources.getBoolean(R.bool.dynamic_speech_playout_experiment)

    @Volatile private var routeSwitching = false
    private var routingSafetyMuted = false
    private val lifecycleLock = Any()
    private var closed = false
    private val admission = PlaybackAdmission()

    @Volatile var status = PlaybackStatus.STOPPED
        private set

    @Volatile private var control: PlaybackControl? = null
    val isReleased: Boolean get() = control == null

    fun hasProtectedBluetoothOutput(): Boolean = control?.session?.output != null && routeGuard.expectsBluetooth()

    fun hasProtectedOutput(): Boolean = control != null && routeGuard.expectsProtectedOutput()

    fun protectedOutput(): Pair<AudioRouteKind, Int>? =
        routeGuard.protectedOutput()?.let { it.kind to it.id }

    @Volatile private var preferredDevice: AudioDeviceInfo? = null
    private var selectedRouteId = SYSTEM_AUDIO_ROUTE_ID

    @Volatile private var worker: Thread? = null

    fun start() = start(ReceiveDelayProfile.BALANCED)

    fun start(profile: ReceiveDelayProfile) = start(profile, comparison = null)

    fun start(
        profile: ReceiveDelayProfile,
        comparison: PlaybackComparison?,
    ) {
        synchronized(lifecycleLock) {
            if (closed) return
            if (control?.running?.get() == true) return
            check(worker?.isAlive != true) { "Previous playback worker has not stopped" }
            check(control?.session?.retired != false) { "Previous playback output has not been released" }
            admission.invalidateAll()
            inputQueue.clear()
            receiveDiagnostics.begin(profile)
            comparison?.let { inputQueue.budget.stats.observer?.onEvent(AudioDiagnosticEventKind.PLAYBACK_COMPARISON, it.diagnosticCode) }
            val active = PlaybackControl(profile, comparison)
            control = active
            publishStatus(PlaybackStatus.BUFFERING)
            if (!active.running.get()) return
            worker = Thread({ playbackLoop(active) }, "ts3-opus-playback").apply { start() }
        }
    }

    fun setReceiveDelayProfile(profile: ReceiveDelayProfile) {
        val outputToMute =
            synchronized(lifecycleLock) {
                val active = control ?: return
                if (!active.running.get() || active.requestedProfile == profile) return
                admission.invalidateAll()
                active.requestedProfile = profile
                active.invalidate(profile)
            }
        outputToMute?.muteImmediately()
    }

    /** One diagnostics collector owns interval peaks; no payload or device identifier is exposed. */
    fun takeReceiveDiagnostics(): AudioReceiveDiagnostics {
        control?.session?.output?.pollDiagnostics()
        return receiveDiagnostics.take(true)
    }

    fun setDiagnosticsObserver(observer: AudioDiagnosticsObserver?) {
        inputQueue.budget.stats.observer = observer
    }

    fun setOutputDeviceObserver(observer: ((ActualAudioDevice?) -> Unit)?) = inputQueue.budget.stats.setOutputDeviceObserver(observer)

    fun submit(frame: VoiceFrame) {
        if (frame.encodedData.isEmpty()) return
        inputQueue.budget.stats.count(AudioReceiveCounter.SUBMITTED)
        val expectedControl = control ?: return
        if (!expectedControl.running.get() || userMuted.get() || routeSwitching) return
        admission.withTicket(frame.clientId) { ticket ->
            val queued = inputQueue.prepare(QueuedFrame(frame, System.nanoTime())) ?: return@withTicket
            synchronized(lifecycleLock) {
                val active = control ?: return@synchronized
                if (active !== expectedControl || !admission.accepts(ticket)) return@synchronized
                if (!active.running.get() || userMuted.get() || routeSwitching || status == PlaybackStatus.FAILED) return@synchronized
                if ((participantGains[frame.clientId] ?: 1f) <= 0f) return@synchronized
                if (inputQueue.offer(queued, System.nanoTime())) active.wake.signal()
            }
        }
    }

    fun setMuted(muted: Boolean) {
        val outputToMute =
            synchronized(lifecycleLock) {
                userMuted.set(muted)
                admission.invalidateAll()
                control?.invalidate()
            }
        outputToMute?.muteImmediately()
    }

    fun replacePrioritySpeakers(clientIds: Set<Int>) {
        replacePrioritySpeakers(clientIds.toIntArray())
    }

    fun replacePrioritySpeakers(clientIds: IntArray) {
        prioritySpeakers = clientIds.copyOf()
    }

    fun setPrioritySpeakerDuckingEnabled(enabled: Boolean) {
        priorityDuckingEnabled = enabled
    }

    fun replaceParticipantGains(gains: Map<Int, Float>) {
        val normalized = gains.mapValues { (_, gain) -> gain.coerceIn(0f, 2f) }.filterValues { it != 1f }
        synchronized(lifecycleLock) {
            if (participantGains == normalized) return
            val previous = participantGains.toMap()
            participantGains.clear()
            participantGains.putAll(normalized)
            val affected =
                (previous.keys + normalized.keys).filterTo(mutableSetOf()) { clientId ->
                    ((previous[clientId] ?: 1f) <= 0f) != ((normalized[clientId] ?: 1f) <= 0f)
                }
            if (affected.isNotEmpty()) {
                inputQueue.budget.stats.count(AudioReceiveCounter.PARTICIPANT_INVALIDATIONS)
                admission.invalidateParticipants(affected)
                affected.forEach(inputQueue::removeClient)
                control?.let { active ->
                    active.invalidation.invalidateParticipants(affected)
                    active.wake.signal()
                }
            }
        }
    }

    fun setPreferredDevice(device: AudioDeviceInfo?) = setPreferredDevice(device, SYSTEM_AUDIO_ROUTE_ID)

    fun beginBluetoothCallRecovery() {
        if (routeGuard.expectsBluetoothCall()) routeGuard.beginBluetoothAttempt()
    }

    fun setPreferredDevice(
        device: AudioDeviceInfo?,
        routeId: Int,
    ) = updateRouting(AudioRoutingState(selectedRouteId = routeId), device)

    fun updateRouting(
        routing: AudioRoutingState,
        device: AudioDeviceInfo?,
    ) {
        val outputToMute =
            synchronized(lifecycleLock) {
                val deviceKind = device?.let { AudioRouteDevices.routeKindForDeviceType(it.type) }
                val selectedKind =
                    routing.selectedRoute.kind.takeUnless { it == AudioRouteKind.SYSTEM }
                        ?: deviceKind
                        ?: AudioRouteKind.SYSTEM
                val requireBluetooth =
                    routing.selectedRoute.kind == AudioRouteKind.BLUETOOTH || deviceKind == AudioRouteKind.BLUETOOTH
                val guardRevisionBefore = routeGuard.revision()
                val guardChanged =
                    routeGuard.select(
                        routing.selectedRouteId,
                        requireBluetooth,
                        routing.selectedRoute.bluetoothCall,
                        selectedKind,
                    )
                if (routingSafetyMuted && !routing.safetyMuted) routeGuard.acknowledgeSafetyMute()
                val guardRevisionChanged = routeGuard.revision() != guardRevisionBefore
                routingSafetyMuted = routing.safetyMuted
                if (requireBluetooth && routing.switching && !routeSwitching) routeGuard.beginBluetoothAttempt()
                if (preferredDevice?.id == device?.id && selectedRouteId == routing.selectedRouteId &&
                    !guardChanged && !guardRevisionChanged && routeSwitching == routing.switching
                ) {
                    return
                }
                preferredDevice = device
                selectedRouteId = routing.selectedRouteId
                routeSwitching = routing.switching
                admission.invalidateAll()
                control?.invalidate()
            }
        outputToMute?.muteImmediately()
    }

    fun stop() = stop(terminal = false)

    private fun stop(terminal: Boolean) {
        val activeWorker =
            synchronized(lifecycleLock) {
                if (terminal) closed = true
                val active = control ?: return
                admission.invalidateAll()
                active.running.set(false)
                if (worker?.isAlive != true && !active.session.retired) {
                    worker = Thread({ retire(active) }, "ts3-playback-retire").apply { start() }
                }
                worker
            }
        activeWorker?.interrupt()
        if (activeWorker !== Thread.currentThread() && Looper.myLooper() != Looper.getMainLooper()) {
            try {
                activeWorker?.join(STOP_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (activeWorker?.isAlive == true) {
                publishStatus(PlaybackStatus.FAILED)
                System.err.println("TS3_AUDIO: playback worker stop timed out; restart is blocked")
            }
        }
    }

    override fun close() = stop(terminal = true)

    /** Seals the player and notifies the route owner once the previous output has been released. */
    fun closeAfterRelease(onReleased: () -> Unit) {
        val active =
            synchronized(lifecycleLock) {
                closed = true
                control?.also {
                    check(it.onReleased == null) { "Playback release is already being observed" }
                    it.onReleased = onReleased
                }
            }
        if (active == null) onReleased() else stop(terminal = true)
    }

    private fun onOutputRouteChanged(output: AndroidPlaybackOutput) {
        val outputToMute =
            synchronized(lifecycleLock) {
                val active = control ?: return
                if (active.session.output !== output || !active.running.get()) return
                inputQueue.budget.stats.count(AudioReceiveCounter.ROUTE_CALLBACKS)
                admission.invalidateAll()
                active.invalidate()
            }
        outputToMute?.muteImmediately()
        onRouteChanged()
    }

    private fun onUnsafeOutputRoute(output: AndroidPlaybackOutput) {
        val outputToMute =
            synchronized(lifecycleLock) {
                val active = control ?: return
                if (active.session.output !== output || !active.running.get()) return
                userMuted.set(true)
                admission.invalidateAll()
                active.invalidate()
            }
        outputToMute?.muteImmediately()
        onUnsafeRoute()
    }

    private fun playbackLoop(active: PlaybackControl) {
        var failed = false
        try {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            } catch (error: SecurityException) {
                System.err.println("TS3_AUDIO: playback priority unavailable: ${error.sanitizedFailureTypes()}")
            }
            System.err.println("TS3_AUDIO: playback codec=${NativeOpusInfo.version}")
            runPlaybackTicks(
                active.wake,
                inputQueue.budget.stats,
                running = active.running::get,
                idle = {
                    active.invalidation.permitsWrite(active.writingRevision) &&
                        (userMuted.get() || routeSwitching || active.session.isIdleForWait)
                },
            ) { now ->
                active.invalidation.take()?.let { command ->
                    if (command.global) {
                        active.session.invalidateOutput(now, command.profile)
                    } else {
                        active.session.invalidateParticipants(command.clients, now)
                    }
                    active.writingRevision = command.revision
                }
                if (active.running.get() && !userMuted.get() && !routeSwitching) active.session.tick(System.nanoTime())
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Throwable) {
            if (active.running.get()) {
                failed = true
                publishStatus(PlaybackStatus.FAILED)
                System.err.println("TS3_AUDIO: playback stopped: ${error.sanitizedFailureTypes()}")
            }
        } finally {
            retire(active, failed)
        }
    }

    private inner class PlaybackControl(initialProfile: ReceiveDelayProfile, comparison: PlaybackComparison?) {
        val running = AtomicBoolean(true)
        val invalidation = PlaybackInvalidation()
        val wake = PlaybackWakeSignal()
        var onReleased: (() -> Unit)? = null
        private val useStandardBluetooth = comparison?.let { it == PlaybackComparison.STANDARD_BLUETOOTH } ?: standardBluetoothExperiment
        var writingRevision = 0L
        var requestedProfile = initialProfile

        fun invalidate(profile: ReceiveDelayProfile? = null): PlaybackOutput? {
            val previousOutput = session.output
            inputQueue.budget.stats.count(AudioReceiveCounter.GLOBAL_INVALIDATIONS)
            invalidation.invalidateAll(profile) { inputQueue.clear() }
            wake.signal()
            return previousOutput
        }

        val session =
            PlaybackSession(
                inputQueue,
                PlaybackStreams(
                    inputQueue,
                    mutableSetOf(),
                    participantGains,
                    comparison?.receivePolicy(initialProfile)
                        ?: ReceivePolicy(delayProfile = initialProfile, dynamicSpeechPlayout = dynamicSpeechPlayoutExperiment),
                    prioritySpeakersProvider = { prioritySpeakers },
                    isPriorityDuckingEnabled = { priorityDuckingEnabled },
                ),
                {
                    outputFactory?.invoke()
                        ?: AndroidPlaybackOutput(
                            preferredDevice, ::onOutputRouteChanged, routeGuard, ::onUnsafeOutputRoute, inputQueue.budget.stats,
                            standardBluetoothExperiment = useStandardBluetooth,
                        )
                },
                reference = reference,
                onStatus = ::publishStatus,
                canWrite = { running.get() && !userMuted.get() && !routeSwitching && invalidation.permitsWrite(writingRevision) },
                prepareOutputRoute = prepareOutputRoute,
                prefillOutput = comparison == PlaybackComparison.PREFILL_20,
                clockNanos = System::nanoTime,
            )
    }

    private fun retire(
        active: PlaybackControl,
        failed: Boolean = false,
    ) {
        active.running.set(false)
        try {
            active.session.close()
            if (!active.session.retired && synchronized(lifecycleLock) { active.onReleased != null }) active.session.close()
        } finally {
            try {
                receiveDiagnostics.end()
            } finally {
                val onReleased =
                    synchronized(lifecycleLock) {
                        if (control === active && failed) publishStatus(PlaybackStatus.FAILED)
                        if (worker === Thread.currentThread()) worker = null
                        if (control !== active || !active.session.retired) {
                            null
                        } else {
                            control = null
                            active.onReleased
                        }
                    }
                onReleased?.invoke()
            }
        }
    }

    private fun publishStatus(updated: PlaybackStatus) {
        if (status == updated) return
        status = updated
        onStatusChanged(updated)
    }

    private companion object {
        const val STOP_JOIN_TIMEOUT_MS = 1_000L
    }
}
