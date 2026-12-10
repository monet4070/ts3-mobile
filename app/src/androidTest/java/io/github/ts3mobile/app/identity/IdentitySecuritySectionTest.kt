package io.github.ts3mobile.app.identity

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.protocol.Ts3IdentitySummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IdentitySecuritySectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun presetSelectionStartsUpgradeAndHighTargetShowsConfirmation() {
        var startedTarget: Int? = null
        val summary = Ts3IdentitySummary("fixture-uid=", keyOffset = 42L, securityLevel = 10)
        compose.setContent {
            ApplicationTheme {
                IdentitySecuritySection(
                    summary = summary,
                    state = IdentitySecurityState(),
                    useState = IdentityUseState.IDLE,
                    otherBusy = false,
                    onStart = { startedTarget = it },
                    onStopAndSave = {},
                    onCancel = {},
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.identity_security_level_chip, 20)).performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_start)).performClick()
        assertEquals(20, startedTarget)

        // Increment to 27 (above 26) and verify high-target confirmation dialog appears before starting
        startedTarget = null
        compose.onNodeWithText(resources.getString(R.string.identity_security_level_chip, 26)).performClick()
        compose.onNodeWithText("+").performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_start)).performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_high_target_title, 27)).assertIsDisplayed()
        assertEquals(null, startedTarget)
    }

    @Test fun runningStateWithPartialGainOffersSavePartialAndCancelActions() {
        var savedPartial = 0
        var cancelled = 0
        val summary = Ts3IdentitySummary("fixture-uid=", keyOffset = 42L, securityLevel = 10)
        compose.setContent {
            ApplicationTheme {
                IdentitySecuritySection(
                    summary = summary,
                    state =
                        IdentitySecurityState(
                            status = IdentitySecurityStatus.RUNNING,
                            startLevel = 10,
                            currentLevel = 16,
                            targetLevel = 26,
                            hashesChecked = 65_536L,
                        ),
                    useState = IdentityUseState.MAINTENANCE,
                    otherBusy = false,
                    onStart = {},
                    onStopAndSave = { savedPartial++ },
                    onCancel = { cancelled++ },
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.identity_security_save_partial, 16))
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        compose.onNodeWithText(resources.getString(R.string.action_cancel)).performClick()
        assertEquals(1, savedPartial)
        assertEquals(1, cancelled)
    }

    @Test fun connectedSessionDisablesStartButton() {
        val summary = Ts3IdentitySummary("fixture-uid=", keyOffset = 42L, securityLevel = 10)
        compose.setContent {
            ApplicationTheme {
                IdentitySecuritySection(
                    summary = summary,
                    state = IdentitySecurityState(),
                    useState = IdentityUseState.CONNECTION,
                    otherBusy = false,
                    onStart = {},
                    onStopAndSave = {},
                    onCancel = {},
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.identity_security_start)).assertIsNotEnabled()
    }
}
