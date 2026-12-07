package io.github.ts3mobile.audio.opus

internal class PlaybackTimeline(
    private val output: PlaybackOutput,
    private val reference: PlaybackReferenceSink? = null,
    private val receiveStats: ReceiveStats? = null,
    private val canWrite: () -> Boolean = { true },
    private val clockNanos: () -> Long = System::nanoTime,
) {
    enum class State { IDLE, PLAYING, RECOVERING, DRAINING, KEEP_ALIVE }

    private val frames = PlaybackFrameProgress()
    var state = State.IDLE
        private set
    val submittedFrames: Long get() = frames.speechSubmitted
    val playedFrames: Long get() = frames.speechPlayed
    var drainTimeoutCount = 0L
        private set

    val acceptsPcm: Boolean get() = pending == null
    private var recoveryStarted = 0L
    private var drainStarted = 0L
    private var drainBudgetNanos = 0L
    private var drainWaitingForStartup = false
    private var pending: ShortArray? = null
    private var pendingOffset = 0
    private var writeBlockedSince: Long? = null
    private var headOrigin = 0L
    private var startedAt = 0L
    private var pendingArrival: Long? = null
    private var firstWriteAt: Long? = null
    private var prefillReported = false
    private var keepAliveStarted = 0L
    private var keepAliveFrames = 0
    private val silence = ShortArray(maxOf(MIX_FRAMES, BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES, output.startThresholdFrames))

    fun needsPrefill(targetFrames: Int): Boolean = state == State.PLAYING && acceptsPcm && frames.backlog <= targetFrames - MIX_FRAMES

    fun start(now: Long = System.nanoTime()) {
        check(state == State.IDLE)
        headOrigin = output.playbackHead
        frames.start(headOrigin)
        startedAt = now
        writeBlockedSince = null
        firstWriteAt = null
        prefillReported = false
        reference?.start()
        state = State.PLAYING
    }

    fun tick(
        samples: ShortArray?,
        now: Long,
        originalArrivalNanos: Long? = null,
    ) {
        if (state == State.IDLE) return
        if (frames.advance(output.playbackHead)) writeBlockedSince = null
        reportFirstConsumption()
        if (samples != null && samples.isNotEmpty()) {
            if (state == State.KEEP_ALIVE) {
                writeBlockedSince = null
                reference?.start()
            }
            stage(samples, originalArrivalNanos)
        }
        if (pending != null) {
            writePending(now)
            return
        }
        when (state) {
            State.PLAYING -> {
                recoveryStarted = now
                state = State.RECOVERING
            }
            State.RECOVERING -> {
                val recoveryNanos =
                    when {
                        // A freshly started track waiting for its first PCM (for example after a
                        // budget reset during slow Bluetooth start) must not retire in 60 ms
                        // before the talker's initial delay finishes.
                        submittedFrames == 0L -> STARTUP_NO_PCM_RECOVERY_NANOS
                        output.routedKind == AudioRouteKind.BLUETOOTH && !output.keepBluetoothMediaWarm && !needsStartThresholdPadding() ->
                            BLUETOOTH_RECOVERY_NANOS
                        else -> RECOVERY_NANOS
                    }
                if (now - recoveryStarted < recoveryNanos) return
                if (!needsStartThresholdPadding() && awaitingBluetoothStart(now)) return
                beginDrain(now)
            }
            State.DRAINING -> finishDrain(now)
            State.KEEP_ALIVE -> keepAlive(now)
            State.IDLE -> Unit
        }
    }

    fun prefill(
        samples: ShortArray,
        now: Long,
        originalArrivalNanos: Long?,
        targetFrames: Int,
    ) {
        if (!needsPrefill(targetFrames) || !canWrite() || samples.size != MIX_FRAMES) return
        stage(samples, originalArrivalNanos)
        writePending(now, writeLimit = 1)
        if (!prefillReported && frames.backlog >= targetFrames) {
            prefillReported = true
            receiveStats?.observer?.onEvent(AudioDiagnosticEventKind.OUTPUT_PREFILL_REACHED, frames.backlog)
        }
    }

    private fun stage(
        samples: ShortArray,
        originalArrivalNanos: Long?,
    ) {
        check(pending == null) { "Playback still has an incomplete write" }
        pending = samples
        pendingOffset = 0
        pendingArrival = originalArrivalNanos
        state = State.PLAYING
    }

    fun discard() {
        state = State.IDLE
        pending = null
        reference?.discard()
        output.discard()
    }

    private fun reportFirstConsumption() {
        if (playedFrames > 0L) {
            firstWriteAt?.let { writeAt ->
                firstWriteAt = null
                val delay = (clockNanos() - writeAt).coerceAtLeast(0L)
                receiveStats?.observer?.onEvent(AudioDiagnosticEventKind.FIRST_WRITE_TO_HEAD_US, delay / 1_000L)
            }
        }
    }

    private fun writePending(
        now: Long,
        writeLimit: Int = MAX_WRITES_PER_TICK,
    ) {
        val samples = pending ?: return
        if (!canWrite()) return
        if (pendingArrival?.let { now - it >= MAX_PCM_AGE_NANOS } == true) {
            receiveStats?.count(AudioReceiveCounter.OUTPUT_EXPIRED_PCM_SAMPLES, (samples.size - pendingOffset).toLong())
            pending = null
            return
        }
        repeat(writeLimit) {
            if (!canWrite()) return
            val remaining = samples.size - pendingOffset
            val written = writeOutput(samples, pendingOffset, remaining)
            if (written == 0) {
                checkWriteStall(now)
                return
            }
            writeBlockedSince = null
            if (submittedFrames == 0L && receiveStats?.observer != null) firstWriteAt = clockNanos()
            receiveStats?.count(AudioReceiveCounter.OUTPUT_SAMPLES, written.toLong())
            pendingArrival?.let { arrival -> receiveStats?.let { it.maximum(it.maxCombinedWaitNanos, now - arrival) } }
            reportReference(samples, written, now)
            pendingOffset += written
            frames.submit(written, speech = true)
            receiveStats?.peak(AudioReceivePeak.OUTPUT_BACKLOG_SAMPLES, submittedFrames - playedFrames)
            if (pendingOffset == samples.size) {
                pending = null
                return
            }
        }
    }

    private fun reportReference(
        samples: ShortArray,
        written: Int,
        now: Long,
    ) {
        val sink = reference ?: return
        val timestamp = output.sampleClock()
        val position = timestamp?.let { (it.framePosition - headOrigin) and PlaybackFrameProgress.HEAD_MASK }
        val measured =
            if (timestamp != null && position != null && position <= frames.submitted + written &&
                timestamp.nanoTime >= startedAt && now - timestamp.nanoTime in -10_000_000L..500_000_000L
            ) {
                AudioSampleClock(position, timestamp.nanoTime).timeAt(frames.submitted)
            } else {
                null
            }
        val timing =
            if (measured != null) {
                RenderTiming(measured, AudioTimingQuality.MEASURED)
            } else {
                RenderTiming(now + frames.backlog * NANOS_PER_SECOND / SAMPLE_RATE, AudioTimingQuality.ESTIMATED)
            }
        sink.accepted(samples, pendingOffset, written, frames.submitted, now, timing)
    }

    private fun checkWriteStall(now: Long) {
        receiveStats?.count(AudioReceiveCounter.ZERO_WRITES)
        val blockedSince = writeBlockedSince ?: now.also { writeBlockedSince = it }
        val timeout = if (output.routedKind == AudioRouteKind.BLUETOOTH) BLUETOOTH_WRITE_TIMEOUT_NANOS else WRITE_TIMEOUT_NANOS
        check(now - blockedSince < timeout || awaitingBluetoothStart(now)) { "Audio output write timed out" }
    }

    private fun awaitingBluetoothStart(now: Long): Boolean =
        output.routedKind == AudioRouteKind.BLUETOOTH && frames.submitted > 0L && frames.played == 0L &&
            now - startedAt < BLUETOOTH_STARTUP_NANOS

    private fun needsStartThresholdPadding(): Boolean =
        frames.played == 0L && submittedFrames > 0L && frames.submitted < output.startThresholdFrames

    private fun beginDrain(now: Long) {
        resetDrainDeadline(now)
        drainWaitingForStartup = awaitingBluetoothStart(now)
        state = State.DRAINING
        finishDrain(now)
    }

    private fun resetDrainDeadline(now: Long) {
        drainStarted = now
        drainBudgetNanos = (frames.backlog * NANOS_PER_SECOND / SAMPLE_RATE + DRAIN_MARGIN_NANOS).coerceAtMost(MAX_DRAIN_NANOS)
    }

    private fun finishDrain(now: Long) {
        if (needsStartThresholdPadding()) {
            val written = writeSilence((output.startThresholdFrames - frames.submitted).toInt()) ?: return
            if (written == 0) checkWriteStall(now)
            if (!needsStartThresholdPadding()) resetDrainDeadline(now)
            return
        }
        if (drainWaitingForStartup && frames.played > 0L) {
            // The worker can miss several ticks before it observes the first hardware progress.
            drainWaitingForStartup = false
            resetDrainDeadline(now)
        }
        if (awaitingBluetoothStart(now)) return
        if (playedFrames >= submittedFrames) {
            keepAliveFrames =
                if (output.keepBluetoothMediaWarm && submittedFrames > 0L) {
                    minOf(BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES, output.bufferSizeFrames)
                } else {
                    0
                }
            if (keepAliveFrames > 0) {
                keepAliveStarted = now
                writeBlockedSince = null
                reference?.discard()
                state = State.KEEP_ALIVE
                keepAlive(now)
            } else {
                discard()
            }
        } else if (now - drainStarted >= drainBudgetNanos) {
            drainTimeoutCount++
            receiveStats?.drainTimeouts?.incrementAndGet()
            discard()
            System.err.println("TS3_AUDIO: playback drain timed out; unplayed tail discarded")
        }
    }

    private fun keepAlive(now: Long) {
        if (now - keepAliveStarted >= BLUETOOTH_KEEP_ALIVE_NANOS) {
            discard()
            return
        }
        repeat(MAX_WRITES_PER_TICK) {
            val deficit = keepAliveFrames - frames.backlog
            if (deficit <= 0L) return
            val written = writeSilence(deficit.toInt()) ?: return
            if (written == 0) {
                val blockedSince = writeBlockedSince ?: now.also { writeBlockedSince = it }
                if (frames.backlog == 0L || now - blockedSince >= BLUETOOTH_WRITE_TIMEOUT_NANOS) discard()
                return
            }
        }
    }

    private fun writeSilence(count: Int): Int? {
        if (!canWrite()) return null
        val written = writeOutput(silence, 0, count)
        if (written > 0) {
            frames.submit(written, speech = false)
            writeBlockedSince = null
        }
        return written
    }

    private fun writeOutput(
        samples: ShortArray,
        offset: Int,
        count: Int,
    ): Int {
        val writeStart = System.nanoTime()
        val written = output.write(samples, offset, count)
        receiveStats?.peak(AudioReceivePeak.OUTPUT_WRITE_NS, System.nanoTime() - writeStart)
        check(written in 0..count) { "Audio output write failed: $written" }
        return written
    }

    internal companion object {
        const val RECOVERY_NANOS = 60_000_000L
        const val STARTUP_NO_PCM_RECOVERY_NANOS = 500_000_000L
        private const val BLUETOOTH_RECOVERY_NANOS = 500_000_000L
        const val MAX_DRAIN_NANOS = 500_000_000L
        const val WRITE_TIMEOUT_NANOS = 100_000_000L
        const val BLUETOOTH_WRITE_TIMEOUT_NANOS = 500_000_000L
        const val BLUETOOTH_KEEP_ALIVE_NANOS = 8_000_000_000L
        const val BLUETOOTH_STARTUP_NANOS = 1_500_000_000L
        private const val DRAIN_MARGIN_NANOS = 100_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val SAMPLE_RATE = 48_000
        const val MAX_PCM_AGE_NANOS = ReceivePolicy.MAX_CLIENT_SAMPLES * NANOS_PER_SECOND / SAMPLE_RATE
        private const val MAX_WRITES_PER_TICK = 8
        private const val MIX_FRAMES = TalkerJitterPipeline.MIX_TICK_SAMPLES

        // A 40 ms normal mixer batch plus one worker tick to refill it.
        const val BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES = 5 * MIX_FRAMES
    }
}
