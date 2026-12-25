package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.Test

class SessionSpeakerRailSemanticsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun nonOwnSpeakerChipKeepsClickSemanticsAndClearsSelectionAfterMemberLeaves() {
        val fixture = UiFixture(connected = true)
        val original = fixture.state.value
        rule.setContent { fixture.Render() }

        val chip = rule.onNodeWithContentDescription("Adjust volume for Sam")
        chip.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
        )
        chip.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        chip.performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.onNodeWithTag("session_sheet").assertIsDisplayed()

        rule.runOnIdle {
            fixture.state.value =
                original.copy(
                    snapshot =
                        original.snapshot.copy(
                            participants = original.snapshot.participants.filterNot { it.id == 2 },
                        ),
                )
        }
        rule.waitForIdle()
        rule.onNodeWithTag("session_sheet").assertDoesNotExist()

        rule.runOnIdle { fixture.state.value = original }
        rule.waitForIdle()
        rule.onNodeWithTag("session_sheet").assertDoesNotExist()

        rule.onNodeWithContentDescription("Adjust volume for Sam")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        rule.onNodeWithTag("session_sheet").assertIsDisplayed()
    }
}
