package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Rule
import org.junit.Test

class InputDialogScrollTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longBodyScrollsWhileConfirmAndCancelStayVisible() {
        rule.setContent {
            Ts3MobileTheme {
                InputDialog(
                    onDismissRequest = {},
                    title = { Text("Fixture editor") },
                    text = {
                        Column {
                            repeat(80) { index -> Text("Body row $index") }
                        }
                    },
                    confirmButton = { TextButton(onClick = {}) { Text("Confirm") } },
                    dismissButton = { TextButton(onClick = {}) { Text("Cancel") } },
                )
            }
        }

        rule.onNodeWithText("Confirm").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.onNodeWithText("Body row 79").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Confirm").assertIsDisplayed()
    }
}
