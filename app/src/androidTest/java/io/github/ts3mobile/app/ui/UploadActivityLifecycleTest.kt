package io.github.ts3mobile.app.ui

import android.accessibilityservice.AccessibilityService
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.State
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.service.withOfflineConnectedSession
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class UploadActivityLifecycleTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun fullscreenDocumentPickerKeepsTheCurrentActivitySessionBinding() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = rule.activity
        val binderState = MainActivity::class.java.getDeclaredField("serviceBinder\$delegate").apply { isAccessible = true }
        val resultReturned = AtomicBoolean(false)
        instrumentation.withOfflineConnectedSession { service, binder ->
            rule.onNodeWithText("fixture.example.invalid").assertIsDisplayed()
            val picker =
                rule.runOnIdle {
                    assertSame(binder, (binderState.get(activity) as State<*>).value)
                    activity.activityResultRegistry.register("upload-stop-test", ActivityResultContracts.OpenDocument()) {
                        resultReturned.set(true)
                    }.also { it.launch(arrayOf("*/*")) }
                }
            try {
                rule.waitUntil(8_000) { lifecycleState(activity) == Lifecycle.State.CREATED }
                instrumentation.runOnMainSync {
                    assertSame(binder, (binderState.get(activity) as State<*>).value)
                    service.mutableState.value = service.mutableState.value.copy(serverLabel = "Fixture after picker")
                }
            } finally {
                assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            }
            try {
                rule.waitUntil(5_000) { resultReturned.get() && lifecycleState(activity) == Lifecycle.State.RESUMED }
                rule.onNodeWithText("Fixture after picker").assertIsDisplayed()
            } finally {
                instrumentation.runOnMainSync { picker.unregister() }
            }
        }
    }

    private fun lifecycleState(activity: MainActivity): Lifecycle.State {
        lateinit var state: Lifecycle.State
        InstrumentationRegistry.getInstrumentation().runOnMainSync { state = activity.lifecycle.currentState }
        return state
    }
}
