package io.github.ts3mobile.app.service

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRuntimeControllerTest {
    @Test
    fun closeUnregistersReceiverEvenWhenPowerReleaseFails() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("background_voice", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("keep_cpu_awake", false)
            .commit()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val cpuLock =
            object : SessionCpuLock {
                override var isHeld = false

                override fun acquire(timeoutMs: Long) {
                    isHeld = true
                }

                override fun release() {
                    error("fixture lock release failed")
                }
            }
        val controller =
            BackgroundRuntimeController(
                context,
                scope,
                MutableStateFlow(TeamSpeakServiceState()),
                MutableStateFlow(true),
                MutableStateFlow(DefaultNetworkState.Unknown),
                SessionGeneration(),
                { _, _ -> },
                cpuLock = cpuLock,
            )
        val registered = BackgroundRuntimeController::class.java.getDeclaredField("receiverRegistered")
            .apply { isAccessible = true }
        try {
            controller.start()
            assertTrue(registered.getBoolean(controller))
            cpuLock.isHeld = true
            controller.close()
            assertFalse(registered.getBoolean(controller))
            assertTrue(cpuLock.isHeld)
        } finally {
            scope.cancel()
        }
    }
}
