package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.settings.HardwarePttKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwarePttControllerTest {
    @Test fun disabledOrWrongKeyNeverInterceptsOrTriggersPtt() {
        val controller = HardwarePttController()
        val calls = mutableListOf<Boolean>()

        assertFalse(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_DOWN,
                HardwarePttController.ACTION_DOWN,
                0,
                HardwarePttKey.OFF,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertFalse(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_UP,
                HardwarePttController.ACTION_DOWN,
                0,
                HardwarePttKey.VOLUME_DOWN,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertTrue(calls.isEmpty())
        assertFalse(controller.isPressed)
    }

    @Test fun eligibleVolumeDownPressRepeatsAndReleaseFlowCleanly() {
        val controller = HardwarePttController()
        val calls = mutableListOf<Boolean>()

        assertTrue(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_DOWN,
                HardwarePttController.ACTION_DOWN,
                0,
                HardwarePttKey.VOLUME_DOWN,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertTrue(controller.isPressed)
        // Repeat events are consumed silently without re-invoking setPttPressed(true)
        assertTrue(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_DOWN,
                HardwarePttController.ACTION_DOWN,
                3,
                HardwarePttKey.VOLUME_DOWN,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertTrue(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_DOWN,
                HardwarePttController.ACTION_UP,
                0,
                HardwarePttKey.VOLUME_DOWN,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertFalse(controller.isPressed)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun losingEligibilityOrCallingReleaseIfActiveReleasesHeldHardwarePttOnly() {
        val controller = HardwarePttController()
        val calls = mutableListOf<Boolean>()

        // Releasing when idle does not touch touch-PTT state
        controller.releaseIfActive(calls::add)
        assertTrue(calls.isEmpty())

        assertTrue(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_UP,
                HardwarePttController.ACTION_DOWN,
                0,
                HardwarePttKey.VOLUME_UP,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        controller.releaseIfActive(calls::add)
        assertFalse(controller.isPressed)
        assertEquals(listOf(true, false), calls)

        // Subsequent UP event is ignored since press was already released on focus loss
        assertFalse(
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_UP,
                HardwarePttController.ACTION_UP,
                0,
                HardwarePttKey.VOLUME_UP,
                eligible = true,
                setPttPressed = calls::add,
            ),
        )
        assertEquals(listOf(true, false), calls)
    }

    @Test fun volumeDownPassesThroughWhileSettingsBlockAHeldPress() {
        val controller = HardwarePttController()
        val calls = mutableListOf<Boolean>()

        fun keyEvent(
            action: Int,
            eligible: Boolean,
            repeat: Int = 0,
        ): Boolean =
            controller.onKeyEvent(
                HardwarePttController.KEYCODE_VOLUME_DOWN,
                action,
                repeat,
                HardwarePttKey.VOLUME_DOWN,
                eligible,
                calls::add,
            )

        assertTrue(keyEvent(HardwarePttController.ACTION_DOWN, eligible = true))
        assertFalse(keyEvent(HardwarePttController.ACTION_DOWN, eligible = false, repeat = 1))
        assertFalse(keyEvent(HardwarePttController.ACTION_UP, eligible = false))
        assertFalse(keyEvent(HardwarePttController.ACTION_DOWN, eligible = false))
        assertEquals(listOf(true, false), calls)
    }
}
