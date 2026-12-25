package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.ts3mobile.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ConnectionMemoryResetUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun unreadableSavedConnectionOffersConfirmedResetAction() {
        val fixture = UiFixture()
        fixture.form.value = fixture.form.value.copy(memoryError = true, memoryRecoveryRequired = true)
        var resets = 0
        rule.setContent { fixture.Render(onResetConnectionMemory = { resets++ }) }

        val action = rule.activity.getString(R.string.connection_memory_reset_action)
        rule.onNodeWithText(action).performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.connection_memory_reset_confirm_title)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.connection_memory_reset_confirm)).performClick()
        rule.runOnIdle { assertEquals(1, resets) }
    }
}
