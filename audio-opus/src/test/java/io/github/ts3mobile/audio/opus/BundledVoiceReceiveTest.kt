package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * Step 2 & 3 audio-layer regression coverage for unpacked legacy Opus Voice bundles.
 * Keeps existing admission, deduplication, reordering, concealment, and skip-cap rules unchanged.
 */
class BundledVoiceReceiveTest {
    @Test fun duplicateReorderedDelayedLostBundlesAndPttRestartMatchPerSegmentReference() {
        // Build a stream with:
        // - N=2/N=3/N=4 unpacked bursts across 16-bit wrap, duplicate bundle, out-of-order bundle,
        //   2-segment loss, late arrival of lost bundle, and 4-segment loss (hitting skip cap).
        val bundles =
            listOf(
                // Initial N=2 bundle (65535, 0) arriving at 40 ms
                BundleBurst(65535, 2, 40),
                // Duplicate of the same N=2 bundle at 45 ms -> dropped by queue deduplication
                BundleBurst(65535, 2, 45),
                // Out-of-order: N=2 bundle (3, 4) arrives at 100 ms before N=2 bundle (1, 2) at 110 ms
                BundleBurst(3, 2, 100),
                BundleBurst(1, 2, 110),
                // N=2 bundle (5, 6) lost -> 2 PLCs when N=3 bundle (7, 8, 9) arrives at 200 ms
                BundleBurst(7, 3, 200),
                // Late arrival of previously lost (5, 6) at 340 ms after playout moved past 7 -> LATE
                BundleBurst(5, 2, 340),
                // N=4 bundle (10, 11, 12, 13) lost -> gap=4 > MAX_CONCEALED_PACKETS -> SEQUENCE_SKIPPED=4
                BundleBurst(14, 2, 360),
            )
        val unpackedDeliveries =
            bundles.flatMap { burst ->
                List(burst.count) { offset -> Delivery((burst.startSeq + offset) and 0xffff, burst.arrivalMs) }
            }
        // Independently constructed per-segment reference with identical lost positions and arrival timestamps.
        val perSegmentReference =
            listOf(
                Delivery(65535, 40),
                Delivery(0, 40),
                Delivery(65535, 45),
                Delivery(0, 45),
                Delivery(3, 100),
                Delivery(4, 100),
                Delivery(1, 110),
                Delivery(2, 110),
                Delivery(7, 200),
                Delivery(8, 200),
                Delivery(9, 200),
                Delivery(5, 340),
                Delivery(6, 340),
                Delivery(14, 360),
                Delivery(15, 360),
            )

        val actual = runTrace(unpackedDeliveries, ReceiveDelayProfile.STABILITY)
        val reference = runTrace(perSegmentReference, ReceiveDelayProfile.STABILITY)

        assertEquals(reference.decodedIds, actual.decodedIds)
        assertEquals(reference.counters, actual.counters)
        assertEquals(2L, actual.counters[AudioReceiveCounter.DUPLICATES])
        assertEquals(2L, actual.counters[AudioReceiveCounter.LATE])
        assertEquals(2L, actual.counters[AudioReceiveCounter.PLC])
        assertEquals(4L, actual.counters[AudioReceiveCounter.SEQUENCE_SKIPPED])
        assertEquals(0L, actual.counters[AudioReceiveCounter.BUDGET_RESETS])
        assertEquals(0L, actual.counters[AudioReceiveCounter.DECODE_FAILURES])
        assertEquals(listOf(65535, 0, 1, 2, 3, 4, 7, 8, 9, 14, 15), actual.decodedIds)
    }

    @Test fun fourSegmentBundleLossHitsExistingSkipCapWithoutForcingFourPlcFrames() {
        val deliveries =
            listOf(
                Delivery(10, 20L),
                Delivery(11, 40L),
                // 12, 13, 14, 15 lost as a single N=4 bundle; 16, 17 arrive at 160 ms
                Delivery(16, 160L),
                Delivery(17, 160L),
            )
        val result = runTrace(deliveries, ReceiveDelayProfile.BALANCED)
        assertEquals(listOf(10, 11, 16, 17), result.decodedIds)
        assertEquals(0L, result.counters[AudioReceiveCounter.PLC])
        assertEquals(4L, result.counters[AudioReceiveCounter.SEQUENCE_SKIPPED])
    }

