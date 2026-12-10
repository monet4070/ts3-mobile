package io.github.ts3mobile.app.identity

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.SettingsPage
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.protocol.Ts3IdentitySummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class IdentitySecuritySectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun backDuringUpgradeConfirmsAndClosesOnlyAfterPartialProgressIsSaved() {
        var saved = 0
        var closed = 0
        var state by mutableStateOf(IdentitySecurityState(status = IdentitySecurityStatus.RUNNING, startLevel = 10, currentLevel = 16))
        compose.setContent {
            ApplicationTheme {
                val onClose =
                    identitySecurityCloseAction(
                        state = state,
                        onStopAndSave = {
                            saved++
                            state = state.copy(status = IdentitySecurityStatus.SAVING)
                        },
                        onCancel = {},
                        onClose = { closed++ },
                    )
                SettingsPage(R.string.identity_title, onBack = onClose) {}
            }
        }

        val back = compose.onNodeWithContentDescription(resources.getString(R.string.settings_back))
        val save = compose.onNodeWithText(resources.getString(R.string.identity_security_leave_save))
        back.performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_leave_title)).assertIsDisplayed()
        save.performClick()
        compose.runOnIdle {
            assertEquals(1, saved)
            assertEquals(0, closed)
            state = state.copy(status = IdentitySecurityStatus.FAILED)
        }
        compose.runOnIdle { assertEquals(0, closed) }

        compose.runOnIdle { state = state.copy(status = IdentitySecurityStatus.RUNNING) }
        back.performClick()
        save.performClick()
        compose.runOnIdle {
            assertEquals(2, saved)
            assertEquals(0, closed)
            state = state.copy(status = IdentitySecurityStatus.PARTIAL_SAVED)
        }
        compose.runOnIdle { assertEquals(1, closed) }
    }

    @Test fun backCanKeepComputingOrStopAndExitWithoutSaving() {
        var cancelled = 0
        var closed = 0
        compose.setContent {
            ApplicationTheme {
                val onClose =
                    identitySecurityCloseAction(
                        state = IdentitySecurityState(status = IdentitySecurityStatus.RUNNING, startLevel = 10, currentLevel = 10),
                        onStopAndSave = { error("No progress to save") },
                        onCancel = { cancelled++ },
                        onClose = { closed++ },
                    )
                SettingsPage(R.string.identity_title, onBack = onClose) {}
            }
        }
        val back = compose.onNodeWithContentDescription(resources.getString(R.string.settings_back))
        back.performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_leave_save)).assertDoesNotExist()
        compose.onNodeWithText(resources.getString(R.string.identity_security_leave_continue)).performClick()
        compose.runOnIdle {
            assertEquals(0, cancelled)
            assertEquals(0, closed)
        }

        back.performClick()
        compose.onNodeWithText(resources.getString(R.string.identity_security_leave_stop)).performClick()
        compose.runOnIdle {
            assertEquals(1, cancelled)
            assertEquals(1, closed)
        }
    }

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
