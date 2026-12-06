package io.github.ts3mobile.protocol

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

enum class VoiceCodec {
    SPEEX_NARROWBAND,
    SPEEX_WIDEBAND,
    SPEEX_ULTRAWIDEBAND,
    CELT_MONO,
    OPUS_VOICE,
    OPUS_MUSIC,
}

data class VoiceFrame(
    val clientId: Int,
    val packetId: Int,
    val codec: VoiceCodec,
    val encodedData: ByteArray,
    val isWhisper: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VoiceFrame) return false
        return clientId == other.clientId &&
            packetId == other.packetId &&
            codec == other.codec &&
            isWhisper == other.isWhisper &&
            encodedData.contentEquals(other.encodedData)
    }

    override fun hashCode(): Int {
        var result = clientId
        result = 31 * result + packetId
        result = 31 * result + codec.hashCode()
        result = 31 * result + encodedData.contentHashCode()
        result = 31 * result + isWhisper.hashCode()
        return result
    }
}

interface EncodedVoiceSource {
    val isTransmitting: Boolean
        get() = isReady()

    fun isReady(): Boolean

    fun pollEncodedFrame(): ByteArray?
}

data class TimedEncodedVoiceFrame(
    val bytes: ByteArray,
    val encodedAtNanos: Long? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TimedEncodedVoiceFrame) return false
        return encodedAtNanos == other.encodedAtNanos && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + (encodedAtNanos?.hashCode() ?: 0)
}

interface TimedEncodedVoiceSource : EncodedVoiceSource {
    fun pollTimedEncodedFrame(): TimedEncodedVoiceFrame?

    override fun pollEncodedFrame(): ByteArray? = pollTimedEncodedFrame()?.bytes
}

data class VoiceDelayWindow(val buckets: List<Long>) {
    init {
        require(buckets.size == VoiceTimingCollector.delayUpperBoundsUs.size + 1) {
            "Expected ${VoiceTimingCollector.delayUpperBoundsUs.size + 1} histogram buckets"
        }
        require(buckets.all { it in 0L..VoiceTimingCollector.MAX_BUCKET_COUNT }) {
            "Bucket count out of range"
        }
    }

    val p50UpperUs: Long? get() = percentileUpperUs(50)
    val p95UpperUs: Long? get() = percentileUpperUs(95)

    private fun percentileUpperUs(percentile: Int): Long? {
        val total = buckets.sum()
        if (total <= 0L) return null
        val target = (total * percentile + 99L) / 100L
        var cumulative = 0L
        for (index in buckets.indices) {
            cumulative += buckets[index]
            if (cumulative >= target) {
                return VoiceTimingCollector.delayUpperBoundsUs.getOrNull(index)
            }
        }
        return null
    }
}

data class VoiceTimingWindow(
    val udpTimestampsAvailable: Boolean,
    val udpReadToCallback: VoiceDelayWindow,
    val encodedToUdpSent: VoiceDelayWindow,
    val emptyUplinkReads: Long,
    val captureOverflowFrames: Long,
    val sendGapsBelow10Ms: Long,
)

class VoiceTimingCollector {
    private val timestampsAvailable = AtomicBoolean(false)
    private val receiveBuckets = AtomicLongArray(delayUpperBoundsUs.size + 1)
    private val sendBuckets = AtomicLongArray(delayUpperBoundsUs.size + 1)
    private val emptyReads = AtomicLong(0L)
    private val shortSendGaps = AtomicLong(0L)
    private val lastSendNanos = AtomicLong(0L)

    fun markUdpTimestampsAvailable() {
        timestampsAvailable.set(true)
    }

    fun recordUdpReadToCallback(delayNanos: Long) {
        timestampsAvailable.set(true)
        recordBucket(receiveBuckets, (delayNanos.coerceAtLeast(0L)) / 1_000L)
    }

    fun recordEncodedToUdpSent(
        delayNanos: Long,
        sentAtNanos: Long,
    ) {
        timestampsAvailable.set(true)
        recordBucket(sendBuckets, (delayNanos.coerceAtLeast(0L)) / 1_000L)
        val previous = lastSendNanos.getAndSet(sentAtNanos)
        if (previous != 0L && sentAtNanos - previous in 0L until 10_000_000L) {
            shortSendGaps.incrementAndGet()
        }
    }

    fun recordEmptyUplinkRead() {
        emptyReads.incrementAndGet()
    }

    fun takeWindow(captureOverflowFrames: Long): VoiceTimingWindow {
        val available = timestampsAvailable.get()
        val receive = drainBuckets(receiveBuckets, available)
        val send = drainBuckets(sendBuckets, available)
        val empty = emptyReads.getAndSet(0L).coerceAtLeast(0L)
        val gaps = if (available) shortSendGaps.getAndSet(0L).coerceAtLeast(0L) else 0L.also { shortSendGaps.set(0L) }
        return VoiceTimingWindow(
            udpTimestampsAvailable = available,
            udpReadToCallback = VoiceDelayWindow(receive),
            encodedToUdpSent = VoiceDelayWindow(send),
            emptyUplinkReads = empty,
            captureOverflowFrames = captureOverflowFrames.coerceAtLeast(0L),
            sendGapsBelow10Ms = gaps,
        )
    }

    private fun recordBucket(
        array: AtomicLongArray,
        delayUs: Long,
    ) {
        val index = delayUpperBoundsUs.indexOfFirst { delayUs <= it }.let { if (it >= 0) it else delayUpperBoundsUs.size }
        array.updateAndGet(index) { current -> (current + 1L).coerceAtMost(MAX_BUCKET_COUNT) }
    }

    private fun drainBuckets(
        array: AtomicLongArray,
        available: Boolean,
    ): List<Long> =
        List(array.length()) { index ->
            val count = array.getAndSet(index, 0L)
            if (available) count.coerceIn(0L, MAX_BUCKET_COUNT) else 0L
        }

    companion object {
        val delayUpperBoundsUs: List<Long> =
            listOf(
                500L,
                1_000L,
                2_000L,
                5_000L,
                10_000L,
                20_000L,
                50_000L,
                100_000L,
                250_000L,
                1_000_000L,
            )
        const val MAX_BUCKET_COUNT = 9_999L
    }
}
