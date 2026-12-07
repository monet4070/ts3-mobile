package io.github.ts3mobile.audio.opus

/** The predicate and notification share a monitor so work cannot slip between checking and waiting. */
internal class PlaybackWakeSignal {
    private val monitor = Object()

    fun awaitWhile(shouldWait: () -> Boolean): Boolean =
        synchronized(monitor) {
            if (!shouldWait()) return false
            do {
                monitor.wait()
            } while (shouldWait())
            true
        }

    fun signal() = synchronized(monitor) { monitor.notifyAll() }
}
