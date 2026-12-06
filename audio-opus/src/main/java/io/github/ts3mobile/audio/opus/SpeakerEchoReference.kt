package io.github.ts3mobile.audio.opus

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe far-end playback reference shared between [OpusAudioPlayer] and [OpusMicrophoneCapture].
 *
 * Accepts post-mix, post-limiter 48 kHz mono PCM from [PlaybackTimeline] without heap allocation on
 * the real-time playback worker, and retains already-rendered speaker blocks across natural talkspurt
 * drains so trailing loudspeaker echo and room reverberation can still be cancelled on capture.
 */
class SpeakerEchoReference {
    internal class Sink(val owner: SpeakerEchoReference) : PlaybackReferenceSink {
        override fun start() = owner.start()

        override fun discard() = owner.discard()

        override fun accepted(
            samples: ShortArray,
            offset: Int,
            count: Int,
            firstFrame: Long,
            acceptedAt: Long,
            timing: RenderTiming,
        ) = owner.accepted(samples, offset, count, firstFrame, acceptedAt, timing)
    }

    internal val sink: PlaybackReferenceSink = Sink(this)

    internal class BlockSlot {
        val decimated16k = FloatArray(FRAME_SAMPLES_16K)
        var highBandPower = 0f
        var sequence = -1L
        var presentationNanos = 0L
        var acceptedAtNanos = 0L
        var consumedByCapture = true
    }

    private val lock = Any()
    private val slots = Array(CAPACITY_BLOCKS) { BlockSlot() }
    private var headIndex = 0
    private var validCount = 0
    private var nextSequence = 1L

    private val partial48k = FloatArray(FRAME_SAMPLES_48K)
    private var partialOffset = 0
    private var expectedFrame = -1L
    private var blockPresentationNanos = 0L
    private var blockAcceptedAtNanos = 0L
    private var filterLowState = 0f

    private val captureSubscribed = AtomicBoolean(false)
    private val routeEpochCounter = AtomicLong(1L)

    @Volatile
    private var selectedOutputKind: AudioRouteKind = AudioRouteKind.SYSTEM

    @Volatile
    private var activeOutputKind: AudioRouteKind? = null

    @Volatile
    private var routeSwitching = false

    internal val routeEpoch: Long
        get() = routeEpochCounter.get()

