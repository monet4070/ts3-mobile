package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.settings.HardwarePttKey

/**
 * Pure JVM state machine for foreground hardware volume-key Push-to-Talk.
 * Tracks whether a hardware key press owns the active PTT state so focus loss,
 * pause, or mode switches always release without fighting touch PTT controls.
 */
internal class HardwarePttController {
    private var activeKeyCode: Int? = null

    val isPressed: Boolean get() = activeKeyCode != null

    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        configuredKey: HardwarePttKey,
        eligible: Boolean,
        setPttPressed: (Boolean) -> Unit,
    ): Boolean {
        val targetCode = configuredKey.keyCode() ?: return false
        if (keyCode != targetCode) return false
        return when (action) {
            ACTION_DOWN -> {
                if (!eligible) {
                    releaseIfActive(setPttPressed)
                    false
                } else if (repeatCount > 0) {
                    activeKeyCode == keyCode
                } else {
                    if (activeKeyCode != keyCode) {
                        activeKeyCode = keyCode
                        setPttPressed(true)
                    }
                    true
                }
            }
            ACTION_UP -> {
                if (activeKeyCode == keyCode) {
                    activeKeyCode = null
                    setPttPressed(false)
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun releaseIfActive(setPttPressed: (Boolean) -> Unit) {
        if (activeKeyCode != null) {
            activeKeyCode = null
            setPttPressed(false)
        }
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val KEYCODE_VOLUME_UP = 24
        const val KEYCODE_VOLUME_DOWN = 25

        internal fun HardwarePttKey.keyCode(): Int? =
            when (this) {
                HardwarePttKey.OFF -> null
                HardwarePttKey.VOLUME_DOWN -> KEYCODE_VOLUME_DOWN
                HardwarePttKey.VOLUME_UP -> KEYCODE_VOLUME_UP
            }
    }
}
