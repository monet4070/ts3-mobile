package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class WeakNetworkPlaybackTest {
    @Test fun compareBufferTargetsWithRealOpusOnTheSamePacketTraces() {
        val packets = encodeSpeechLikeSignal()
        val fixed = Settings("fixed60", ReceivePolicy(adaptive = false))
        val balanced = Settings("balanced", ReceivePolicy())
        val stability = Settings("stable", ReceivePolicy(delayProfile = ReceiveDelayProfile.STABILITY))
        val dynamic = Settings("dynamic", PlaybackComparison.DYNAMIC.receivePolicy(ReceiveDelayProfile.STABILITY))
        val deep = Settings("fixed130", PlaybackComparison.FIXED_130.receivePolicy(ReceiveDelayProfile.STABILITY))
        val settings = listOf(fixed, balanced, stability, dynamic, deep)
        val scenarios =
            listOf(
                Scenario("clean"),
                Scenario("one-late75", delay = { if (it == 35) 75 else 0 }),
                Scenario("midcall-jitter", delay = { if (it in 60..159) (it * 37) % 131 else 0 }),
                Scenario("reorder-loss5", jitterMs = 95, lossPercent = 5, duplicate = true),
                Scenario("bursts", dropPacket = { it % 50 in 20..22 }),
                Scenario("outage300", dropPacket = { it in 70..84 }),
            )
        val results =
            scenarios.associate { scenario ->
                val arrivals = scenario.trace(packets)
                scenario.name to
                    settings.associateWith { setting ->
                        replayWeakNetworkTrace(arrivals, setting.policy).also { result ->
                            println("WEAK_NET ${scenario.name}/${setting.name}: ${result.metrics}")
                            assertEquals(0L, result.metrics.budgetResets)
                            assertTrue(result.metrics.peakExtraSamples <= 1_920)
                            assertTrue(result.metrics.normalFrames <= arrivals.distinctBy { it.frame.packetId }.size)
                        }.metrics
                    }
            }
        val clean = results.getValue("clean")
        assertEquals(listOf(60L, 60L, 90L, 90L, 130L), settings.map { clean.getValue(it).startupMs })
        clean.values.forEach {
            assertEquals(packets.size.toLong(), it.normalFrames)
            assertEquals(0L, it.plcFrames)
            assertEquals(0L, it.gapMs)
            assertEquals(0L, it.expandedSamples + it.compressedSamples)
        }
        val delayed = results.getValue("one-late75")
        assertEquals(1L, delayed.getValue(fixed).lateFrames)
        assertEquals(packets.size.toLong(), delayed.getValue(stability).normalFrames)
        val jitter = results.getValue("midcall-jitter")
        assertTrue(jitter.getValue(deep).normalFrames > jitter.getValue(stability).normalFrames)
        assertTrue(jitter.getValue(dynamic).expandedSamples > 0)
        assertTrue(jitter.getValue(dynamic).compressedSamples > 0)
        assertTrue(jitter.getValue(dynamic).normalFrames > jitter.getValue(stability).normalFrames)
        assertTrue(jitter.getValue(dynamic).gapMs <= jitter.getValue(stability).gapMs)
        assertTrue(jitter.getValue(dynamic).expandedSamples - jitter.getValue(dynamic).compressedSamples < 480)
        val bursts = results.getValue("bursts")
        assertEquals(bursts.getValue(stability).normalFrames, bursts.getValue(deep).normalFrames)
        assertEquals(bursts.getValue(stability).plcFrames, bursts.getValue(deep).plcFrames)
        assertTrue(results.getValue("outage300").values.all { it.gapMs > 0 })
    }

    @Test fun musicAndGenerationResetDoNotReuseSpeechPreviews() {
        val packets = encodeSpeechLikeSignal()
        val arrivals = Scenario("near-deadline", delay = { if (it == 35) 95 else 0 }).trace(packets)
        val baseline = ReceivePolicy(delayProfile = ReceiveDelayProfile.STABILITY)
        val dynamic = baseline.copy(dynamicSpeechPlayout = true)
        val music = arrivals.map { it.copy(frame = it.frame.copy(codec = VoiceCodec.OPUS_MUSIC)) }
        val reference = replayWeakNetworkTrace(music, baseline)
        val adjusted = replayWeakNetworkTrace(music, dynamic)
        assertEquals(reference.metrics, adjusted.metrics)
        assertEquals(reference.submittedPcm, adjusted.submittedPcm)

        val budget = ReceiveMediaBudget()
        TalkerJitterPipeline(policy = dynamic, budget = budget).use { stream ->
            stream.offer(arrivals[0])
            stream.fillPcm(90 * MS)
            budget.invalidate(arrivals[0].frame.clientId)
            assertTrue(stream.readPcm(TalkerJitterPipeline.MIX_TICK_SAMPLES).isEmpty())
        }
    }

    private data class Settings(val name: String, val policy: ReceivePolicy)

    private data class Scenario(
        val name: String,
        val jitterMs: Int = 0,
        val lossPercent: Int = 0,
        val duplicate: Boolean = false,
        val delay: (Int) -> Int = { 0 },
        val dropPacket: (Int) -> Boolean = { false },
    ) {
        fun trace(packets: List<ByteArray>): List<QueuedFrame> {
            val random = Random(23_711)
            return buildList<QueuedFrame> {
                packets.forEachIndexed { index, packet ->
                    val lost = random.nextInt(100) < lossPercent
                    val jitter = random.nextInt(jitterMs + 1)
                    if (lost || dropPacket(index)) return@forEachIndexed
                    val arrival = weakNetworkFrame(65_500 + index, packet, 20L * index + jitter + delay(index))
                    add(arrival)
                    if (duplicate && index % 13 == 0) add(arrival.copy(arrivalNanos = arrival.arrivalNanos + 3 * MS))
                }
            }.sortedBy { it.arrivalNanos }
        }
    }

    private fun encodeSpeechLikeSignal(): List<ByteArray> =
        NativeOpusEncoder().use { encoder ->
            List(240) { packet ->
                encoder.encode(
                    ShortArray(960) { sample ->
                        val seconds = (packet * 960 + sample) / 48_000.0
                        val envelope = 0.65 + 0.25 * sin(2 * PI * 4 * seconds)
                        val pitch = 2 * PI * (171 * seconds + 0.8 * sin(2 * PI * 2 * seconds))
                        (envelope * (8_000 * sin(pitch) + 2_000 * sin(3 * pitch))).toInt().toShort()
                    },
                )
            }
        }
}

