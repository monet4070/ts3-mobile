package io.github.ts3mobile.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChannelPasswordDialogTest {
    @get:Rule val rule = createComposeRule()

    @Test fun channelPasswordDoesNotSurviveSavedStateRestoration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val restore = StateRestorationTester(rule)
        var submitted: String? = null
        restore.setContent {
            MaterialTheme {
                ChannelPasswordDialog("Fixture", onDismiss = {}, onJoin = { submitted = it })
            }
        }
        rule.onNodeWithText(context.getString(R.string.field_channel_password)).performTextInput("synthetic fixture")

        restore.emulateSavedInstanceStateRestore()

        rule.onNodeWithText(context.getString(R.string.action_join)).performClick()
        rule.runOnIdle { assertEquals("", submitted) }
    }
}