    @Test fun pttRestartAfterFinishedTalkspurtPlaysSecondTalkspurtCleanly() {
        val queue = VoiceReceiveQueue(inspect = { OpusPacketInfo(960) })
        val decoded = mutableListOf<Int>()
        val decoder = recordingDecoder(decoded)
        val policy = ReceivePolicy(adaptive = true, delayProfile = ReceiveDelayProfile.BALANCED)
        TalkerJitterPipeline(decoderFactory = { decoder }, policy = policy, budget = queue.budget).use { pipeline ->
            // Talkspurt 1: N=3 bundle at seq 100..102
            for (seq in 100..102) {
                assertTrue(queue.offer(queued(1, seq, 60L * MS, seq), 60L * MS))
            }
            for (ms in 60L..320L step 10L) {
                val now = ms * MS
                while (true) {
                    val next = queue.poll(now) ?: break
                    pipeline.offer(next)
                }
                pipeline.fillPcm(now)
                pipeline.readPcm(480)
            }
            assertTrue(pipeline.isFinishedTalkspurt())
            pipeline.finishTalkspurt()

            // Talkspurt 2: PTT pressed again at 600 ms with seq 103..106 (N=4 bundle)
            for (seq in 103..106) {
                assertTrue(queue.offer(queued(1, seq, 600L * MS, seq), 600L * MS))
            }
            for (ms in 600L..900L step 10L) {
                val now = ms * MS
                while (true) {
                    val next = queue.poll(now) ?: break
                    pipeline.offer(next)
                }
                pipeline.fillPcm(now)
                pipeline.readPcm(480)
            }
            assertEquals(listOf(100, 101, 102, 103, 104, 105, 106), decoded)
            val counters = queue.budget.stats.counters()
            assertEquals(0L, counters[AudioReceiveCounter.PLC])
            assertEquals(0L, counters[AudioReceiveCounter.DUPLICATES])
            assertEquals(0L, counters[AudioReceiveCounter.LATE])
            assertEquals(0L, counters[AudioReceiveCounter.BUDGET_RESETS])
        }
    }

    @Test fun syntheticAmbiguousFalseSplitProducesDetectableDuplicateOverlapOnNextSequence() {
        val queue = VoiceReceiveQueue(inspect = { OpusPacketInfo(960) })
        // Suppose packet S=10 was falsely split into (10, 11); next real packet arrives with S=11.
        assertTrue(queue.offer(queued(1, 10, 20L * MS, 10), 20L * MS))
        assertTrue(queue.offer(queued(1, 11, 20L * MS, 11), 20L * MS))
        assertFalse(queue.offer(queued(1, 11, 40L * MS, 12), 40L * MS))
        assertTrue(queue.offer(queued(1, 12, 60L * MS, 13), 60L * MS))
        assertEquals(1L, queue.budget.stats.counters()[AudioReceiveCounter.DUPLICATES])
        assertEquals(3L, queue.budget.stats.counters()[AudioReceiveCounter.ACCEPTED])
    }

