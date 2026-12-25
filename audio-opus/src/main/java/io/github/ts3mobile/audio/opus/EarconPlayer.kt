package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import java.util.concurrent.TimeUnit

enum class EarconPriority {
    NORMAL,
    REALTIME,
}

/** Owns a short-lived or warm-reused cue track and invalidates queued PCM when route, mute, or cue policy changes. */
class EarconPlayer internal constructor(
    private val onUnsafeRoute: () -> Unit,
    private val outputFactory: (AudioDeviceInfo?, Boolean) -> EarconOutput,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val idleKeepAliveMs: Long = 0L,
) : AutoCloseable {
    constructor(onUnsafeRoute: () -> Unit = {}) :
        this(onUnsafeRoute, ::AndroidEarconOutput, idleKeepAliveMs = IDLE_KEEP_ALIVE_MS)

    private val lock = Object()
    private val pendingNormal = ArrayDeque<QueuedClip>(MAX_NORMAL_QUEUE)
    private var pendingRealtime: QueuedClip? = null
    private var generation = 0L
    private var closed = false
    private var muted = false
    private var route = Route()
    private var active: GuardedOutput? = null
    private var activeClip: QueuedClip? = null
    private var activeGeneration = 0L
    private var routeConfirmed = false
    private var confirmedBluetooth = false
    private var audible = false
    private var bluetoothKeepWarm = false
    private var keepWarmDisabledAtMs = Long.MIN_VALUE
    private var warmUpBlockedRevision = -1L
    private val silence = ShortArray(WARM_IDLE_CUSHION_SAMPLES)
    private val samples = mutableMapOf<String, ShortArray>()

    private val worker =
        Thread(::runLoop, "ts3-earcon").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }

    private data class Route(
        val id: Int = SYSTEM_AUDIO_ROUTE_ID,
        val preferred: AudioDeviceInfo? = null,
        val kind: AudioRouteKind = AudioRouteKind.SYSTEM,
        val bluetoothCall: Boolean = false,
        val availableBluetooth: Boolean = false,
        val blocked: Boolean = true,
    ) {
        val bluetooth get() = kind == AudioRouteKind.BLUETOOTH
        val expectsBluetooth get() = bluetooth || (id == SYSTEM_AUDIO_ROUTE_ID && availableBluetooth)
    }

    private data class QueuedClip(
        val cacheKey: String,
        val pcmProvider: () -> ShortArray,
        val requested: Route,
        val routeRevision: Long,
        val priority: EarconPriority,
        val enqueuedAtMs: Long,
        val shouldPlay: () -> Boolean,
    )

    private class WarmOutput(
        val output: GuardedOutput,
        val route: Route,
        val routeRevision: Long,
        val gen: Long,
        var totalWritten: Long,
        var idleSinceMs: Long,
        var lastRouteCheckNanos: Long = 0L,
    )

    private sealed interface WorkerAction {
        data object Exit : WorkerAction

        data class Play(val clip: QueuedClip) : WorkerAction

        data class ProactiveWarm(val route: Route, val routeRevision: Long) : WorkerAction

        data object MaintainWarm : WorkerAction

        data object ReleaseWarm : WorkerAction
    }

    private enum class StreamResult { COMPLETED, SKIPPED_CLIP, ABORT_TRACK }

    /** Serializes direct AudioTrack operations without holding [lock] during Binder IPC. */
    private class GuardedOutput(val output: EarconOutput) {
        private val outputLock = Any()
        private var released = false

        inline fun <T> withOutput(
            fallback: T,
            block: (EarconOutput) -> T,
        ): T = synchronized(outputLock) { if (released) fallback else block(output) }

        fun release() {
            synchronized(outputLock) {
                if (released) return
                released = true
                try {
                    try {
                        output.setVolume(0f)
                    } finally {
                        output.stopAndRelease()
                    }
                } catch (error: RuntimeException) {
                    System.err.println("TS3_AUDIO: earcon release failed: ${error.sanitizedFailureTypes()}")
                }
            }
        }
    }

    fun updateRouting(
        routing: AudioRoutingState,
        preferredDevice: AudioDeviceInfo?,
    ) {
        val toRelease =
            synchronized(lock) {
                val next =
                    Route(
                        id = routing.selectedRouteId,
                        preferred = preferredDevice,
                        kind = routing.selectedRoute.kind,
                        bluetoothCall = routing.selectedRoute.bluetoothCall,
                        availableBluetooth =
                            routing.routes.any { it.kind == AudioRouteKind.BLUETOOTH && !it.bluetoothCall },
                        blocked = routing.switching || routing.safetyMuted,
                    )
                val cancelled =
                    if (next.id != route.id || next.preferred?.id != route.preferred?.id ||
                        next.kind != route.kind || next.bluetoothCall != route.bluetoothCall ||
                        next.expectsBluetooth != route.expectsBluetooth || next.blocked != route.blocked
                    ) {
                        cancelLocked()
                    } else {
                        null
                    }
                route = next
                lock.notifyAll()
                cancelled
            }
        toRelease?.release()
    }

    fun setPlaybackMuted(value: Boolean) {
        val toRelease =
            synchronized(lock) {
                muted = value
                val cancelled = if (value) cancelLocked() else null
                lock.notifyAll()
                cancelled
            }
        toRelease?.release()
    }

    /** Keeps a silent Bluetooth media track warm while the app is foregrounded and connected. */
    fun setBluetoothKeepWarm(enabled: Boolean) {
        synchronized(lock) {
            if (bluetoothKeepWarm == enabled) return
            bluetoothKeepWarm = enabled
            if (enabled) {
                warmUpBlockedRevision = -1L
            } else {
                keepWarmDisabledAtMs = clockMs()
            }
            lock.notifyAll()
        }
    }

    fun hasProtectedOutput(): Boolean =
        synchronized(lock) {
            active != null && (route.expectsBluetooth || confirmedBluetooth)
        }

    fun play(
        tone: EarconTone,
        priority: EarconPriority = EarconPriority.NORMAL,
    ) = play(tone.name, priority = priority) { EarconSynthesizer.synthesize(tone) }

    fun play(
        cacheKey: String,
        priority: EarconPriority = EarconPriority.NORMAL,
        shouldPlay: () -> Boolean = { true },
        pcmProvider: () -> ShortArray,
    ) {
        val preempted =
            synchronized(lock) {
                if (closed || muted || route.blocked || (route.bluetooth && !route.bluetoothCall && route.preferred == null)) {
                    return
                }
                val clip =
                    QueuedClip(
                        cacheKey = cacheKey,
                        pcmProvider = pcmProvider,
                        requested = route,
                        routeRevision = generation,
                        priority = priority,
                        enqueuedAtMs = clockMs(),
                        shouldPlay = shouldPlay,
                    )
                var toRelease: GuardedOutput? = null
                if (priority == EarconPriority.REALTIME) {
                    // Replace any older waiting click, preempt in-flight normal voice, or abort an unstarted click probe.
                    // Preserve an already-idle warm track (activeClip == null) for instant reuse.
                    pendingRealtime = clip
                    if (activeClip?.priority == EarconPriority.NORMAL || (activeClip != null && !audible)) {
                        activeGeneration++
                        toRelease = detachLocked()
                    }
                } else {
                    while (pendingNormal.size >= MAX_NORMAL_QUEUE) pendingNormal.removeFirst()
                    pendingNormal.addLast(clip)
                }
                lock.notifyAll()
                toRelease
            }
        preempted?.release()
    }

    /** Re-evaluates live predicates for queued and active clips without holding [lock] during callbacks. */
    fun cancelIfDisallowed() {
        val (currentActive, currentClip, normalSnapshot, realtimeSnapshot) =
            synchronized(lock) {
                Quad(active, activeClip, pendingNormal.toList(), pendingRealtime)
            }
        val activeDisallowed = currentClip != null && !safeShouldPlay(currentClip)
        val realtimeDisallowed = realtimeSnapshot != null && !safeShouldPlay(realtimeSnapshot)
        val disallowedNormals = normalSnapshot.filterNot(::safeShouldPlay).toSet()

        val toRelease =
            synchronized(lock) {
                if (realtimeDisallowed && pendingRealtime === realtimeSnapshot) {
                    pendingRealtime = null
                }
                if (disallowedNormals.isNotEmpty()) {
                    pendingNormal.removeAll { it in disallowedNormals }
                }
                val cancelled =
                    if (activeDisallowed && active === currentActive && activeClip === currentClip) {
                        activeGeneration++
                        detachLocked()
                    } else {
                        null
                    }
                if (cancelled != null) lock.notifyAll()
                cancelled
            }
        toRelease?.release()
    }

    /** Stops queued and active clips while keeping an already-idle warm track available for reuse. */
    fun cancelClips() {
        val toRelease =
            synchronized(lock) {
                pendingRealtime = null
                pendingNormal.clear()
                val cancelled =
                    if (activeClip != null) {
                        activeGeneration++
                        detachLocked()
                    } else {
                        null
                    }
                if (cancelled != null) lock.notifyAll()
                cancelled
            }
        toRelease?.release()
    }

    fun cancelAll() {
        val toRelease =
            synchronized(lock) {
                val cancelled = cancelLocked()
                lock.notifyAll()
                cancelled
            }
        toRelease?.release()
    }

    override fun close() {
        val toRelease =
            synchronized(lock) {
                closed = true
                val cancelled = cancelLocked()
                lock.notifyAll()
                cancelled
            }
        toRelease?.release()
        worker.interrupt()
    }

    private fun runLoop() {
        var warm: WarmOutput? = null
        try {
            while (true) {
                val action = nextWorkerAction(warm)
                try {
                    when (action) {
                        WorkerAction.Exit -> return
                        is WorkerAction.Play -> warm = playWithWarm(warm, action.clip)
                        is WorkerAction.ProactiveWarm -> {
                            warm = openWarmOutput(warm, action.route, action.routeRevision, clip = null)
                            if (warm == null) {
                                synchronized(lock) {
                                    if (generation == action.routeRevision && pendingRealtime == null &&
                                        pendingNormal.isEmpty()
                                    ) {
                                        warmUpBlockedRevision = action.routeRevision
                                    }
                                }
                            }
                        }
                        WorkerAction.MaintainWarm -> {
                            val current = warm ?: continue
                            if (!maintainWarmStep(current)) {
                                releaseWarm(current)
                                warm = null
                            }
                        }
                        WorkerAction.ReleaseWarm -> {
                            releaseWarm(warm)
                            warm = null
                        }
                    }
                } catch (error: InterruptedException) {
                    throw error
                } catch (error: Throwable) {
                    logWorkerFailure("earcon worker action failed", error)
                    if (action is WorkerAction.Play) {
                        releaseWarm(warm)
                        warm = null
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            releaseWarm(warm)
        }
    }

    private fun safeShouldPlay(clip: QueuedClip): Boolean =
        try {
            clip.shouldPlay()
        } catch (error: InterruptedException) {
            throw error
        } catch (error: Throwable) {
            logWorkerFailure("earcon cue guard failed", error)
            false
        }

    private fun safePcmProvider(clip: QueuedClip): ShortArray? =
        try {
            clip.pcmProvider()
        } catch (error: InterruptedException) {
            throw error
        } catch (error: Throwable) {
            logWorkerFailure("earcon cue provider failed", error)
            null
        }

    private fun logWorkerFailure(
        stage: String,
        error: Throwable,
    ) {
        System.err.println("TS3_AUDIO: $stage: ${error.sanitizedFailureTypes()}")
    }

    private fun nextWorkerAction(warm: WarmOutput?): WorkerAction {
        synchronized(lock) {
            while (true) {
                if (closed) return WorkerAction.Exit
                if (warm != null && (active !== warm.output || activeGeneration != warm.gen || warm.routeRevision != generation)) {
                    return WorkerAction.ReleaseWarm
                }
                val realtime = pendingRealtime
                if (realtime != null) {
                    pendingRealtime = null
                    if (!realtime.isExpired()) return WorkerAction.Play(realtime)
                    continue
                }
                val normal = pendingNormal.removeFirstOrNull()
                if (normal != null) return WorkerAction.Play(normal)

                if (warm != null) {
                    return if (shouldStayWarmLocked(warm)) WorkerAction.MaintainWarm else WorkerAction.ReleaseWarm
                }
                if (shouldWarmProactivelyLocked()) {
                    return WorkerAction.ProactiveWarm(route, generation)
                }
                lock.wait()
            }
        }
    }

    private fun shouldWarmProactivelyLocked(): Boolean =
        !closed && !muted && !route.blocked && bluetoothKeepWarm &&
            route.expectsBluetooth && !route.bluetoothCall &&
            !(route.bluetooth && route.preferred == null) &&
            warmUpBlockedRevision != generation

    private fun shouldStayWarmLocked(warm: WarmOutput): Boolean {
        if (closed || muted || route.blocked || warm.route.bluetoothCall) return false
        if (active !== warm.output || activeGeneration != warm.gen || warm.routeRevision != generation) return false
        if (warm.totalWritten >= MAX_WARM_TRACK_FRAMES) return false
        if (bluetoothKeepWarm && warm.route.expectsBluetooth) return true
        val idleAnchor = maxOf(warm.idleSinceMs, keepWarmDisabledAtMs)
        return idleKeepAliveMs > 0L && clockMs() - idleAnchor < idleKeepAliveMs
    }

    private fun QueuedClip.isExpired(): Boolean = priority == EarconPriority.REALTIME && clockMs() - enqueuedAtMs > REALTIME_STALE_MS

    private fun cancelLocked(): GuardedOutput? {
        generation++
        activeGeneration++
        pendingRealtime = null
        pendingNormal.clear()
        return detachLocked()
    }

    private fun detachLocked(): GuardedOutput? {
        val output = active ?: return null
        active = null
        activeClip = null
        routeConfirmed = false
        confirmedBluetooth = false
        audible = false
        return output
    }

    private fun releaseWarm(warm: WarmOutput?) {
        if (warm == null) return
        val detached =
            synchronized(lock) {
                if (active === warm.output) detachLocked() else null
            }
        (detached ?: warm.output).release()
    }

    private fun playWithWarm(
        existingWarm: WarmOutput?,
        clip: QueuedClip,
    ): WarmOutput? {
        if (!safeShouldPlay(clip)) return existingWarm
        val cached = synchronized(samples) { samples[clip.cacheKey] }
        val pcm =
            cached ?: safePcmProvider(clip)?.also { decoded ->
                if (decoded.isNotEmpty()) synchronized(samples) { samples.putIfAbsent(clip.cacheKey, decoded) }
            } ?: return existingWarm
        if (pcm.isEmpty() || clip.isExpired() || !safeShouldPlay(clip)) return existingWarm
        if (synchronized(lock) { closed || muted || clip.routeRevision != generation }) return existingWarm

        val reusable =
            existingWarm != null &&
                synchronized(lock) {
                    val preempted = clip.priority == EarconPriority.NORMAL && pendingRealtime != null
                    if (!preempted && !closed && !muted &&
                        active === existingWarm.output &&
                        activeGeneration == existingWarm.gen &&
                        existingWarm.routeRevision == clip.routeRevision &&
                        existingWarm.routeRevision == generation &&
                        existingWarm.totalWritten + pcm.size < MAX_WARM_TRACK_FRAMES
                    ) {
                        activeClip = clip
                        true
                    } else {
                        false
                    }
                }
        val warm =
            if (reusable) {
                existingWarm
            } else {
                releaseWarm(existingWarm)
                openWarmOutput(null, clip.requested, clip.routeRevision, clip) ?: return null
            }

        return when (streamClip(warm, clip, pcm)) {
            StreamResult.COMPLETED -> {
                warm.idleSinceMs = clockMs()
                warm.lastRouteCheckNanos = System.nanoTime()
                val keepWarmAfterClip =
                    synchronized(lock) {
                        if (active === warm.output && activeGeneration == warm.gen) {
                            activeClip = null
                            audible = false
                            warmUpBlockedRevision = -1L
                            shouldStayWarmLocked(warm)
                        } else {
                            false
                        }
                    }
                if (keepWarmAfterClip) {
                    warm.output.withOutput(Unit) { it.setVolume(0f) }
                    warm
                } else {
                    releaseWarm(warm)
                    null
                }
            }
            StreamResult.SKIPPED_CLIP -> {
                warm.idleSinceMs = clockMs()
                if (synchronized(lock) { shouldStayWarmLocked(warm) }) {
                    warm
                } else {
                    releaseWarm(warm)
                    null
                }
            }
            StreamResult.ABORT_TRACK -> {
                releaseWarm(warm)
                null
            }
        }
    }

    private fun openWarmOutput(
        existingWarm: WarmOutput?,
        requested: Route,
        routeRevision: Long,
        clip: QueuedClip?,
    ): WarmOutput? {
        releaseWarm(existingWarm)
        var created: GuardedOutput? = null
        try {
            val candidate = GuardedOutput(outputFactory(requested.preferred, requested.bluetoothCall))
            var clipGen = 0L
            val registered =
                synchronized(lock) {
                    val preemptedByRealtime = clip?.priority == EarconPriority.NORMAL && pendingRealtime != null
                    val preemptedProactive = clip == null && (pendingRealtime != null || pendingNormal.isNotEmpty())
                    if (closed || muted || routeRevision != generation || preemptedByRealtime || preemptedProactive) {
                        false
                    } else {
                        clipGen = ++activeGeneration
                        active = candidate
                        activeClip = clip
                        created = candidate
                        true
                    }
                }
            if (!registered) {
                candidate.release()
                return null
            }

            val probeDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ROUTE_PROBE_TIMEOUT_MS)
            val silenceWritten = writeProbeSilence(candidate, requested, routeRevision, clipGen, probeDeadline)
            if (silenceWritten < 0) {
                detachAndRelease(candidate)
                return null
            }

            while (true) {
                when (inspectRoute(candidate, requested, routeRevision, clipGen, clip, started = false)) {
                    RouteCheck.WAITING -> {
                        if (System.nanoTime() >= probeDeadline || (clip != null && clip.isExpired())) {
                            detachAndRelease(candidate)
                            return null
                        }
                        if (clip?.priority == EarconPriority.REALTIME && !clip.shouldPlay()) {
                            detachAndRelease(candidate)
                            return null
                        }
                        if (clip == null && synchronized(lock) { pendingRealtime != null || pendingNormal.isNotEmpty() }) {
                            detachAndRelease(candidate)
                            return null
                        }
                        Thread.sleep(2)
                    }
                    RouteCheck.READY -> break
                    RouteCheck.SKIPPED_CLIP,
                    RouteCheck.CANCELLED,
                    -> {
                        detachAndRelease(candidate)
                        return null
                    }
                }
            }
            return WarmOutput(
                output = candidate,
                route = requested,
                routeRevision = routeRevision,
                gen = clipGen,
                totalWritten = silenceWritten.toLong(),
                idleSinceMs = clockMs(),
                lastRouteCheckNanos = System.nanoTime(),
            )
        } catch (error: RuntimeException) {
            System.err.println("TS3_AUDIO: earcon playback failed: ${error.sanitizedFailureTypes()}")
            created?.let(::detachAndRelease)
            return null
        }
    }

    private fun detachAndRelease(output: GuardedOutput) {
        val detached = synchronized(lock) { if (active === output) detachLocked() else null }
        (detached ?: output).release()
    }

    private fun streamClip(
        warm: WarmOutput,
        clip: QueuedClip,
        pcm: ShortArray,
    ): StreamResult {
        try {
            val initialRoute = inspectRoute(warm.output, warm.route, warm.routeRevision, warm.gen, clip, started = true)
            if (initialRoute == RouteCheck.SKIPPED_CLIP) return StreamResult.SKIPPED_CLIP
            if (initialRoute != RouteCheck.READY) return StreamResult.ABORT_TRACK

            val clipStartFrame = warm.totalWritten
            val clipEndFrame = clipStartFrame + pcm.size
            val initialPlayed = warm.output.withOutput(-1L) { it.playedFrames().toLong() and FRAME_HEAD_MASK }
            if (initialPlayed < 0L) return StreamResult.ABORT_TRACK
            val remainingAhead = (clipStartFrame - initialPlayed).coerceAtLeast(0L)
            val playbackMs = (remainingAhead + pcm.size) / SAMPLES_PER_MS + PLAYBACK_DEADLINE_SLACK_MS
            val playbackDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(playbackMs)
            var lastSteadyRouteCheckNanos = System.nanoTime()
            val steadyRoutePollNanos = TimeUnit.MILLISECONDS.toNanos(STEADY_ROUTE_POLL_MS)
            var position = 0

            while (System.nanoTime() < playbackDeadline) {
                val nowNanos = System.nanoTime()
                if (nowNanos - lastSteadyRouteCheckNanos >= steadyRoutePollNanos) {
                    if (inspectRoute(warm.output, warm.route, warm.routeRevision, warm.gen, clip, started = true) != RouteCheck.READY) {
                        return StreamResult.ABORT_TRACK
                    }
                    lastSteadyRouteCheckNanos = nowNanos
                } else if (synchronized(lock) {
                        closed || muted || warm.routeRevision != generation || activeGeneration != warm.gen
                    }
                ) {
                    return StreamResult.ABORT_TRACK
                }

                val writeOutcome =
                    warm.output.withOutput(-1) { out ->
                        val played = out.playedFrames().toLong() and FRAME_HEAD_MASK
                        if (position < pcm.size) {
                            val inFlight = (warm.totalWritten - played).coerceAtLeast(0L)
                            val available = (MAX_IN_FLIGHT_AUDIBLE_SAMPLES - inFlight).toInt()
                            if (available > 0) {
                                val count = out.write(pcm, position, minOf(available, WRITE_CHUNK_SAMPLES, pcm.size - position))
                                if (count < 0) -1 else count
                            } else {
                                0
                            }
                        } else if (played >= clipEndFrame) {
                            FINISHED_SENTINEL
                        } else {
                            0
                        }
                    }
                when {
                    writeOutcome == FINISHED_SENTINEL -> return StreamResult.COMPLETED
                    writeOutcome < 0 -> return StreamResult.ABORT_TRACK
                    writeOutcome > 0 -> {
                        position += writeOutcome
                        warm.totalWritten += writeOutcome
                    }
                    else -> {
                        synchronized(lock) {
                            if (!closed && !muted && warm.routeRevision == generation && activeGeneration == warm.gen) {
                                lock.wait(5)
                            }
                        }
                    }
                }
            }
            return StreamResult.ABORT_TRACK
        } catch (error: RuntimeException) {
            System.err.println("TS3_AUDIO: earcon playback failed: ${error.sanitizedFailureTypes()}")
            return StreamResult.ABORT_TRACK
        }
    }

    private fun maintainWarmStep(warm: WarmOutput): Boolean {
        try {
            val nowNanos = System.nanoTime()
            if (warm.lastRouteCheckNanos == 0L || nowNanos - warm.lastRouteCheckNanos >= WARM_IDLE_ROUTE_POLL_NANOS) {
                if (inspectRoute(warm.output, warm.route, warm.routeRevision, warm.gen, clip = null, started = false) != RouteCheck.READY) {
                    return false
                }
                warm.lastRouteCheckNanos = nowNanos
            }
            val written =
                warm.output.withOutput(-1) { out ->
                    val played = out.playedFrames().toLong() and FRAME_HEAD_MASK
                    val buffered = (warm.totalWritten - played).coerceAtLeast(0L)
                    val deficit = (WARM_IDLE_CUSHION_SAMPLES - buffered).toInt()
                    if (deficit > 0) {
                        val count = out.write(silence, 0, minOf(deficit, silence.size))
                        if (count < 0) -1 else count
                    } else {
                        0
                    }
                }
            if (written < 0) return false
            if (written > 0) warm.totalWritten += written
            synchronized(lock) {
                if (!closed && !muted && pendingRealtime == null && pendingNormal.isEmpty() && shouldStayWarmLocked(warm)) {
                    lock.wait(WARM_IDLE_POLL_MS)
                }
            }
            return true
        } catch (error: RuntimeException) {
            System.err.println("TS3_AUDIO: earcon keep-alive failed: ${error.sanitizedFailureTypes()}")
            return false
        }
    }

    private fun writeProbeSilence(
        created: GuardedOutput,
        requested: Route,
        routeRevision: Long,
        clipGen: Long,
        probeDeadline: Long,
    ): Int {
        val targetSilence =
            created.withOutput(-1) { out ->
                out.setVolume(0f)
                if (!out.setPreferredDevice()) return@withOutput -1
                out.setRoutingListener { inspectRoute(created, requested, routeRevision, clipGen, clip = null, started = false) }
                out.play()
                out.startThresholdFrames.coerceIn(BLOCK_SAMPLES, MAX_PROBE_SILENCE_SAMPLES)
            }
        if (targetSilence < 0) return -1

        var written = 0
        while (written < targetSilence) {
            if (synchronized(lock) { closed || muted || routeRevision != generation || activeGeneration != clipGen }) {
                return -1
            }
            val chunk = minOf(BLOCK_SAMPLES, targetSilence - written)
            val count = created.withOutput(-1) { out -> out.write(silence, 0, chunk) }
            when {
                count < 0 -> return -1
                count > 0 -> written += count
                System.nanoTime() >= probeDeadline -> break
                else -> Thread.sleep(2)
            }
        }
        return if (written >= targetSilence) written else -1
    }

    private enum class RouteCheck { WAITING, READY, SKIPPED_CLIP, CANCELLED }

    private fun inspectRoute(
        track: GuardedOutput,
        requested: Route,
        routeRevision: Long,
        clipGen: Long,
        clip: QueuedClip?,
        started: Boolean,
    ): RouteCheck {
        val actual = track.withOutput(null) { it.routedDeviceType() }
        var unsafe = false
        var toRelease: GuardedOutput? = null
        var shouldRaiseVolume = false
        val result =
            synchronized(lock) {
                if (closed || muted || routeRevision != generation || activeGeneration != clipGen || active !== track) {
                    return RouteCheck.CANCELLED
                }
                val kind = actual?.let(AudioRouteDevices::routeKindForDeviceType)
                val sco = actual == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                val bluetooth = kind == AudioRouteKind.BLUETOOTH
                val bluetoothMedia = bluetooth && !sco
                val privateWired = kind == AudioRouteKind.WIRED || kind == AudioRouteKind.USB
                val routeAllowed =
                    when {
                        actual == null -> false
                        requested.bluetoothCall -> sco
                        requested.bluetooth -> bluetoothMedia
                        requested.id != SYSTEM_AUDIO_ROUTE_ID -> kind == requested.kind
                        confirmedBluetooth -> bluetoothMedia
                        requested.expectsBluetooth -> bluetoothMedia || privateWired
                        else -> !sco
                    }
                val wasConfirmed = routeConfirmed || confirmedBluetooth || audible || started
                when {
                    !routeAllowed && !wasConfirmed -> {
                        // Track is still at zero volume during startup route probing. Keep waiting
                        // for the selected route before playing audio or reporting a loss.
                        RouteCheck.WAITING
                    }
                    !routeAllowed -> {
                        unsafe = requested.bluetooth || confirmedBluetooth
                        toRelease = cancelLocked()
                        lock.notifyAll()
                        RouteCheck.CANCELLED
                    }
                    else -> {
                        routeConfirmed = true
                        if (bluetoothMedia) confirmedBluetooth = true
                        if (started && !audible) {
                            audible = true
                            shouldRaiseVolume = true
                        }
                        RouteCheck.READY
                    }
                }
            }
        toRelease?.release()
        if (unsafe) onUnsafeRoute()
        if (shouldRaiseVolume) {
            if (clip != null && (clip.isExpired() || !safeShouldPlay(clip))) {
                synchronized(lock) {
                    if (active === track && activeGeneration == clipGen) {
                        activeClip = null
                        audible = false
                    }
                }
                return RouteCheck.SKIPPED_CLIP
            }
            val raised =
                track.withOutput(false) { out ->
                    out.setVolume(1f)
                    true
                }
            if (!raised) return RouteCheck.CANCELLED
        }
        return result
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    internal companion object {
        const val BLOCK_SAMPLES = EarconSynthesizer.SAMPLE_RATE_HZ / 100
        const val MIN_BUFFER_SAMPLES = BLOCK_SAMPLES * 12
        const val IDLE_KEEP_ALIVE_MS = 15_000L
        private const val SAMPLES_PER_MS = EarconSynthesizer.SAMPLE_RATE_HZ / 1000L
        private const val MAX_NORMAL_QUEUE = 2
        private const val WRITE_CHUNK_SAMPLES = BLOCK_SAMPLES * 4
        private const val MAX_IN_FLIGHT_AUDIBLE_SAMPLES = BLOCK_SAMPLES * 12
        private const val WARM_IDLE_CUSHION_SAMPLES = BLOCK_SAMPLES * 4
        private const val WARM_IDLE_POLL_MS = 15L
        private const val WARM_IDLE_ROUTE_POLL_NANOS = 50_000_000L
        private const val MAX_WARM_TRACK_FRAMES = EarconSynthesizer.SAMPLE_RATE_HZ.toLong() * 3_600L
        private const val MAX_PROBE_SILENCE_SAMPLES = EarconSynthesizer.SAMPLE_RATE_HZ / 2
        private const val ROUTE_PROBE_TIMEOUT_MS = 160L
        private const val STEADY_ROUTE_POLL_MS = 20L
        private const val REALTIME_STALE_MS = 120L
        private const val PLAYBACK_DEADLINE_SLACK_MS = 800L
        private const val FRAME_HEAD_MASK = 0xffff_ffffL
        private const val FINISHED_SENTINEL = Int.MAX_VALUE
    }
}
