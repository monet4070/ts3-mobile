package io.github.ts3mobile.audio.opus

import java.util.concurrent.TimeUnit

/** Waits for work when idle and paces active playback using the monotonic clock. */
internal fun runPlaybackTicks(
    wake: PlaybackWakeSignal,
    stats: ReceiveStats,
    running: () -> Boolean,
    idle: () -> Boolean,
    tick: (Long) -> Unit,
) {
    val pacer = PlaybackPacer()
    var previousTick: Long? = null
    while (running()) {
        val resumed = wake.awaitWhile { running() && idle() }
        if (!running()) break
        if (resumed) {
            pacer.reset()
            previousTick = null
        } else {
            TimeUnit.NANOSECONDS.sleep(pacer.waitNanos(System.nanoTime()))
        }
        val now = System.nanoTime()
        previousTick?.let { previous ->
            val gap = (now - previous).coerceAtLeast(0)
            stats.peak(AudioReceivePeak.WORKER_GAP_NS, gap)
            if (gap > 30_000_000L) stats.count(AudioReceiveCounter.WORKER_GAPS_OVER_30_MS)
        }
        previousTick = now
        if (running()) tick(now)
        pacer.completed(System.nanoTime())
    }
}
