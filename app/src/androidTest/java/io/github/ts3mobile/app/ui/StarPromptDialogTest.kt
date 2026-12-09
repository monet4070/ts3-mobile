package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StarPromptDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun firstPromptExposesStarSnoozeAndNeverActions() {
        var stars = 0
        var snoozes = 0
        var dismisses = 0
        rule.setContent {
            Ts3MobileTheme {
                StarPromptDialog(
                    canSnooze = true,
                    onStar = { stars++ },
                    onSnooze = { snoozes++ },
                    onDismissForever = { dismisses++ },
                )
            }
        }
        rule.onNodeWithText("Enjoying TS3 Mobile?").assertIsDisplayed()
        rule.onNodeWithText("Star on GitHub").performClick()
        rule.onNodeWithText("Maybe later").performClick()
        rule.onNodeWithText("Don’t ask again").performClick()
        rule.runOnIdle { assertEquals(listOf(1, 1, 1), listOf(stars, snoozes, dismisses)) }
    }

    @Test fun finalPromptHidesSnoozeSoUsersAlwaysHaveAClearExit() {
        rule.setContent {
            Ts3MobileTheme(darkTheme = true) {
                StarPromptDialog(
                    canSnooze = false,
                    onStar = {},
                    onSnooze = {},
                    onDismissForever = {},
                )
            }
        }
        rule.onNodeWithText("Star on GitHub").assertIsDisplayed()
        rule.onNodeWithText("Maybe later").assertDoesNotExist()
        rule.onNodeWithText("Don’t ask again").assertIsDisplayed()
    }
}
