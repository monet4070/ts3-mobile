package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackPrefillTest {
    @Test fun targetWritesTwoRealTicksWithoutDelayingStartupOrAddingSilence() {
        val baseline = play(prefill = false)
        val candidate = play(prefill = true)
        assertEquals(480, baseline.firstTickFrames)
        assertEquals(960, candidate.firstTickFrames)
        assertEquals(listOf(960L), candidate.reached)
        assertEquals(emptyList<Long>(), baseline.reached)
        assertEquals(List(960) { 3.toShort() } + List(960) { 7.toShort() }, candidate.samples)
        assertEquals(baseline.samples, candidate.samples)
    }

    @Test fun candidateDoesNotCreateAFillBlockForShortInputOrDuringARouteBlock() {
        val short = play(prefill = true, samples = 480, secondPacket = false)
        assertEquals(480, short.firstTickFrames)
        assertEquals(List(480) { 3.toShort() }, short.samples)
        assertEquals(emptyList<Long>(), short.reached)

        val blocked = play(prefill = true, routeReady = false)
        assertEquals(0, blocked.firstTickFrames)
        assertEquals(emptyList<Short>(), blocked.samples)
    }

    @Test fun decodedWatermarkDoesNotLookAcrossConcealedPcmOrInvalidLeases() {
        val budget = ReceiveMediaBudget()
        val pcm = ReceivePcmBuffer(budget.stats)
        pcm.add(ShortArray(120), checkNotNull(budget.reserve(1, 120, 1, 0)), 0)
        pcm.add(ShortArray(480), checkNotNull(budget.reserve(1, 480, 1, 0)), 0, concealed = true)
        pcm.add(ShortArray(960), checkNotNull(budget.reserve(1, 960, 1, 0)), 0)
        assertFalse(pcm.hasDecodedSamples(480))
        pcm.read(600, 0)
        budget.invalidate(1)
        assertFalse(pcm.hasDecodedSamples(480))
    }

    @Test fun idleTalkerDoesNotBlockPrefillForAnotherSpeaker() {
        val queue = VoiceReceiveQueue({ OpusPacketInfo(960) })
        val outputs = mutableListOf<FakePlaybackOutput>()
        val reached = mutableListOf<Long>()
        queue.budget.stats.observer =
            object : AudioDiagnosticsObserver {
                override fun onStarted(snapshot: AudioReceiveDiagnostics) = Unit

                override fun onEvent(
                    kind: AudioDiagnosticEventKind,
                    value: Long,
                ) {
                    if (kind == AudioDiagnosticEventKind.OUTPUT_PREFILL_REACHED) reached += value
                }

                override fun onStopped(snapshot: AudioReceiveDiagnostics) = Unit
            }
        val streams = PlaybackStreams(queue, mutableSetOf(), emptyMap()) { PacketDecoder(960) }
        PlaybackSession(queue, streams, { FakePlaybackOutput().also { outputs += it } }, prefillOutput = true).use { session ->
            // Speaker 2 finishes a short burst and remains idle inside the 2s talker retention window.
            queue.offer(QueuedFrame(VoiceFrame(2, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(5), false), 0L))
            for (time in 60_000_000L..160_000_000L step 10_000_000L) {
                outputs.lastOrNull()?.let { it.playbackHead += minOf(480, it.acceptedFrames - it.playbackHead) }
                session.tick(time)
            }
            assertEquals(PlaybackStatus.BUFFERING, session.status)
            assertEquals(1, outputs.size)

            // Speaker 1 starts speaking while Speaker 2 is still retained as idle.
            queue.offer(QueuedFrame(VoiceFrame(1, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(3), false), 300_000_000L))
            queue.offer(QueuedFrame(VoiceFrame(1, 1, VoiceCodec.OPUS_VOICE, byteArrayOf(7), false), 320_000_000L))
            session.tick(360_000_000L)
            assertEquals(2, outputs.size)
            val speaker1Output = outputs.last()
            assertEquals(960L, speaker1Output.acceptedFrames)
            assertEquals(listOf(960L, 960L), reached)
            for (time in 370_000_000L..440_000_000L step 10_000_000L) {
                speaker1Output.playbackHead += minOf(480, speaker1Output.acceptedFrames - speaker1Output.playbackHead)
                session.tick(time)
            }
            assertEquals(List(960) { 3.toShort() } + List(960) { 7.toShort() }, speaker1Output.accepted)
        }
    }

    @Test fun activeTalkerWithoutAFullDecodedTickSkipsPrefillForAllSpeakers() {
        val queue = VoiceReceiveQueue({ OpusPacketInfo(it[1].toInt() * 120) })
        val streams = PlaybackStreams(queue, mutableSetOf(), emptyMap()) { VariablePacketDecoder() }
        streams.use {
            // Speaker 1 has 960 decoded samples (2 ticks); Speaker 2 has 720 samples (only 240 left after first tick).
            queue.offer(QueuedFrame(VoiceFrame(1, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(3, 8), false), 0L))
            queue.offer(QueuedFrame(VoiceFrame(2, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(5, 6), false), 0L))
            streams.drainAvailable(4, 60_000_000L)
            val first = checkNotNull(streams.mix(60_000_000L))
            assertEquals(480, first.size)
            assertNull(streams.mixPrefill())
        }
    }

    @Test fun midPrefillInvalidationDoesNotDropSamplesAlreadyReadFromAnotherSpeaker() {
        val queue = VoiceReceiveQueue({ OpusPacketInfo(960) })
        var invalidateSpeaker2OnRead = false
        val gains =
            object : AbstractMap<Int, Float>() {
                override val entries: Set<Map.Entry<Int, Float>> = emptySet()

                override fun get(key: Int): Float? {
                    if (invalidateSpeaker2OnRead && key == 1) {
                        invalidateSpeaker2OnRead = false
                        queue.budget.invalidate(2)
                    }
                    return null
                }
            }
        val streams = PlaybackStreams(queue, mutableSetOf(), gains) { PacketDecoder(960) }
        streams.use {
            queue.offer(QueuedFrame(VoiceFrame(1, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(3), false), 0L))
            queue.offer(QueuedFrame(VoiceFrame(2, 0, VoiceCodec.OPUS_VOICE, byteArrayOf(5), false), 0L))
            streams.drainAvailable(4, 60_000_000L)
            val first = checkNotNull(streams.mix(60_000_000L))
            assertEquals(List(480) { 8.toShort() }, first.toList())

            invalidateSpeaker2OnRead = true
            val prefilled = checkNotNull(streams.mixPrefill())
            assertEquals(List(480) { 3.toShort() }, prefilled.toList())
            assertNull(streams.mix(70_000_000L))
        }
    }

    private fun play(
        prefill: Boolean,
        samples: Int = 960,
        secondPacket: Boolean = true,
        routeReady: Boolean = true,
    ): Result {
        val queue = VoiceReceiveQueue({ OpusPacketInfo(samples) })
        val output = FakePlaybackOutput().apply { this.routeReady = routeReady }
        val reached = mutableListOf<Long>()
        queue.budget.stats.observer =
            object : AudioDiagnosticsObserver {
                override fun onStarted(snapshot: AudioReceiveDiagnostics) = Unit

                override fun onEvent(
                    kind: AudioDiagnosticEventKind,
                    value: Long,
                ) {
                    if (kind == AudioDiagnosticEventKind.OUTPUT_PREFILL_REACHED) reached += value
                }

                override fun onStopped(snapshot: AudioReceiveDiagnostics) = Unit
            }

        fun offer(
            id: Int,
            sample: Byte,
        ) {
            queue.offer(QueuedFrame(VoiceFrame(1, id, VoiceCodec.OPUS_VOICE, byteArrayOf(sample), false), id * 20_000_000L))
        }

        val streams = PlaybackStreams(queue, mutableSetOf(), emptyMap()) { PacketDecoder(samples) }
        PlaybackSession(queue, streams, { output }, prefillOutput = prefill).use { session ->
            offer(0, 3)
            if (secondPacket) offer(1, 7)
            session.tick(60_000_000L)
            val first = output.acceptedFrames.toInt()
            for (time in 70_000_000L..160_000_000L step 10_000_000L) {
                output.playbackHead += minOf(480, output.acceptedFrames - output.playbackHead)
                session.tick(time)
            }
            return Result(first, output.accepted, reached)
        }
    }

    private data class Result(val firstTickFrames: Int, val samples: List<Short>, val reached: List<Long>)

    private class PacketDecoder(private val samples: Int) : OpusPacketDecoder {
        override fun packetInfo(packet: ByteArray) = OpusPacketInfo(samples)

        override fun decodeFec(
            packet: ByteArray,
            frameSize: Int,
        ): ShortArray = error("No FEC in this fixture")

        override fun decode(
            packet: ByteArray?,
            frameSize: Int,
        ) = ShortArray(samples) { packet?.single()?.toShort() ?: 0 }

        override fun reset() = Unit

        override fun close() = Unit
    }

    private class VariablePacketDecoder : OpusPacketDecoder {
        override fun packetInfo(packet: ByteArray) = OpusPacketInfo(packet[1].toInt() * 120)

        override fun decodeFec(
            packet: ByteArray,
            frameSize: Int,
        ): ShortArray = error("No FEC in this fixture")

        override fun decode(
            packet: ByteArray?,
            frameSize: Int,
        ): ShortArray {
            val bytes = checkNotNull(packet)
            return ShortArray(bytes[1].toInt() * 120) { bytes[0].toShort() }
        }

        override fun reset() = Unit

        override fun close() = Unit
    }
}