    @Test fun burstyMultiTalkspurtAndTwoTalkersStayBoundedAcrossBalancedAndStabilityProfiles() {
        for (profile in listOf(ReceiveDelayProfile.BALANCED, ReceiveDelayProfile.STABILITY)) {
            for (bundleSize in listOf(2, 3, 4)) {
                val queue = VoiceReceiveQueue(inspect = { OpusPacketInfo(960) })
                val policy = ReceivePolicy(adaptive = true, delayProfile = profile)
                val decodedA = AtomicLong()
                val decodedB = AtomicLong()
                val idsA = mutableListOf<Int>()
                val idsB = mutableListOf<Int>()
                TalkerJitterPipeline(decodedA, { recordingDecoder(idsA) }, policy, queue.budget).use { pipeA ->
                    TalkerJitterPipeline(decodedB, { recordingDecoder(idsB) }, policy, queue.budget).use { pipeB ->
                        val frames = mutableListOf<QueuedFrame>()
                        var seqA = 1
                        var seqB = 500
                        var timeMs = 0L
                        // Two talkspurts separated by a 500 ms pause; each talkspurt has 24 frames (480 ms) in N-bundles.
                        repeat(2) {
                            repeat(24 / bundleSize) {
                                timeMs += bundleSize * 20L
                                repeat(bundleSize) {
                                    frames += queued(1, seqA, timeMs * MS, seqA)
                                    frames += queued(2, seqB, (timeMs + 5L) * MS, seqB)
                                    seqA++
                                    seqB++
                                }
                            }
                            timeMs += 500L
                        }
                        frames.sortBy { it.arrivalNanos }
                        var cursor = 0
                        var startupMsA: Long? = null
                        val endMs = timeMs + 600L
                        for (ms in 0L..endMs step 10L) {
                            val now = ms * MS
                            while (cursor < frames.size && frames[cursor].arrivalNanos <= now) {
                                assertTrue(queue.offer(frames[cursor++], now))
                            }
                            while (true) {
                                val next = queue.poll(now) ?: break
                                if (next.frame.clientId == 1) pipeA.offer(next) else pipeB.offer(next)
                            }
                            pipeA.fillPcm(now)
                            pipeB.fillPcm(now)
                            val pcmA = pipeA.readPcm(480)
                            if (startupMsA == null && pcmA.isNotEmpty()) startupMsA = ms
                            pipeB.readPcm(480)
                            if (pipeA.isFinishedTalkspurt()) pipeA.finishTalkspurt()
                            if (pipeB.isFinishedTalkspurt()) pipeB.finishTalkspurt()
                        }
                        assertEquals(48L, decodedA.get())
                        assertEquals(48L, decodedB.get())
                        assertTrue("Expected startup for $profile N=$bundleSize", startupMsA != null)
                        assertTrue(pipeA.nextTargetMs in profile.minMs..profile.maxMs)
                        val counters = queue.budget.stats.counters()
                        val peaks = queue.budget.stats.takePeaks()
                        assertEquals(0L, counters[AudioReceiveCounter.BUDGET_RESETS])
                        assertEquals(0L, counters[AudioReceiveCounter.INVALID])
                        assertEquals(0L, counters[AudioReceiveCounter.DECODE_FAILURES])
                        assertTrue((peaks[AudioReceivePeak.INPUT_QUEUE_PACKETS] ?: 0L) <= ReceivePolicy.MAX_INPUT_PACKETS)
                    }
                }
            }
        }
    }

    private data class BundleBurst(val startSeq: Int, val count: Int, val arrivalMs: Long)

    private data class Delivery(val seq: Int, val arrivalMs: Long)

    private data class TraceResult(
        val decodedIds: List<Int>,
        val counters: Map<AudioReceiveCounter, Long>,
    )

    private fun runTrace(
        deliveries: List<Delivery>,
        profile: ReceiveDelayProfile,
    ): TraceResult {
        val queue = VoiceReceiveQueue(inspect = { OpusPacketInfo(960) })
        val decoded = mutableListOf<Int>()
        val policy = ReceivePolicy(adaptive = true, delayProfile = profile)
        TalkerJitterPipeline(decoderFactory = { recordingDecoder(decoded) }, policy = policy, budget = queue.budget).use { pipeline ->
            var cursor = 0
            val maxMs = (deliveries.maxOfOrNull { it.arrivalMs } ?: 0L) + 400L
            for (ms in 0L..maxMs step 10L) {
                val now = ms * MS
                while (cursor < deliveries.size && deliveries[cursor].arrivalMs <= ms) {
                    val item = deliveries[cursor++]
                    queue.offer(queued(1, item.seq, item.arrivalMs * MS, item.seq), now)
                }
                while (true) {
                    val next = queue.poll(now) ?: break
                    pipeline.offer(next)
                }
                pipeline.fillPcm(now)
                pipeline.readPcm(480)
            }
        }
        return TraceResult(decoded, queue.budget.stats.counters())
    }

    private fun recordingDecoder(decoded: MutableList<Int>) =
        object : OpusPacketDecoder {
            override fun packetInfo(packet: ByteArray) = OpusPacketInfo(960)

            override fun decodeFec(
                packet: ByteArray,
                frameSize: Int,
            ) = error("no FEC")

            override fun decode(
                packet: ByteArray?,
                frameSize: Int,
            ): ShortArray {
                if (packet != null) {
                    val seq = ((packet[1].toInt() and 0xff) shl 8) or (packet[2].toInt() and 0xff)
                    decoded += seq
                }
                return ShortArray(if (packet == null) frameSize else 960) { 10 }
            }

            override fun reset() = Unit

            override fun close() = Unit
        }

    private fun queued(
        clientId: Int,
        sequence: Int,
        arrivalNanos: Long,
        tag: Int,
    ): QueuedFrame {
        val bytes = byteArrayOf(0x48, ((sequence ushr 8) and 0xff).toByte(), (sequence and 0xff).toByte(), tag.toByte())
        return QueuedFrame(VoiceFrame(clientId, sequence, VoiceCodec.OPUS_VOICE, bytes, false), arrivalNanos)
    }

    private companion object {
        const val MS = 1_000_000L
    }
}
