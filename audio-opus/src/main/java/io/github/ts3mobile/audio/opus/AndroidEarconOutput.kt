package io.github.ts3mobile.audio.opus

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper

internal interface EarconOutput {
    val startThresholdFrames: Int get() = EarconPlayer.BLOCK_SAMPLES

    fun setPreferredDevice(): Boolean

    fun setVolume(volume: Float)

    fun play()

    fun write(
        pcm: ShortArray,
        offset: Int,
        size: Int,
    ): Int

    fun playedFrames(): Int

    fun routedDeviceType(): Int?

    fun setRoutingListener(onChanged: () -> Unit)

    fun stopAndRelease()
}

internal class AndroidEarconOutput(
    private val preferredDevice: AudioDeviceInfo?,
    bluetoothCall: Boolean = false,
) : EarconOutput {
    private val track: AudioTrack
    private var listener: AudioRouting.OnRoutingChangedListener? = null
    override val startThresholdFrames: Int

    init {
        val minBytes =
            AudioTrack.getMinBufferSize(
                EarconSynthesizer.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        val bufferBytes = maxOf(minBytes.coerceAtLeast(0), EarconPlayer.MIN_BUFFER_SAMPLES * Short.SIZE_BYTES)
        track =
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(if (bluetoothCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(EarconSynthesizer.SAMPLE_RATE_HZ)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            error("Unable to initialize earcon output")
        }
        startThresholdFrames =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val target = minOf(EarconPlayer.BLOCK_SAMPLES, track.bufferCapacityInFrames)
                track.setStartThresholdInFrames(target)
                track.startThresholdInFrames.coerceAtLeast(EarconPlayer.BLOCK_SAMPLES)
            } else {
                track.bufferSizeInFrames.coerceAtLeast(EarconPlayer.BLOCK_SAMPLES)
            }
    }

    override fun setPreferredDevice(): Boolean = preferredDevice == null || track.setPreferredDevice(preferredDevice)

    override fun setVolume(volume: Float) {
        check(track.setVolume(volume) == AudioTrack.SUCCESS) { "Earcon volume change rejected" }
    }

    override fun play() {
        track.play()
    }

    override fun write(
        pcm: ShortArray,
        offset: Int,
        size: Int,
    ): Int = track.write(pcm, offset, size, AudioTrack.WRITE_NON_BLOCKING)

    override fun playedFrames(): Int = track.playbackHeadPosition

    override fun routedDeviceType(): Int? = track.routedDevice?.type

    override fun setRoutingListener(onChanged: () -> Unit) {
        listener =
            AudioRouting.OnRoutingChangedListener { onChanged() }.also {
                track.addOnRoutingChangedListener(it, Handler(Looper.getMainLooper()))
            }
    }

    override fun stopAndRelease() {
        try {
            listener?.let(track::removeOnRoutingChangedListener)
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
        } finally {
            track.release()
        }
    }
}
