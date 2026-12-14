package io.github.ts3mobile.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.PROJECT_ISSUES_URL
import io.github.ts3mobile.app.openProjectIssues
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CommunityNoticeDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun noticeExposesIssueContributeAndDismissActions() {
        var issues = 0
        var repos = 0
        var dismisses = 0
        rule.setContent {
            Ts3MobileTheme {
                CommunityNoticeDialog(
                    onOpenIssues = { issues++ },
                    onOpenRepository = { repos++ },
                    onDismiss = { dismisses++ },
                )
            }
        }
        rule.onNodeWithText("Thanks for using TS3 Mobile 1.5.0").assertIsDisplayed()
        rule.onNodeWithText("Report an issue on GitHub").performClick()
        rule.onNodeWithText("View source & submit a PR").performClick()
        rule.onNodeWithText("Got it").performClick()
        rule.runOnIdle { assertEquals(listOf(1, 1, 1), listOf(issues, repos, dismisses)) }
    }

    @Test fun noticeRemainsUsableAtNarrowWidthAndLargeFontScale() {
        var dismisses = 0
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                Ts3MobileTheme(darkTheme = true) {
                    Box(Modifier.width(320.dp)) {
                        CommunityNoticeDialog(
                            onOpenIssues = {},
                            onOpenRepository = {},
                            onDismiss = { dismisses++ },
                        )
                    }
                }
            }
        }
        rule.onNodeWithText("Report an issue on GitHub").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("View source & submit a PR").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Got it").performClick()
        rule.runOnIdle { assertEquals(1, dismisses) }
    }

    @Test fun issuesActionDispatchesTheVerifiedPublicGithubIssuesUrl() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var dispatched: Intent? = null
        val monitor =
            object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                    dispatched = intent
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
        instrumentation.addMonitor(monitor)
        try {
            rule.runOnUiThread { openProjectIssues(rule.activity) }
            rule.runOnIdle {
                val intent = checkNotNull(dispatched)
                assertEquals(Intent.ACTION_VIEW, intent.action)
                assertEquals("https://github.com/monet4070/ts3-mobile/issues", intent.dataString)
                assertEquals(PROJECT_ISSUES_URL, intent.dataString)
                assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
                assertTrue(intent.extras == null || intent.extras!!.isEmpty)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
