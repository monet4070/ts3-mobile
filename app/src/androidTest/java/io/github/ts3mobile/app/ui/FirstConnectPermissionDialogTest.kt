package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FirstConnectPermissionDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun listenFirstDismissesTheGuideWithoutRequestingAnyPermission() {
        val events = mutableListOf<String>()
        rule.setContent {
            Ts3MobileTheme {
                FirstConnectPermissionDialog(
                    status = FirstConnectPermissionStatus(false, false, false),
                    onRequestMicrophone = { events += "microphone" },
                    onOpenBackgroundSettings = { events += "background" },
                    onOpenAppSettings = { events += "settings" },
                    onOpenOverlaySettings = { events += "overlay" },
                    onDismiss = { events += "dismiss" },
                )
            }
        }

        rule.onNodeWithText("Listen first").assertIsDisplayed()
        rule.onNodeWithTag("first_connect_listen_first").performClick()
        rule.runOnIdle { assertEquals(listOf("dismiss"), events) }
    }

    @Test fun primaryActionGuidesThroughMicrophoneBackgroundAndOverlayInOrder() {
        val status = mutableStateOf(FirstConnectPermissionStatus(false, false, false))
        val events = mutableListOf<String>()
        rule.setContent {
            Ts3MobileTheme {
                FirstConnectPermissionDialog(
                    status = status.value,
                    onRequestMicrophone = {
                        events += "mic"
                        status.value = status.value.copy(microphoneGranted = true)
                    },
                    onOpenBackgroundSettings = {
                        events += "bg"
                        status.value = status.value.copy(backgroundExempt = true)
                    },
                    onOpenAppSettings = { events += "app" },
                    onOpenOverlaySettings = {
                        events += "overlay"
                        status.value = status.value.copy(overlayGranted = true)
                    },
                    onDismiss = { events += "dismiss" },
                )
            }
        }

        rule.onNodeWithText("Allow microphone").assertIsDisplayed()
        rule.onNodeWithTag("first_connect_perm_primary").performClick()
        rule.onNodeWithText("Enable background voice").assertIsDisplayed()
        rule.onNodeWithTag("first_connect_perm_primary").performClick()
        rule.onNodeWithText("Enable floating window").assertIsDisplayed()
        rule.onNodeWithTag("first_connect_perm_primary").performClick()
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithTag("first_connect_perm_primary").performClick()

        rule.runOnIdle {
            assertEquals(listOf("mic", "bg", "overlay", "dismiss"), events)
        }
    }
}
