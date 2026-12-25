package io.github.ts3mobile.app.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRuntimeControllerTest {
    @Test
    fun closeUnregistersReceiverEvenWhenPowerReleaseFails() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = base.getSharedPreferences("background_voice", Context.MODE_PRIVATE)
        val hadKeepAwake = preferences.contains("keep_cpu_awake")
        val previousKeepAwake = preferences.getBoolean("keep_cpu_awake", false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            preferences.edit().putBoolean("keep_cpu_awake", false).commit()
            val context = RecordingContext(base)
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
            controller.start()
            assertEquals(1, context.registered.size)
            cpuLock.isHeld = true
            controller.close()
            assertEquals(1, context.unregistered.size)
            assertSame(context.registered.single(), context.unregistered.single())
            assertTrue(cpuLock.isHeld)
        } finally {
            val editor = preferences.edit()
            if (hadKeepAwake) {
                editor.putBoolean("keep_cpu_awake", previousKeepAwake)
            } else {
                editor.remove("keep_cpu_awake")
            }
            editor.commit()
            scope.cancel()
        }
    }

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val registered = mutableListOf<BroadcastReceiver>()
        val unregistered = mutableListOf<BroadcastReceiver>()

        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
        ): Intent? {
            if (receiver != null) registered += receiver
            return super.registerReceiver(receiver, filter)
        }

        @SuppressLint("NewApi")
        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            flags: Int,
        ): Intent? {
            if (receiver != null) registered += receiver
            return super.registerReceiver(receiver, filter, flags)
        }

        @Suppress("DEPRECATION")
        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            broadcastPermission: String?,
            scheduler: Handler?,
        ): Intent? {
            if (receiver != null) registered += receiver
            return super.registerReceiver(receiver, filter, broadcastPermission, scheduler)
        }

        @SuppressLint("NewApi")
        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            broadcastPermission: String?,
            scheduler: Handler?,
            flags: Int,
        ): Intent? {
            if (receiver != null) registered += receiver
            return super.registerReceiver(receiver, filter, broadcastPermission, scheduler, flags)
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver?) {
            if (receiver != null) unregistered += receiver
            super.unregisterReceiver(receiver)
        }
    }
}