    internal fun setCaptureSubscribed(subscribed: Boolean) {
        if (captureSubscribed.getAndSet(subscribed) != subscribed && !subscribed) {
            synchronized(lock) {
                for (i in 0 until validCount) {
                    val idx = (headIndex - 1 - i + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
                    slots[idx].consumedByCapture = true
                }
            }
        }
    }

    internal fun updateSelectedOutputRoute(
        kind: AudioRouteKind,
        switching: Boolean,
    ) {
        val previousKind = selectedOutputKind
        selectedOutputKind = kind
        routeSwitching = switching
        if (previousKind != kind || switching) {
            if (kind.isPersonalOutput()) {
                activeOutputKind = kind
            }
            onOutputInterrupted()
            routeEpochCounter.incrementAndGet()
        }
    }

    internal fun updateActiveOutputRoute(kind: AudioRouteKind?) {
        if (kind == null) return
        val previous = activeOutputKind
        activeOutputKind = kind
        if (previous != null && previous != kind) {
            routeEpochCounter.incrementAndGet()
        }
    }

    internal fun onPlaybackMuted() {
        onOutputInterrupted()
    }

    internal fun onOutputInterrupted(nowNanos: Long = System.nanoTime()) {
        synchronized(lock) {
            partialOffset = 0
            expectedFrame = -1L
            filterLowState = 0f
            // Drop queued blocks that had not yet left the physical speaker when output was flushed.
            var kept = 0
            val oldest = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
            for (i in 0 until validCount) {
                val slot = slots[(oldest + i) % CAPACITY_BLOCKS]
                if (slot.presentationNanos <= nowNanos + FLUSH_PLAYED_SLACK_NANOS) {
                    if (kept != i) {
                        copySlot(slot, slots[(oldest + kept) % CAPACITY_BLOCKS])
                    }
                    kept++
                }
            }
            headIndex = (oldest + kept) % CAPACITY_BLOCKS
            validCount = kept
        }
    }

    internal fun isEchoCoupledRoute(inputDevice: ActualAudioDevice?): Boolean {
        if (routeSwitching) return false
        if (selectedOutputKind.isPersonalOutput()) return false
        if (activeOutputKind?.isPersonalOutput() == true) return false
        if (inputDevice != null && inputDevice.isExternalIsolatedMic() && selectedOutputKind != AudioRouteKind.SPEAKER) {
            return false
        }
        return true
    }

    internal fun start() {
        synchronized(lock) {
            partialOffset = 0
            expectedFrame = -1L
            filterLowState = 0f
        }
    }

    internal fun discard() {
        synchronized(lock) {
            partialOffset = 0
            expectedFrame = -1L
            filterLowState = 0f
        }
    }

    internal fun accepted(
        samples: ShortArray,
        offset: Int,
        count: Int,
        firstFrame: Long,
        acceptedAt: Long,
        timing: RenderTiming,
    ) {
        require(offset >= 0 && count >= 0 && offset + count <= samples.size)
        if (count == 0) return
        synchronized(lock) {
            if (expectedFrame != -1L && expectedFrame != firstFrame) {
                partialOffset = 0
                filterLowState = 0f
            }
            expectedFrame = firstFrame + count
            for (i in 0 until count) {
                if (partialOffset == 0) {
                    blockAcceptedAtNanos = acceptedAt
                    blockPresentationNanos = timing.presentationNanos + i * NANOS_PER_SECOND / SAMPLE_RATE_48K
                }
                partial48k[partialOffset++] = samples[offset + i] * PCM16_TO_FLOAT
                if (partialOffset == FRAME_SAMPLES_48K) {
                    commitBlockLocked()
                    partialOffset = 0
                }
            }
        }
    }

    /**
     * Polls the next unconsumed 10 ms far-end block for the capture pipeline.
     *
     * Because playback mixes 20 ms Opus frames (two 10 ms blocks per tick) while capture reads
     * 10 ms frames, popping one block per 10 ms capture tick reconstructs a continuous, jitter-free
     * far-end stream. If capture fell behind and the unconsumed backlog exceeds [MAX_UNCONSUMED_BACKLOG],
     * older blocks are fast-forwarded into [skipSink] up to a bounded cap so delay stays current.
     */
    internal fun pollForCapture(
        nowNanos: Long,
        out16k: FloatArray,
        skipSink: ((FloatArray, Float) -> Unit)? = null,
    ): PollResult {
        synchronized(lock) {
            if (validCount == 0) return PollResult.Empty
            val oldest = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS

            // Expire ancient blocks (> 600 ms old) so stale audio from an earlier talkspurt never lingers.
            while (validCount > 0) {
                val idx = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
                val slot = slots[idx]
                if (nowNanos - slot.acceptedAtNanos > MAX_BLOCK_AGE_NANOS) {
                    slot.consumedByCapture = true
                    validCount--
                } else {
                    break
                }
            }
            if (validCount == 0) return PollResult.Empty

            var unconsumedCount = 0
            var firstUnconsumedOffset = -1
            val base = (headIndex - validCount + CAPACITY_BLOCKS) % CAPACITY_BLOCKS
            for (i in 0 until validCount) {
                val slot = slots[(base + i) % CAPACITY_BLOCKS]
                if (!slot.consumedByCapture) {
                    if (firstUnconsumedOffset < 0) firstUnconsumedOffset = i
                    unconsumedCount++
                }
            }
            if (unconsumedCount == 0 || firstUnconsumedOffset < 0) {
                return PollResult.Empty
            }

            // If capture stalled briefly and > MAX_UNCONSUMED_BACKLOG blocks accumulated, advance up to 3 blocks.
            var cursor = firstUnconsumedOffset
            var fastForwarded = 0
            while (unconsumedCount > MAX_UNCONSUMED_BACKLOG && fastForwarded < MAX_FAST_FORWARD_PER_TICK) {
                val skipped = slots[(base + cursor) % CAPACITY_BLOCKS]
                skipped.consumedByCapture = true
                skipSink?.invoke(skipped.decimated16k, skipped.highBandPower)
                cursor++
                unconsumedCount--
                fastForwarded++
            }

            val chosen = slots[(base + cursor) % CAPACITY_BLOCKS]
            chosen.consumedByCapture = true
            chosen.decimated16k.copyInto(out16k)
            val delayHintMs =
                if (nowNanos >= chosen.presentationNanos) {
                    ((nowNanos - chosen.presentationNanos) / 1_000_000L).toInt().coerceIn(0, MAX_DELAY_HINT_MS)
                } else {
                    null
                }
            return PollResult.Available(
                highBandPower = chosen.highBandPower,
                sequence = chosen.sequence,
                delayHintMs = delayHintMs,
            )
        }
    }

    private fun commitBlockLocked() {
        val slot = slots[headIndex]
        headIndex = (headIndex + 1) % CAPACITY_BLOCKS
        if (validCount < CAPACITY_BLOCKS) validCount++

        var highSumSq = 0f
        var low = filterLowState
        for (m in 0 until FRAME_SAMPLES_16K) {
            val idx = m * 3
            val s0 = partial48k[idx]
            val s1 = partial48k[idx + 1]
            val s2 = partial48k[idx + 2]
            // Symmetric 3-tap low-pass decimator centered at idx + 1.
            slot.decimated16k[m] = 0.25f * s0 + 0.5f * s1 + 0.25f * s2
            low += HIGH_SPLIT_ALPHA * (s0 - low)
            val h0 = s0 - low
            low += HIGH_SPLIT_ALPHA * (s1 - low)
            val h1 = s1 - low
            low += HIGH_SPLIT_ALPHA * (s2 - low)
            val h2 = s2 - low
            highSumSq += h0 * h0 + h1 * h1 + h2 * h2
        }
        filterLowState = low
        slot.highBandPower = highSumSq / FRAME_SAMPLES_48K
        slot.sequence = nextSequence++
        slot.presentationNanos = blockPresentationNanos
        slot.acceptedAtNanos = blockAcceptedAtNanos
        slot.consumedByCapture = false
    }

    private fun copySlot(
        src: BlockSlot,
        dst: BlockSlot,
    ) {
        src.decimated16k.copyInto(dst.decimated16k)
        dst.highBandPower = src.highBandPower
        dst.sequence = src.sequence
        dst.presentationNanos = src.presentationNanos
        dst.acceptedAtNanos = src.acceptedAtNanos
        dst.consumedByCapture = src.consumedByCapture
    }

    internal sealed interface PollResult {
        data object Empty : PollResult

        data class Available(
            val highBandPower: Float,
            val sequence: Long,
            val delayHintMs: Int?,
        ) : PollResult
    }

    private companion object {
        const val CAPACITY_BLOCKS = 64
        const val FRAME_SAMPLES_48K = 480
        const val FRAME_SAMPLES_16K = 160
        const val SAMPLE_RATE_48K = 48_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val PCM16_TO_FLOAT = 1f / 32768f
        const val HIGH_SPLIT_ALPHA = 0.42f
        const val MAX_BLOCK_AGE_NANOS = 600_000_000L
        const val FLUSH_PLAYED_SLACK_NANOS = 15_000_000L
        const val MAX_UNCONSUMED_BACKLOG = 8
        const val MAX_FAST_FORWARD_PER_TICK = 3
        const val MAX_DELAY_HINT_MS = 400
    }
}

private fun AudioRouteKind.isPersonalOutput(): Boolean =
    when (this) {
        AudioRouteKind.EARPIECE,
        AudioRouteKind.WIRED,
        AudioRouteKind.BLUETOOTH,
        AudioRouteKind.USB,
        -> true
        AudioRouteKind.SYSTEM,
        AudioRouteKind.SPEAKER,
        AudioRouteKind.OTHER,
        -> false
    }

private fun ActualAudioDevice.isExternalIsolatedMic(): Boolean =
    when (this) {
        ActualAudioDevice.WIRED,
        ActualAudioDevice.USB,
        ActualAudioDevice.BLUETOOTH_SCO,
        ActualAudioDevice.BLUETOOTH_LE,
        ActualAudioDevice.BLUETOOTH_OTHER,
        ActualAudioDevice.BLUETOOTH_A2DP,
        -> true
        ActualAudioDevice.BUILTIN_MIC,
        ActualAudioDevice.EARPIECE,
        ActualAudioDevice.SPEAKER,
        ActualAudioDevice.OTHER,
        -> false
    }
