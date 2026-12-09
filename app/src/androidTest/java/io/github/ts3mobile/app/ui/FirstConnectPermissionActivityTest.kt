package io.github.ts3mobile.app.ui

import android.content.Context
import android.content.IntentFilter
import android.provider.Settings
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.service.withOfflineConnectedSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class FirstConnectPermissionActivityTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun openingEitherSystemSettingsPagePreservesCpuWakePreference() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val guide = context.getSharedPreferences("first_connect_permissions", Context.MODE_PRIVATE)
        val background = context.getSharedPreferences("background_voice", Context.MODE_PRIVATE)
        val originalCompletion = guide.all["completed"] as? Boolean
        val originalWake = background.all["keep_cpu_awake"] as? Boolean
        val battery = instrumentation.addMonitor(IntentFilter(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), null, true)
        val app =
            instrumentation.addMonitor(
                IntentFilter(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { addDataScheme("package") },
                null,
                true,
            )
        try {
            assertEquals(true, guide.edit().putBoolean("completed", false).commit())
            instrumentation.withOfflineConnectedSession { _, binder ->
                try {
                    rule.runOnIdle { binder.setKeepCpuAwake(false) }
                    rule.onNodeWithTag("first_connect_perm_bg").performScrollTo().performClick()
                    rule.onNodeWithText("Open app background settings").performScrollTo().performClick()
                    rule.runOnIdle {
                        assertEquals(1, battery.hits)
                        assertEquals(1, app.hits)
                        assertFalse(binder.state.value.backgroundRuntime.keepCpuAwake)
                        assertFalse(background.getBoolean("keep_cpu_awake", true))
                    }
                } finally {
                    instrumentation.runOnMainSync { binder.setKeepCpuAwake(originalWake ?: false) }
                }
            }
        } finally {
            instrumentation.removeMonitor(battery)
            instrumentation.removeMonitor(app)
            guide.edit().apply {
                if (originalCompletion == null) remove("completed") else putBoolean("completed", originalCompletion)
            }.commit()
            background.edit().apply {
                if (originalWake == null) remove("keep_cpu_awake") else putBoolean("keep_cpu_awake", originalWake)
            }.commit()
        }
    }
}
