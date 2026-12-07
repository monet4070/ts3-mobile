package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureAudioSourceTest {
    @Test fun recognitionExperimentRequiresBluetoothMediaAndAPreferredBuiltInMic() {
        val phoneMic = AudioDeviceInfo.TYPE_BUILTIN_MIC
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, captureAudioSource(true, true, false, phoneMic))
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, captureAudioSource(false, true, false, phoneMic))
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, captureAudioSource(true, false, false, phoneMic))
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, captureAudioSource(true, true, true, phoneMic))
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, captureAudioSource(true, true, false, null))
        assertEquals(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            captureAudioSource(true, true, false, AudioDeviceInfo.TYPE_BLE_HEADSET),
        )
    }
}
