package io.github.ts3mobile.audio.opus

/** Tracks Android frames and speech frames separately on a reused track. */
internal class PlaybackFrameProgress {
    private data class Segment(var frames: Long, val speech: Boolean)

    private val unplayed = ArrayDeque<Segment>()
    private var previousHead = 0L
    var submitted = 0L
        private set
    var played = 0L
        private set
    var speechSubmitted = 0L
        private set
    var speechPlayed = 0L
        private set
    val backlog: Long get() = submitted - played

    fun start(head: Long) {
        previousHead = head
        submitted = 0L
        played = 0L
        speechSubmitted = 0L
        speechPlayed = 0L
        unplayed.clear()
    }

    fun submit(
        frames: Int,
        speech: Boolean,
    ) {
        check(frames > 0)
        submitted += frames
        if (speech) speechSubmitted += frames
        val previous = unplayed.lastOrNull()
        if (previous?.speech == speech) {
            previous.frames += frames
        } else {
            unplayed.addLast(Segment(frames.toLong(), speech))
        }
    }

    fun advance(head: Long): Boolean {
        val advanced = (head - previousHead) and HEAD_MASK
        if (advanced == 0L || advanced > HEAD_MASK / 2) return false
        previousHead = head
        var remaining = minOf(advanced, backlog)
        played += remaining
        while (remaining > 0L) {
            val segment = unplayed.first()
            val consumed = minOf(remaining, segment.frames)
            if (segment.speech) speechPlayed += consumed
            segment.frames -= consumed
            remaining -= consumed
            if (segment.frames == 0L) unplayed.removeFirst()
        }
        return true
    }

    companion object {
        const val HEAD_MASK = 0xffff_ffffL
    }
}
