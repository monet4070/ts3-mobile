package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import io.github.ts3mobile.protocol.VoiceCodec
import io.github.ts3mobile.protocol.VoiceFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** This fixture only writes synthetic markers to memory. No Android audio service is involved. */
class ProtectedPlaybackSessionTest {
    private val guard = BluetoothPlaybackGuard().apply { select(7, requireBluetooth = true) }
    private val queue = VoiceReceiveQueue({ OpusPacketInfo(960) })
    private val tracks = mutableListOf<FakePlaybackOutput>()
    private var device: Int? = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    private var nowMs = 0L
    private var muted = false
    private var firstWrite = 137
    private var nextDevice: Int? = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private var sequence = 0
    private val session =
        PlaybackSession(
            queue,
            PlaybackStreams(queue, mutableSetOf(), emptyMap()) { Decoder() },
            ::createOutput,
            canWrite = { !muted },
            clockNanos = { nowMs * MS },
        )

    private fun createOutput(): PlaybackOutput {
        assertTrue(tracks.all { it.closed })
        val sink = FakePlaybackOutput().also(tracks::add)
        if (tracks.size == 1) sink.writeResults.add(firstWrite)
        val controller =
            PlaybackRouteController(
                routeGuard = guard,
                clockMs = { nowMs },
                readRoutedDevice = { device?.let { RoutedOutput(it, 7) } },
                setTrackVolume = {},
                onUnsafeRoute = { muted = true },
            )
        return object : PlaybackOutput by sink {
            override val routeReady get() = controller.isRouteReady()
            override val routedKind get() = controller.routedKind
            override val prefillFrames = 1920

            override fun write(
                samples: ShortArray,
                offset: Int,
                count: Int,
            ): Int =
                controller.writeGuarded {
                    sink.write(samples, offset, count).also {
                        if (tracks.size == 1 && sink.writeCalls == 1) device = nextDevice
                    }
                }

            override fun discard() = controller.discard(sink::discard)

            override fun close() = controller.close({}, sink::close)
        }
    }

    private fun tick(
        time: Long,
        marker: Byte? = null,
    ) {
        nowMs = time
        if (marker != null) {
            val frame = VoiceFrame(1, sequence++, VoiceCodec.OPUS_VOICE, byteArrayOf(marker), false)
            assertTrue(queue.offer(QueuedFrame(frame, time * MS)))
        }
        session.tick(time * MS)
    }

    private fun start() {
        tick(0, 1)
        tick(20, 1)
        tick(40, 1)
        tick(60)
    }

    @Test fun speakerFallbackDuringAPartialWriteBlocksTheRemainder() {
        session.use {
            start()
            assertTrue(muted)
            assertEquals(137L, tracks.single().acceptedFrames)
            assertEquals(1, tracks.single().writeCalls)
            assertEquals(137L, queue.budget.stats.counters().getValue(AudioReceiveCounter.OUTPUT_SAMPLES))
        }
    }

    @Test fun speakerFallbackDuringPrefillBlocksTheNextBlock() {
        firstWrite = 480
        session.use {
            start()
            assertTrue(muted)
            assertEquals(480L, tracks.single().acceptedFrames)
            assertEquals(1, tracks.single().writeCalls)
        }
    }

    @Test fun transientUnknownRouteRetiresThePartialFrameAndOnlyNewSpeechCanRestart() {
        nextDevice = null
        session.use {
            start()
            val old = tracks.single()
            assertFalse(muted)
            assertEquals(137L, old.acceptedFrames)
            device = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            tick(70)
            assertTrue(old.closed)
            assertEquals(1, old.writeCalls)
            assertEquals(PlaybackStatus.BUFFERING, session.status)
            assertEquals(0, queue.budget.samples(1))
            tick(140)
            assertEquals(1, tracks.size)
            tick(160, 2)
            tick(220)
            assertEquals(2, tracks.size)
            assertTrue(tracks.last().accepted.any { it > 2000 })
            assertFalse(muted)
            assertEquals(0L, queue.budget.stats.outputFailures.get())
        }
    }

    private class Decoder : OpusPacketDecoder {
        override fun packetInfo(packet: ByteArray) = OpusPacketInfo(960)

        override fun decode(
            packet: ByteArray?,
            frameSize: Int,
        ) = ShortArray(if (packet == null) frameSize else 960) { if (packet?.first()?.toInt() == 2) 4000 else 1000 }

        override fun decodeFec(
            packet: ByteArray,
            frameSize: Int,
        ) = error("Unexpected FEC")

        override fun reset() = Unit

        override fun close() = Unit
    }

    private companion object {
        const val MS = 1_000_000L
    }
}
