package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PlaybackIdleWakeTest {
    @Test fun idleWorkerSkipsTicksAndResumesForFramesAndInvalidationWithoutCountingTheIdleGap() {
        val wake = PlaybackWakeSignal()
        val stats = ReceiveStats()
        val running = AtomicBoolean(true)
        val frame = AtomicBoolean(true)
        val invalidate = AtomicBoolean(false)
        val ticks = LinkedBlockingQueue<String>()
        val worker =
            Thread {
                runPlaybackTicks(wake, stats, running::get, idle = { !frame.get() && !invalidate.get() }) {
                    ticks.add(
                        if (frame.getAndSet(false)) {
                            "frame"
                        } else if (invalidate.getAndSet(false)) {
                            "invalidate"
                        } else {
                            "idle"
                        },
                    )
                }
            }.apply { start() }
        try {
            assertEquals("frame", ticks.poll(1, TimeUnit.SECONDS))
            assertNull(ticks.poll(200, TimeUnit.MILLISECONDS))
            invalidate.set(true)
            wake.signal()
            assertEquals("invalidate", ticks.poll(1, TimeUnit.SECONDS))
            frame.set(true)
            wake.signal()
            assertEquals("frame", ticks.poll(1, TimeUnit.SECONDS))
            assertEquals(0L, stats.counters()[AudioReceiveCounter.WORKER_GAPS_OVER_30_MS] ?: 0L)
        } finally {
            running.set(false)
            wake.signal()
            worker.join(1000)
            assertFalse(worker.isAlive)
        }
    }
}
