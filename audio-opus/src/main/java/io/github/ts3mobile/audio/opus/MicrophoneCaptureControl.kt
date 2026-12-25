package io.github.ts3mobile.audio.opus

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** State shared by one recording worker, its routing callback and the voice source. */
internal class MicrophoneCaptureControl(
    val generation: Long,
    onTransmissionChanged: () -> Unit = {},
    private val preserveSpeechOnRouteReset: () -> Boolean = { false },
) {
    val running = AtomicBoolean(true)
    val frames = CaptureVoiceBuffer(onTransmissionChanged)
    val encoded = AtomicLong()
    val provided = AtomicLong()
    val routeRevision = AtomicLong()

    @Volatile var echoState = EchoCancellationState.PENDING

    @Volatile var lastState: MicrophoneCaptureState? = null

    @Volatile var lastPublishedDeviceType: Int? = null

    private data class Route(val id: Int?, val type: Int?)

    @Volatile private var route = Route(null, null)

    val routedDeviceType: Int? get() = route.type

    fun isOnRoute(
        id: Int?,
        type: Int?,
    ): Boolean {
        val observed = route
        return observed.id == id && observed.type == type
    }

    /** Both observation paths call this under the capture lifecycle lock. */
    fun observeRoute(
        id: Int?,
        type: Int?,
    ): Boolean {
        if (isOnRoute(id, type)) return false
        invalidateRoute()
        route = Route(id, type)
        return true
    }

    fun invalidateRoute() {
        frames.reset(preserveSpeech = preserveSpeechOnRouteReset())
        routeRevision.incrementAndGet()
        echoState = EchoCancellationState.PENDING
    }
}
