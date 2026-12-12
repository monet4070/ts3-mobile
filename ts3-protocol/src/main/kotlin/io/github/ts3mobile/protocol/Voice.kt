package io.github.ts3mobile.protocol

import java.util.concurrent.atomic.AtomicReference

enum class VoiceCodec {
    OPUS_VOICE,
    OPUS_MUSIC,
}

data class VoiceFrame(
    val clientId: Int,
    val packetId: Int,
    val codec: VoiceCodec,
    val encodedData: ByteArray,
    val isWhisper: Boolean,
)

interface EncodedVoiceSource {
    /** Active talkspurt, independent of temporary queue availability. Old implementations retain their default behavior. */
    val isTransmitting: Boolean get() = isReady()

    fun isReady(): Boolean

    fun pollEncodedFrame(): ByteArray?
}

class TimedEncodedVoiceFrame(val bytes: ByteArray, val encodedAtNanos: Long?)

interface TimedEncodedVoiceSource : EncodedVoiceSource {
    fun pollTimedEncodedFrame(): TimedEncodedVoiceFrame?

    override fun pollEncodedFrame(): ByteArray? = pollTimedEncodedFrame()?.bytes
}

/** An optional signal when capture or authorization can change the sender's availability. */
interface SignaledEncodedVoiceSource : EncodedVoiceSource {
    /** Returns null when this source cannot signal and needs regular polling. */
    fun observeVoiceAvailability(onChange: () -> Unit): AutoCloseable?
}

/** One sender owns the wakeup subscription. Closing a retired subscription cannot remove its replacement. */
class VoiceAvailabilitySignal {
    private val observer = AtomicReference<(() -> Unit)?>(null)

    fun observe(onChange: () -> Unit): AutoCloseable {
        val subscription: () -> Unit = { onChange() }
        observer.set(subscription)
        return AutoCloseable { observer.compareAndSet(subscription, null) }
    }

    fun signal() {
        observer.get()?.invoke()
    }
}
