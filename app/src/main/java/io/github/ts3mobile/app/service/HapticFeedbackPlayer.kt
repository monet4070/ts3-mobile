package io.github.ts3mobile.app.service

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import io.github.ts3mobile.app.settings.FeedbackEvent

internal class HapticFeedbackPlayer(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    fun vibrate(event: FeedbackEvent) {
        val target = vibrator?.takeIf { it.hasVibrator() } ?: return
        val effect =
            when (event) {
                FeedbackEvent.PTT_START -> VibrationEffect.createOneShot(18L, 110)
                FeedbackEvent.PTT_STOP -> VibrationEffect.createOneShot(12L, 70)
                FeedbackEvent.SAFETY_MUTE -> VibrationEffect.createWaveform(longArrayOf(0L, 45L, 55L, 65L), intArrayOf(0, 180, 0, 210), -1)
                FeedbackEvent.CONNECTED -> VibrationEffect.createOneShot(20L, 110)
                FeedbackEvent.RECONNECT_LOST -> VibrationEffect.createOneShot(35L, 140)
                FeedbackEvent.RECONNECT_RESTORED ->
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 16L, 35L, 24L),
                        intArrayOf(0, 100, 0, 140),
                        -1,
                    )
                FeedbackEvent.CHANNEL_SWITCHED,
                FeedbackEvent.CHANNEL_MEMBER_JOIN,
                FeedbackEvent.CHANNEL_MEMBER_LEAVE,
                -> VibrationEffect.createOneShot(14L, 80)
                FeedbackEvent.POKE_RECEIVED ->
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 28L, 45L, 36L),
                        intArrayOf(0, 150, 0, 185),
                        -1,
                    )
            }
        try {
            target.vibrate(effect)
        } catch (_: RuntimeException) {
            // Device policy or hardware rejected vibration.
        }
    }
}
