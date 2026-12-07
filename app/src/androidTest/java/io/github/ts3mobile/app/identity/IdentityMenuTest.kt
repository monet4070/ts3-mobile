package io.github.ts3mobile.app.identity

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.ts3mobile.app.MainActivity
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.openAppSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IdentityMenuTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun realMainMenuOpensThePrivateIdentityPageAndReturnsWithoutConnecting() {
        val identityTitle = rule.activity.getString(R.string.identity_title)
        val currentIdentity = rule.activity.getString(R.string.identity_current)
        val settingsTitle = rule.activity.getString(R.string.settings_title)
        rule.openAppSettings()
        rule.onNodeWithText(identityTitle).performScrollTo().performClick()
        try {
            waitForText(currentIdentity)
            rule.onNodeWithText(identityTitle).assertIsDisplayed()
            val arrow = rule.onNodeWithContentDescription("Back")
            val initialBounds = arrow.fetchSemanticsNode().boundsInRoot
            rule.onNodeWithText(currentIdentity).performScrollTo().assertIsDisplayed()
            arrow.assertIsDisplayed()
            assertEquals(initialBounds, arrow.fetchSemanticsNode().boundsInRoot)
            arrow.performClick()
            waitForText(settingsTitle)
        } finally {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<IdentityManagementActivity>().forEach { it.finish() }
            }
        }
        rule.onNodeWithText(settingsTitle).assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("More options").assertIsDisplayed()
    }

    private fun waitForText(text: String) =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
}
