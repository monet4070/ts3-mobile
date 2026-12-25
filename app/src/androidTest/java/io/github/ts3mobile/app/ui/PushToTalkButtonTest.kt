package io.github.ts3mobile.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PushToTalkButtonTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun button() = rule.onNode(hasClickAction())

    @Test fun transmissionJitterStillReleasesOnPhysicalLift() {
        val events = mutableListOf<Boolean>()
        var transmitting by mutableStateOf(false)
        rule.setContent {
            TestVerifiedFileTheme(darkTheme = false) {
                PushToTalkButton(transmitting, { events += it }, enabled = true)
            }
        }
        button().performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(listOf(true), events) }
        rule.runOnIdle { transmitting = true }
        rule.runOnIdle { transmitting = false }
        rule.runOnIdle { transmitting = true }
        button().performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun becomingEnabledAfterRecompositionAcceptsTheNextTouch() {
        val events = mutableListOf<Boolean>()
        var enabled by mutableStateOf(false)
        rule.setContent {
            TestVerifiedFileTheme(darkTheme = false) {
                PushToTalkButton(false, { events += it }, enabled = enabled)
            }
        }
        button().performTouchInput {
            down(center)
            advanceEventTime(100)
            up()
        }
        rule.runOnIdle {
            assertTrue("Disabled press sent $events", events.none { it })
            events.clear()
            enabled = true
        }
        button().performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(listOf(true), events) }
        button().performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }

    @Test fun becomingDisabledReleasesAndRejectsLaterTouches() {
        val events = mutableListOf<Boolean>()
        var enabled by mutableStateOf(true)
        rule.setContent {
            TestVerifiedFileTheme(darkTheme = false) {
                PushToTalkButton(false, { events += it }, enabled = enabled)
            }
        }
        button().performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(listOf(true), events) }
        rule.runOnIdle { enabled = false }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
        button().performTouchInput { up() }
        button().performTouchInput {
            down(center)
            advanceEventTime(100)
            up()
        }
        rule.runOnIdle { assertEquals(listOf(true, false), events) }
    }
}
