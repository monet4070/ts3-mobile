package io.github.ts3mobile.audio.opus

internal interface PlaybackOutput : AutoCloseable {
    val playbackHead: Long

    val routeReady: Boolean get() = true

    val routedKind: AudioRouteKind? get() = null

    val requiresBluetoothUpgrade: Boolean get() = false

    val startThresholdFrames: Int get() = 0

    val prefillFrames: Int get() = 0

    val keepBluetoothMediaWarm: Boolean get() = false

    val bufferSizeFrames: Int get() = Int.MAX_VALUE

    fun muteImmediately() = Unit

    fun sampleClock(): AudioSampleClock? = null

    fun pollDiagnostics() = Unit

    fun start()

    fun write(
        samples: ShortArray,
        offset: Int,
        count: Int,
    ): Int

    fun discard()
}
