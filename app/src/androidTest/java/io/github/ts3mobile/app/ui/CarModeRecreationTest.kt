package io.github.ts3mobile.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.observeVoiceChannel
import io.github.ts3mobile.app.service.withOfflineConnectedSession
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class CarModeRecreationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun rebindingRestoresCarControlsButDisconnectClearsThem() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = rule.activity
        val guide = context.getSharedPreferences("first_connect_permissions", Context.MODE_PRIVATE)
        val original = guide.all["completed"] as? Boolean
        try {
            check(guide.edit().putBoolean("completed", true).commit())
            instrumentation.withOfflineConnectedSession(publishNotification = false) { service, binder ->
                val lobby = UiFixture(connected = true).state.value.snapshot
                val connected = binder.state.value.observeVoiceChannel(lobby)
                rule.runOnIdle { service.mutableState.value = connected }
                val channels = context.getString(R.string.tab_channels)
                rule.waitUntil(5_000) {
                    rule.onAllNodesWithTag(LAUNCH_INTRO_OVERLAY_TAG).fetchSemanticsNodes().isEmpty() &&
                        rule.onAllNodesWithText(channels).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
                rule.onNodeWithText(context.getString(R.string.car_mode_title)).performScrollTo().performClick()
                rule.onNodeWithTag("car_trigger").performClick()
                rule.onNodeWithTag("car_mode_hold").performClick()
                val hold = context.getString(R.string.car_mode_ptt_hold_title)
                rule.onNodeWithText(hold).assertIsDisplayed()

                rule.activityRule.scenario.recreate()

                rule.waitUntil(5_000) { rule.onAllNodesWithTag("car_ptt_pad").fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(hold).assertIsDisplayed()
                assertFalse(binder.state.value.isCapturing)
                assertFalse(binder.state.value.isTransmitting)

                rule.runOnIdle { service.mutableState.value = TeamSpeakServiceState() }
                rule.onNodeWithTag("connection_action").assertExists()
                rule.runOnIdle { service.mutableState.value = connected }
                rule.onNodeWithTag("car_ptt_pad").assertDoesNotExist()
                rule.onNodeWithText(channels).assertIsDisplayed()
            }
        } finally {
            val restore = guide.edit()
            if (original == null) restore.remove("completed") else restore.putBoolean("completed", original)
            check(restore.commit())
        }
    }
}
