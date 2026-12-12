package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.SignaledEncodedVoiceSource
import io.github.ts3mobile.protocol.TimedEncodedVoiceFrame
import io.github.ts3mobile.protocol.TimedEncodedVoiceSource
import io.github.ts3mobile.protocol.VoiceAvailabilitySignal
import java.util.concurrent.atomic.AtomicReference

/** The send boundary closes synchronously before potentially blocking capture teardown. */
internal class MicrophoneVoiceSource(private val capture: EncodedVoiceSource) : TimedEncodedVoiceSource, SignaledEncodedVoiceSource {
    private data class Gate(
        val revision: Long,
        val authorized: (() -> Boolean)? = null,
        val onFrame: (() -> Unit)? = null,
        val floatingMode: MicrophoneMode? = null,
    ) {
        fun isOpen(): Boolean = revision and 1L == 1L && authorized?.invoke() != false
    }

    private val gate = AtomicReference(Gate(0L))
    private val availability = VoiceAvailabilitySignal()

    override fun observeVoiceAvailability(onChange: () -> Unit): AutoCloseable? {
        val captureObserver =
            (capture as? SignaledEncodedVoiceSource)?.observeVoiceAvailability {
                if (isEnabled()) onChange()
            } ?: return null
        val gateObserver = availability.observe(onChange)
        return AutoCloseable {
            gateObserver.close()
            captureObserver.close()
        }
    }

    fun disable() {
        val previous = gate.getAndUpdate { Gate((it.revision + 2) and -2L) }
        if (previous.revision and 1L != 0L) availability.signal()
    }

    fun currentRevision(): Long = gate.get().revision

    fun tryEnable(
        expectedRevision: Long,
        authorized: (() -> Boolean)? = null,
        onFrame: (() -> Unit)? = null,
        floatingMode: MicrophoneMode? = null,
    ): Boolean {
        val current = gate.get()
        val opened = Gate(expectedRevision or 1L, authorized, onFrame, floatingMode)
        if (current.revision != expectedRevision || !gate.compareAndSet(current, opened)) return false
        availability.signal()
        return true
    }

    fun isEnabled(): Boolean = gate.get().isOpen()

    fun enabledMode(foregroundMode: MicrophoneMode): MicrophoneMode? =
        gate.get().takeIf { it.isOpen() }?.let { it.floatingMode ?: foregroundMode }

    override val isTransmitting: Boolean
        get() = isEnabled() && capture.isTransmitting

    override fun isReady(): Boolean = isEnabled() && capture.isReady()

    override fun pollTimedEncodedFrame(): TimedEncodedVoiceFrame? {
        val current = gate.get()
        if (!current.isOpen()) return null
        val frame =
            if (capture is TimedEncodedVoiceSource) {
                capture.pollTimedEncodedFrame()
            } else {
                capture.pollEncodedFrame()?.let { TimedEncodedVoiceFrame(it, null) }
            }
        if (gate.get() !== current || !current.isOpen()) return null
        if (frame != null && frame.bytes.isNotEmpty()) current.onFrame?.invoke()
        return frame
    }
}
