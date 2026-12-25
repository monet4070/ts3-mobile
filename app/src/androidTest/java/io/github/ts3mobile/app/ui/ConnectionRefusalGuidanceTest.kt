package io.github.ts3mobile.app.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ConnectionFailureCategory
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class ConnectionRefusalGuidanceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun bannedCategoryShowsBanGuidanceWithoutSecurityLevelAdvice() {
        for (locale in listOf("en", "zh-CN")) {
            val context = localizedContext(locale)
            val state =
                TeamSpeakServiceState(
                    status =
                        ConnectionStatus(
                            ConnectionPhase.ERROR,
                            detail = "connection failed, you are banned",
                            category = ConnectionFailureCategory.BANNED,
                        ),
                )
            val text = checkNotNull(state.resolveStatusText(context))
            assertEquals(context.getString(R.string.status_banned), text)
            assertFalse(text.contains("security level", ignoreCase = true))
            assertFalse(text.contains("安全等级"))
            assertTrue(text, text.contains(if (locale == "en") "ban" else "封禁", ignoreCase = true))
        }
    }

    @Test
    fun insufficientSecurityLevelCategoryKeepsTheSecurityLevelGuidance() {
        val context = localizedContext("en")
        val state =
            TeamSpeakServiceState(
                status =
                    ConnectionStatus(
                        ConnectionPhase.ERROR,
                        detail = "connection failed, insufficient identity security level",
                        category = ConnectionFailureCategory.INSUFFICIENT_IDENTITY_SECURITY_LEVEL,
                    ),
            )
        assertEquals(context.getString(R.string.status_security_level_too_low), state.resolveStatusText(context))
    }

    private fun localizedContext(locale: String) =
        rule.activity.createConfigurationContext(
            Configuration(rule.activity.resources.configuration).apply { setLocale(Locale.forLanguageTag(locale)) },
        )
}
