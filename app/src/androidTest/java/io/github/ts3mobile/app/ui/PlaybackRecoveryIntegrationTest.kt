package io.github.ts3mobile.app.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakService
import io.github.ts3mobile.app.service.observeVoiceChannel
import io.github.ts3mobile.app.service.withOfflineConnectedSession
import io.github.ts3mobile.audio.opus.AudioDeviceRouter
import io.github.ts3mobile.audio.opus.SYSTEM_AUDIO_ROUTE_ID
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlaybackRecoveryIntegrationTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun chatRejectsRenderedConfirmationAfterAnotherRouteLoss() = verifyConfirmation(carMode = false)

    @Test fun carModeRejectsRenderedConfirmationAfterAnotherRouteLoss() = verifyConfirmation(carMode = true)

    private fun verifyConfirmation(carMode: Boolean) {
        val guide = context.getSharedPreferences("first_connect_permissions", Context.MODE_PRIVATE)
        val original = guide.all["completed"] as? Boolean
        try {
            check(guide.edit().putBoolean("completed", true).commit())
            ActivityScenario.launch(MainActivity::class.java).use {
                instrumentation.withOfflineConnectedSession(publishNotification = false) { service, binder ->
                    val field = TeamSpeakService::class.java.getDeclaredField("audioRouter").apply { isAccessible = true }
                    val router = field.get(service) as AudioDeviceRouter
                    val lobby = UiFixture(true).state.value.snapshot
                    instrumentation.runOnMainSync {
                        service.mutableState.update { it.observeVoiceChannel(lobby) }
                        service.startAudioRouting()
                    }
                    try {
                        openControls(carMode)
                        rule.runOnIdle { router.onBluetoothRouteLost() }
                        val confirm = selectSystemOutput(carMode)
                        val tap = checkNotNull(confirm.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
                        rule.runOnIdle {
                            // Deliver a second loss and the rendered click before the next Compose frame.
                            router.onBluetoothRouteLost()
                            assertTrue(tap())
                            assertTrue(router.state.safetyMuted)
                            assertTrue(binder.state.value.playbackMuted)
                        }
                        selectSystemOutput(carMode).performClick()
                        rule.runOnIdle {
                            assertFalse(router.state.safetyMuted)
                            assertFalse(binder.state.value.playbackMuted)
                            assertFalse(binder.state.value.isCapturing)
                            assertFalse(binder.state.value.isTransmitting)
                        }
                    } finally {
                        instrumentation.runOnMainSync { service.stopAudioRouting() }
                    }
                }
            }
        } finally {
            val restore = guide.edit()
            if (original == null) restore.remove("completed") else restore.putBoolean("completed", original)
            check(restore.commit())
        }
    }

    private fun selectSystemOutput(carMode: Boolean): SemanticsNodeInteraction {
        val prefix = if (carMode) "car" else "playback"
        rule.onNodeWithTag(if (carMode) "car_playback_mute" else "playback_review").performClick()
        rule.onNodeWithTag("${prefix}_route_$SYSTEM_AUDIO_ROUTE_ID").performScrollTo().performClick()
        return rule.onNodeWithTag("${prefix}_confirm_resume").assertIsDisplayed()
    }

    private fun openControls(carMode: Boolean) {
        val channels = context.getString(R.string.tab_channels)
        rule.waitUntil(5000) {
            rule.onAllNodesWithTag(LAUNCH_INTRO_OVERLAY_TAG).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText(channels).fetchSemanticsNodes().isNotEmpty()
        }
        if (carMode) {
            rule.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            val title = context.getString(R.string.car_mode_title)
            rule.waitUntil(5000) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(title).performScrollTo().performClick()
            rule.onNodeWithTag("car_ptt_pad").assertIsDisplayed()
        } else {
            rule.onNodeWithText(context.getString(R.string.tab_chat)).performClick()
            rule.onNodeWithTag("chat_draft").assertIsDisplayed()
        }
    }
}
