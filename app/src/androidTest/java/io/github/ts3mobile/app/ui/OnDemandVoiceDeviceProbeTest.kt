package io.github.ts3mobile.app.ui

import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.ManualInstrumentation
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.SignaledEncodedVoiceSource
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import io.github.ts3mobile.protocol.Ts3SessionListener
import io.github.ts3mobile.protocol.Ts3jSessionClient
import io.github.ts3mobile.protocol.VoiceAvailabilitySignal
import io.github.ts3mobile.protocol.VoiceFrame
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@ManualInstrumentation
class OnDemandVoiceDeviceProbeTest {
    @Test fun countsIdleChecksAndMeasuresFirstPacketOnAnIsolatedUsbSession() {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("ts3UsbFixturePort")?.toIntOrNull()
        val mode = args.getString("ts3PerfSender")
        assumeTrue("Select an explicit USB fixture and performance APK", port != null && mode in setOf("polling", "on-demand"))
        val idleMs = args.getString("ts3PerfIdleMs")?.toLongOrNull() ?: 6_000L
        require(idleMs in 3_000L..1_800_000L)

        UsbLoopbackVoiceRelay(checkNotNull(port)).use { receivingRelay ->
            UsbLoopbackVoiceRelay(port).use { sendingRelay ->
                Ts3jSessionClient().use { receiver ->
                    Ts3jSessionClient().use { sender ->
                        val incoming = Peer()
                        val outgoing = Peer()
                        val capture = FixtureSource()
                        connect(receiver, receivingRelay, "Perf USB receiver", incoming)
                        sender.setVoiceSource(capture)
                        connect(sender, sendingRelay, "Perf USB sender", outgoing)

                        try {
                            val initial = capture.checks.get()
                            val cpuStart = Process.getElapsedCpuTime()
                            val started = SystemClock.elapsedRealtime()
                            SystemClock.sleep(idleMs)
                            val elapsed = SystemClock.elapsedRealtime() - started
                            val cpuMs = Process.getElapsedCpuTime() - cpuStart
                            val checks = capture.checks.get() - initial
                            println("TS3_PERF_USB: mode=$mode idleMs=$elapsed idleChecks=$checks processCpuMs=$cpuMs")
                            if (mode == "on-demand") {
                                assertTrue("Candidate sender polled during idle", checks <= 5)
                            } else {
                                assertTrue("Polling baseline did not run on this device", checks >= idleMs / 40)
                            }

                            val delays = List(20) { measurePress(capture, incoming) }.sorted()
                            println("TS3_PERF_USB: mode=$mode samples=${delays.size} p50Us=${delays[9]} p95Us=${delays[18]}")
                        } finally {
                            runBlocking {
                                sender.disconnectBounded(2_000L, "End performance fixture")
                                receiver.disconnectBounded(2_000L, "End performance fixture")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun measurePress(
        capture: FixtureSource,
        incoming: Peer,
    ): Long {
        val started = System.nanoTime()
        capture.start()
        val arrival = checkNotNull(incoming.frames.poll(2, TimeUnit.SECONDS)) { "First test frame was lost" }
        assertArrayEquals(SILENCE_FRAME, arrival.frame.encodedData)
        capture.stop()
        assertTrue("Unexpected payload after release", incoming.frames.poll(100, TimeUnit.MILLISECONDS) == null)
        return (arrival.receivedAt - started) / 1_000L
    }

    private fun connect(
        session: Ts3jSessionClient,
        relay: UsbLoopbackVoiceRelay,
        nickname: String,
        listener: Peer,
    ) {
        session.connect(ServerConfig(relay.clientHost, relay.clientPort, nickname), Ts3IdentityCodec.generate(), listener)
        assertTrue(listener.connected.get())
    }

    private class Peer : Ts3SessionListener {
        data class Arrival(val frame: VoiceFrame, val receivedAt: Long)

        val connected = AtomicBoolean(false)
        val frames = LinkedBlockingQueue<Arrival>()

        override fun onStatusChanged(status: ConnectionStatus) {
            connected.set(status.phase == ConnectionPhase.CONNECTED)
        }

        override fun onSnapshotChanged(snapshot: SessionSnapshot) = Unit

        override fun onVoiceFrame(frame: VoiceFrame) {
            if (frame.encodedData.isNotEmpty()) frames.add(Arrival(frame, System.nanoTime()))
        }
    }

    private class FixtureSource : SignaledEncodedVoiceSource {
        val checks = AtomicInteger()
        private val available = VoiceAvailabilitySignal()
        private val ready = AtomicBoolean()
        private val queued = AtomicReference<ByteArray?>()

        override fun isReady(): Boolean {
            checks.incrementAndGet()
            return ready.get()
        }

        override fun pollEncodedFrame(): ByteArray? = queued.getAndSet(null)

        override fun observeVoiceAvailability(onChange: () -> Unit): AutoCloseable = available.observe(onChange)

        fun start() {
            queued.set(SILENCE_FRAME)
            ready.set(true)
            available.signal()
        }

        fun stop() {
            ready.set(false)
            available.signal()
        }
    }

    private companion object {
        val SILENCE_FRAME = byteArrayOf(8, 11, 228.toByte(), 185.toByte(), 160.toByte(), 188.toByte(), 132.toByte())
    }
}
