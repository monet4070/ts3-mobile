package io.github.ts3mobile.audio.opus

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.ts3mobile.protocol.sanitizedFailureTypes

internal class AndroidPlaybackOutput(
    preferredDevice: AudioDeviceInfo?,
    onRoutingChanged: (AndroidPlaybackOutput) -> Unit,
    private val routeGuard: BluetoothPlaybackGuard,
    private val onUnsafeRoute: (AndroidPlaybackOutput) -> Unit,
    private val stats: ReceiveStats? = null,
    standardBluetoothExperiment: Boolean = false,
) : PlaybackOutput {
    private val track: AudioTrack
    private val routingListener: AudioRouting.OnRoutingChangedListener
    private val outputLock = Any()
    private val routeController: PlaybackRouteController
    private val bluetoothCall = routeGuard.expectsBluetoothCall()
    private val profile =
        PlaybackOutputProfile.select(
            routeGuard.expectsBluetooth() ||
                preferredDevice?.let { AudioRouteDevices.routeKindForDeviceType(it.type) } == AudioRouteKind.BLUETOOTH,
            standardBluetoothExperiment,
        )
    private var expandLegacyBufferOnStart = false
    override val startThresholdFrames: Int
    override val prefillFrames: Int get() = profile.startFrames
    override val keepBluetoothMediaWarm: Boolean get() = profile == PlaybackOutputProfile.BLUETOOTH && !bluetoothCall
    override val bufferSizeFrames: Int get() = track.bufferSizeInFrames
    override val requiresBluetoothUpgrade: Boolean get() = routeController.requiresBluetoothUpgrade
    private var lastOutput: RoutedOutput? = null
    private var reportedUnderruns = 0
    private var performanceModeObserved = false

    @Volatile
    private var routedDeviceId: Int? = null

    override val routedKind: AudioRouteKind? get() = routeController.routedKind

    init {
        val minimumBytes =
            AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        check(minimumBytes > 0) { "Unable to determine audio buffer size: $minimumBytes" }
        track =
            AudioTrack.Builder()
                .setAudioAttributes(voicePlaybackAudioAttributes(bluetoothCall))
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(profile.bufferBytes(minimumBytes))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(profile.performanceMode)
                .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            error("Unable to initialize audio output")
        }
        routeController =
            PlaybackRouteController(
                routeGuard = routeGuard,
                lock = outputLock,
                clockMs = SystemClock::elapsedRealtime,
                readRoutedDevice = ::readRoutedDevice,
                setTrackVolume = { volume -> track.setVolume(volume) },
                onUnsafeRoute = { onUnsafeRoute(this) },
                stats = stats,
                onAllowedRouteObserved = { observePerformanceMode() },
                upgradeOnBluetooth = standardBluetoothExperiment && profile == PlaybackOutputProfile.LOW_LATENCY,
            )
        try {
            startThresholdFrames = configureStartThreshold()
            setPreferredDevice(preferredDevice)
            routeController.initializeVolume()
            routingListener =
                AudioRouting.OnRoutingChangedListener {
                    // A rejected port must not restart the initial wait or supersede a safety mute.
                    val deviceId = routeController.onRoutingChanged() ?: return@OnRoutingChangedListener
                    val previous = routedDeviceId
                    routedDeviceId = deviceId
                    if (previous != null && previous != deviceId) onRoutingChanged(this)
                }
            track.addOnRoutingChangedListener(routingListener, Handler(Looper.getMainLooper()))
        } catch (error: RuntimeException) {
            track.release()
            throw error
        }
    }

    // Called under outputLock. Always query the track, reusing only the immutable snapshot.
    private fun readRoutedDevice(): RoutedOutput? {
        val device = track.routedDevice ?: return null
        val previous = lastOutput
        if (previous != null && previous.id == device.id && previous.type == device.type) return previous
        return RoutedOutput(device.type, device.id).also { lastOutput = it }
    }

    override val playbackHead: Long
        get() {
            val head = track.playbackHeadPosition.toLong() and 0xffff_ffffL
            if (head != 0L && expandLegacyBufferOnStart) {
                expandLegacyBufferOnStart = false
                val result = track.setBufferSizeInFrames(track.bufferCapacityInFrames)
                if (result < 0) System.err.println("TS3_AUDIO: playback buffer expansion rejected: $result")
            }
            return head
        }

    private fun configureStartThreshold(): Int {
        if (profile.startFrames == 0) return 0
        val capacity = track.bufferCapacityInFrames
        check(capacity > 0) { "Unable to determine audio buffer capacity: $capacity" }
        val target = minOf(profile.startFrames, capacity)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return resolveStartThresholdFrames(
                requestedFrames = target,
                capacityFrames = capacity,
                applyStartThreshold = track::setStartThresholdInFrames,
                readActualThreshold = track::getStartThresholdInFrames,
                readEffectiveBufferFrames = track::getBufferSizeInFrames,
                onApplyFailure = { error ->
                    val detail = error?.sanitizedFailureTypes() ?: "invalid result"
                    System.err.println("TS3_AUDIO: playback start threshold fallback: $detail")
                },
            )
        }
        // On API 26–30 the effective buffer size also sets the initial fill threshold.
        val actual = track.setBufferSizeInFrames(target)
        check(actual in 1..capacity) { "Unable to configure audio startup buffer: $actual" }
        expandLegacyBufferOnStart = true
        return actual
    }

    override fun sampleClock(): AudioSampleClock? = AndroidAudioClocks.playback(track)

    override fun pollDiagnostics() =
        synchronized(outputLock) {
            pollDiagnosticsLocked()
        }

    private fun pollDiagnosticsLocked() {
        if (!routeController.isClosed && stats != null) {
            reportedUnderruns = stats.measureUnderruns(reportedUnderruns) { track.underrunCount }
        }
    }

    override fun start() = track.play()

    override val routeReady: Boolean get() = routeController.isRouteReady()

    override fun muteImmediately() = routeController.muteImmediately()

    override fun write(
        samples: ShortArray,
        offset: Int,
        count: Int,
    ): Int =
        routeController.writeGuarded {
            track.write(samples, offset, count, AudioTrack.WRITE_NON_BLOCKING)
        }

    private fun observePerformanceMode() {
        if (performanceModeObserved) return
        performanceModeObserved = true
        val diagnostics = stats ?: return
        val mode =
            try {
                track.performanceMode
            } catch (_: IllegalStateException) {
                diagnostics.count(AudioReceiveCounter.DIAGNOSTIC_READ_FAILURES)
                return
            }
        diagnostics.observer?.onEvent(AudioDiagnosticEventKind.OUTPUT_PERFORMANCE_MODE, mode.toLong())
    }

    override fun discard() =
        routeController.discard {
            track.pause()
            track.flush()
            routedDeviceId = null
        }

    fun setPreferredDevice(device: AudioDeviceInfo?) {
        synchronized(outputLock) {
            routeController.invalidateForPreferredDevice()
            if (!track.setPreferredDevice(device)) {
                System.err.println("TS3_AUDIO: playback device preference was rejected")
            }
        }
    }

    override fun close() =
        routeController.close(
            beforeRelease = { pollDiagnosticsLocked() },
            release = {
                try {
                    track.removeOnRoutingChangedListener(routingListener)
                } finally {
                    track.release()
                }
            },
        )

    private companion object {
        const val SAMPLE_RATE = 48_000
    }
}

internal fun voicePlaybackAudioAttributes(bluetoothCall: Boolean = false): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(if (bluetoothCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
        .build()
