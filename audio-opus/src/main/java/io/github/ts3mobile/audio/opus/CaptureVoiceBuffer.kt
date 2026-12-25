package io.github.ts3mobile.audio.opus

import io.github.ts3mobile.protocol.TimedEncodedVoiceFrame

/** Owned by one capture only. All gate/queue transitions share a lock. */
internal class CaptureVoiceBuffer(private val onTransmissionChanged: () -> Unit = {}) {
    private val frames = ArrayDeque<TimedEncodedVoiceFrame>()
    private var active = true
    private var speaking = false
    private var revision = 0L

    @Synchronized fun revision(): Long = revision

    fun publish(
        expectedRevision: Long,
        encoded: List<ByteArray>,
        isSpeaking: Boolean,
        encodedTimestamps: List<Long> = emptyList(),
    ): Int {
        val changed: Boolean
        val dropped =
            synchronized(this) {
                if (!active || revision != expectedRevision) return 0
                val wasTransmitting = transmittingLocked()
                var evicted = 0
                for (index in encoded.indices) {
                    if (frames.size == CAPACITY) {
                        frames.removeFirst()
                        evicted++
                    }
                    frames.addLast(TimedEncodedVoiceFrame(encoded[index], encodedTimestamps.getOrNull(index)))
                }
                speaking = isSpeaking
                changed = wasTransmitting != transmittingLocked()
                evicted
            }
        if (changed) onTransmissionChanged()
        return dropped
    }

    @Synchronized fun isTransmitting(): Boolean = transmittingLocked()

    private fun transmittingLocked(): Boolean = active && (speaking || frames.isNotEmpty())

    @Synchronized fun isReady(): Boolean = active && frames.isNotEmpty()

    fun poll(): ByteArray? = pollTimed()?.bytes

    @Synchronized fun pollTimed(): TimedEncodedVoiceFrame? = if (active) frames.removeFirstOrNull() else null

    /**
     * Drops queued speech and rejects in-flight frames. Keeping the speech flag lets an
     * always-open capture (push-to-talk/continuous) stay transmitting across a route rebuild;
     * a volume gate must still close until new speech passes the gate.
     */
    @Synchronized fun reset(preserveSpeech: Boolean = false) {
        revision++
        frames.clear()
        if (!preserveSpeech) speaking = false
    }

    @Synchronized fun stop() {
        active = false
        reset()
    }

    companion object {
        const val CAPACITY = MicrophoneFrameProcessor.ONSET_FRAMES + 3
    }
}