internal data class WeakNetworkMetrics(
    val startupMs: Long,
    val normalFrames: Long,
    val plcFrames: Long,
    val lateFrames: Long,
    val fecDecodes: Long,
    val skippedFrames: Long,
    val gapMs: Long,
    val budgetResets: Long,
    val expandedSamples: Long,
    val compressedSamples: Long,
    val peakExtraSamples: Long,
)

internal data class WeakNetworkTrial(val metrics: WeakNetworkMetrics, val submittedPcm: List<Short>)

internal fun weakNetworkFrame(
    sequence: Int,
    packet: ByteArray,
    arrivalMs: Long,
): QueuedFrame = QueuedFrame(VoiceFrame(1, sequence and 0xffff, VoiceCodec.OPUS_VOICE, packet, false), arrivalMs * MS)

internal fun replayWeakNetworkTrace(
    arrivals: List<QueuedFrame>,
    policy: ReceivePolicy,
    minimumStartMs: Long = 0,
): WeakNetworkTrial {
    val queue = VoiceReceiveQueue()
    val stats = queue.budget.stats
    val normalFrames = AtomicLong()
    val firstArrival = arrivals.first().arrivalNanos
    var firstPcm: Long? = null
    var previousPcmAt: Long? = null
    var gapMs = 0L
    var peakExtraSamples = 0L
    val submitted = mutableListOf<Short>()
    TalkerJitterPipeline(normalFrames, policy = policy, budget = queue.budget).use { stream ->
        var cursor = 0
        for (now in 0L..arrivals.last().arrivalNanos / MS + 700 step 10L) {
            val tick = now * MS
            while (cursor < arrivals.size && arrivals[cursor].arrivalNanos <= tick) queue.offer(arrivals[cursor++], tick)
            while (true) stream.offer(queue.poll(tick) ?: break)
            if (tick < firstArrival + minimumStartMs * MS) continue
            stream.fillPcm(tick)
            val pcm = stream.readPcm(TalkerJitterPipeline.MIX_TICK_SAMPLES)
            peakExtraSamples = maxOf(peakExtraSamples, stats.expandedSpeechSamples.get() - stats.compressedSpeechSamples.get())
            if (pcm.isEmpty()) continue
            if (firstPcm == null) firstPcm = tick
            previousPcmAt?.let { gapMs += (tick - it) / MS - 10 }
            previousPcmAt = tick
            submitted.addAll(pcm.toList())
        }
        assertEquals(arrivals.size, cursor)
        assertEquals(0L, stats.invalidPackets.get())
        assertEquals(0L, stats.fecFailures.get())
    }
    return WeakNetworkTrial(
        WeakNetworkMetrics(
            (checkNotNull(firstPcm) - firstArrival) / MS,
            normalFrames.get(),
            stats.plcPackets.get(),
            stats.latePackets.get(),
            stats.fecAttempts.get(),
            stats.counters().getValue(AudioReceiveCounter.SEQUENCE_SKIPPED),
            gapMs,
            stats.budgetResets.get(),
            stats.expandedSpeechSamples.get(),
            stats.compressedSpeechSamples.get(),
            peakExtraSamples,
        ),
        submitted,
    )
}

private const val MS = 1_000_000L
