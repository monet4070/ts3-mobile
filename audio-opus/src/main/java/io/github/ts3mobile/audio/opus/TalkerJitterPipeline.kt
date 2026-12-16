package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.VoiceCodec
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

internal class TalkerJitterPipeline(
    private val decodedPacketCount: AtomicLong? = null,
    private val decoderFactory: () -> OpusPacketDecoder = { NativeOpusDecoder() },
    private val policy: ReceivePolicy = ReceivePolicy(),
    private val budget: ReceiveMediaBudget = ReceiveMediaBudget(),
) : AutoCloseable {
    private val pcm = ReceivePcmBuffer(budget.stats)
    private val decoder = decoderFactory()
    private val pending = TreeMap<Long, QueuedFrame>()
    private val sequence = PacketSequenceUnwrapper()
    private val delay = AdaptiveJitterDelay(policy)
    private val speech = if (policy.dynamicSpeechPlayout && policy.adaptive) SpeechPlayoutAdjustment(budget.stats) else null
    private var expected: Long? = null
    private var retiredBefore: Long? = null
    private var firstArrival: Long? = null
    private var started = false
    private var token: Long? = null
    private var clientId = -1
    private var lastSamples = DEFAULT_PACKET_SAMPLES
    private var missingRun = 0
    private var concealedSamples = 0
    private var lastNow = 0L
    private var holdUntil = 0L
    private var rebufferedSequence: Long? = null
    private var fadeRemaining = 0
    private var framingConfirmed = policy.confirmedPacketSamples != null
    var activeTargetMs = policy.initialDelayMs
        private set
    val nextTargetMs: Int get() = delay.targetMs
    val oldestReadArrival: Long? get() = pcm.oldestReadArrival
    val hasCurrentGeneration: Boolean get() = token != null && budget.generation(clientId) == token
    var resetDroppedPcmSamples = 0L
        private set
    var lastArrivalNanos = 0L
        private set

    fun offer(queued: QueuedFrame) {
        if (queued.frame.encodedData.isEmpty()) return
        val info = queued.info ?: decoder.packetInfo(queued.frame.encodedData)
        val lease =
            queued.lease ?: budget.reserve(
                queued.frame.clientId, info.samples,
                queued.frame.encodedData.size, queued.arrivalNanos,
            ) ?: return
        if (!lease.valid) return
        if (token != null && token != lease.token) {
            reset(clearSequence = true)
            fadeRemaining = ReceivePolicy.FADE_SAMPLES
        }
        clientId = queued.frame.clientId
        token = lease.token
        var extended = sequence.unwrap(queued.frame.packetId)
        if (expected?.let { extended - it > MAX_FORWARD_PACKET_GAP } == true) {
            budget.stats.count(AudioReceiveCounter.SEQUENCE_SKIPPED, extended - checkNotNull(expected))
            reset(clearSequence = true)
            extended = sequence.unwrap(queued.frame.packetId)
        }
        if ((expected ?: retiredBefore)?.let { extended < it } == true) {
            lease.release()
            budget.stats.latePackets.incrementAndGet()
            delay.noteLate()
            return
        }
        if (pending.containsKey(extended)) {
            lease.release()
            budget.stats.duplicates.incrementAndGet()
            return
        }
        pending[extended] = queued.copy(info = info, lease = lease)
        if (info.samples != policy.confirmedPacketSamples || info.timingUncertain) framingConfirmed = false
        if (firstArrival == null) firstArrival = queued.arrivalNanos
        lastArrivalNanos = maxOf(lastArrivalNanos, queued.arrivalNanos)
        delay.observe(extended, queued.arrivalNanos, info)
    }

    fun readyToStart(now: Long): Boolean {
        expireStale(now)
        if (pcm.available > 0) return true
        if (started) return pending.isNotEmpty()
        val first = firstArrival ?: return false
        return pending.isNotEmpty() && now - first >= activeTargetMs * MILLIS
    }

    fun fillPcm(now: Long) {
        lastNow = now
        speech?.beginTick()
        if (token != null && budget.generation(clientId) != token) {
            reset(clearSequence = true)
            token = null
            return
        }
        expireStale(now)
        if (!started) {
            if (!readyToStart(now)) return
            expected = pending.firstKey()
            started = true
        }
        if (now < holdUntil) return
        while (pcm.available < PCM_TARGET_SAMPLES) {
            val current = expected ?: break
            val packet = pending.remove(current)
            if (packet != null) {
                val lease = checkNotNull(packet.lease)
                if (!lease.valid) continue
                val info = checkNotNull(packet.info)
                val decoded =
                    try {
                        decoder.decode(packet.frame.encodedData, OpusPacketDecoder.MAX_FRAME_SIZE).also {
                            require(it.size == info.samples) { "Opus duration disagrees with decoded PCM" }
                        }
                    } catch (failure: RuntimeException) {
                        lease.release()
                        // JNI reports a corrupt Opus packet as IllegalArgumentException.
                        // Keep other queued frames and already decoded PCM for this talker.
                        if (failure !is IllegalArgumentException) throw failure
                        budget.stats.count(AudioReceiveCounter.DECODE_FAILURES)
                        resumeAfterDecodeFailure(current + 1)
                        continue
                    }
                for (index in 0 until minOf(fadeRemaining, decoded.size)) {
                    decoded[index] =
                        (decoded[index].toInt() * (ReceivePolicy.FADE_SAMPLES + 1 - fadeRemaining) / ReceivePolicy.FADE_SAMPLES).toShort()
                    fadeRemaining--
                }
                val adjustable = speech?.isContinuousSpeech(packet.frame.codec == VoiceCodec.OPUS_VOICE && !info.timingUncertain) == true
                pcm.add(decoded, lease, packet.transferredAt ?: packet.arrivalNanos, speech = adjustable)
                lastSamples = decoded.size
                decodedPacketCount?.incrementAndGet()
                expected = current + 1
                missingRun = 0
                concealedSamples = 0
                continue
            }
            val next = pending.firstEntry() ?: break
            val gap = next.key - current
            if (gap > MAX_CONCEALED_PACKETS || missingRun >= MAX_CONCEALED_PACKETS ||
                concealedSamples >= MAX_CONCEALED_SAMPLES
            ) {
                decoder.reset()
                speech?.markDiscontinuity()
                delay.discontinuity()
                budget.stats.count(AudioReceiveCounter.SEQUENCE_SKIPPED, gap)
                expected = next.key
                missingRun = 0
                concealedSamples = 0
                continue
            }
            if (speech?.waitForPacket(pcm, current, gap, now, policy.delayProfile.maxMs - activeTargetMs) == true) return
            if (pcm.available >= MIX_TICK_SAMPLES) break
            val extraDelay = speech?.extraDelayMs ?: 0
            if (policy.adaptive && pcm.available == 0 && nextTargetMs > activeTargetMs + extraDelay && rebufferedSequence != current) {
                activeTargetMs = minOf(policy.delayProfile.maxMs - extraDelay, activeTargetMs + ReceivePolicy.TARGET_STEP_MS)
                holdUntil = now + ReceivePolicy.TARGET_STEP_MS * MILLIS
                rebufferedSequence = current
                budget.stats.rebuffers.incrementAndGet()
                return
            }
            val concealSize = min(lastSamples, MAX_CONCEALED_SAMPLES - concealedSamples)
            val source = checkNotNull(next.value.lease)
            val lease = budget.conceal(source, concealSize, now)
            if (lease == null) {
                decoder.reset()
                speech?.markDiscontinuity()
                budget.stats.count(AudioReceiveCounter.SEQUENCE_SKIPPED, gap)
                expected = next.key
                continue
            }
            val info = checkNotNull(next.value.info)
            val confirmed = policy.confirmedPacketSamples
            val useFec =
                gap == 1L && confirmed != null && lastSamples == confirmed &&
                    info.samples == confirmed && info.hasFec && !info.timingUncertain && concealSize == confirmed &&
                    framingConfirmed && next.value.arrivalNanos <= now
            val concealed =
                try {
                    val result =
                        if (useFec) {
                            budget.stats.fecAttempts.incrementAndGet()
                            decoder.decodeFec(next.value.frame.encodedData, concealSize)
                        } else {
                            budget.stats.plcPackets.incrementAndGet()
                            decoder.decode(null, concealSize)
                        }
                    check(result.size == concealSize) { "Opus concealment duration mismatch" }
                    result
                } catch (failure: RuntimeException) {
                    lease.release()
                    if (useFec) {
                        budget.stats.fecFailures.incrementAndGet()
                        resumeAfterDecodeFailure(next.key)
                        continue
                    }
                    throw failure
                }
            pcm.add(concealed, lease, now, concealed = true)
            concealedSamples += concealSize
            missingRun++
            expected = current + 1
            delay.discontinuity()
        }
    }

    private fun resumeAfterDecodeFailure(nextSequence: Long) {
        decoder.reset()
        speech?.markDiscontinuity()
        expected = nextSequence
        missingRun = 0
        concealedSamples = 0
        fadeRemaining = ReceivePolicy.FADE_SAMPLES
        delay.discontinuity()
    }

    fun isFinishedTalkspurt(): Boolean = started && pending.isEmpty() && pcm.available == 0

    fun hasMedia(): Boolean = pending.isNotEmpty() || pcm.available > 0

    fun isActiveForPrefill(): Boolean = hasCurrentGeneration && (pcm.available > 0 || (started && pending.isNotEmpty()))

    fun hasPrefillTick(): Boolean = hasCurrentGeneration && pcm.hasDecodedSamples(MIX_TICK_SAMPLES)

    fun readPcm(maxSamples: Int): ShortArray {
        val adjustment = speech ?: return pcm.read(maxSamples, lastNow)
        if (!hasCurrentGeneration) return ShortArray(0)
        val samples = adjustment.read(pcm, maxSamples, lastNow)
        return if (hasCurrentGeneration) samples else ShortArray(0)
    }

    fun finishTalkspurt() {
        retiredBefore = expected
        reset(clearSequence = false)
    }

    override fun close() {
        pending.values.forEach { it.lease?.release() }
        pending.clear()
        pcm.clear()
        decoder.close()
    }

    private fun expireStale(now: Long) {
        val droppedPcm = pcm.dropExpired(now, ReceivePolicy.MAX_TALKER_MEDIA_AGE_NANOS)
        if (droppedPcm > 0) {
            speech?.markDiscontinuity()
            resetDroppedPcmSamples += droppedPcm
            fadeRemaining = ReceivePolicy.FADE_SAMPLES
        }
        var droppedPending = 0
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val queued = iterator.next().value
            val ageExpired = now - queued.arrivalNanos > ReceivePolicy.MAX_TALKER_MEDIA_AGE_NANOS
            if (ageExpired || queued.lease?.valid != true) {
                iterator.remove()
                queued.lease?.release()
                droppedPending++
                if (ageExpired) budget.stats.stalePackets.incrementAndGet()
            }
        }
        if (droppedPending == 0) return
        speech?.markDiscontinuity()
        if (pending.isEmpty()) {
            if (pcm.available == 0) reset(clearSequence = false)
            return
        }
        val nextKey = pending.firstKey()
        expected?.let { current ->
            if (nextKey > current) {
                decoder.reset()
                delay.discontinuity()
                budget.stats.count(AudioReceiveCounter.SEQUENCE_SKIPPED, nextKey - current)
                expected = nextKey
                missingRun = 0
                concealedSamples = 0
                fadeRemaining = ReceivePolicy.FADE_SAMPLES
            }
        }
        if (!started) {
            firstArrival = pending.values.minOfOrNull { it.arrivalNanos }
        }
    }

    private fun reset(clearSequence: Boolean) {
        decoder.reset()
        speech?.reset()
        pending.values.forEach { it.lease?.release() }
        pending.clear()
        resetDroppedPcmSamples += pcm.clear()
        expected = null
        firstArrival = null
        started = false
        missingRun = 0
        concealedSamples = 0
        lastSamples = DEFAULT_PACKET_SAMPLES
        holdUntil = 0
        rebufferedSequence = null
        activeTargetMs = delay.targetMs
        framingConfirmed = policy.confirmedPacketSamples != null
        delay.discontinuity()
        if (clearSequence) {
            sequence.reset()
            retiredBefore = null
        }
    }

    companion object {
        internal const val MIX_TICK_SAMPLES = 480
        internal const val DEFAULT_PACKET_SAMPLES = 960
        internal const val PCM_TARGET_SAMPLES = 2_880
        internal const val MAX_CONCEALED_PACKETS = 3
        internal const val MAX_CONCEALED_SAMPLES = ReceivePolicy.MAX_PLC_SAMPLES
        internal const val MAX_FORWARD_PACKET_GAP = 64
        private const val MILLIS = 1_000_000L
    }
}
