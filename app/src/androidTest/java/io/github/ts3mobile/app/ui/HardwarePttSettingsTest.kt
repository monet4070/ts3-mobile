package io.github.ts3mobile.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.HardwarePttKey
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HardwarePttSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun microphoneSettingsExposesVolumeKeyPttSelectorAndNotifiesSelection() {
        var selected: HardwarePttKey = HardwarePttKey.OFF
        compose.setContent {
            ApplicationTheme {
                MicrophoneSettingsScreen(
                    state = TeamSpeakServiceState(),
                    snackbar = SnackbarHostState(),
                    onChange = { _, _ -> },
                    onBack = {},
                    hardwarePttKey = selected,
                    onHardwarePttKeyChanged = { selected = it },
                )
            }
        }

        compose.onNodeWithText(resources.getString(R.string.hardware_ptt_title))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.hardware_ptt_volume_down))
            .performScrollTo()
            .performClick()
        assertEquals(HardwarePttKey.VOLUME_DOWN, selected)

        compose.onNodeWithText(resources.getString(R.string.hardware_ptt_volume_up))
            .performScrollTo()
            .performClick()
        assertEquals(HardwarePttKey.VOLUME_UP, selected)
    }
}
