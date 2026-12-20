package io.github.ts3mobile.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ChannelPasswordDialogTest {
    @get:Rule val rule = createComposeRule()

    @Test fun passwordEntryKeepsItsTouchTargetAndCancelDoesNotSubmit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var submitted: String? = null
        var dismissed = 0
        rule.setContent {
            MaterialTheme {
                ChannelPasswordDialog("Fixture", onDismiss = { dismissed++ }, onJoin = { submitted = it })
            }
        }
        rule.onNode(hasSetTextAction()).performClick().performTextInput("synthetic fixture")
        rule.onNode(hasSetTextAction()).assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        rule.runOnIdle {
            assertEquals(1, dismissed)
            assertEquals(null, submitted)
        }
    }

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
