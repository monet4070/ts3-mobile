package io.github.ts3mobile.app.probe

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class FloatingPttPreferencesTest {
    @Test fun repeatedOpacityValuesStartAnEditOnlyWhenTheClampedValueChanges() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ptt_opacity_fixture_${UUID.randomUUID()}"
        val preferences = target.getSharedPreferences(name, Context.MODE_PRIVATE)
        var edits = 0
        val trackedPreferences =
            object : SharedPreferences by preferences {
                override fun edit(): SharedPreferences.Editor {
                    edits++
                    return preferences.edit()
                }
            }
        val context =
            object : ContextWrapper(target) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = trackedPreferences
            }
        try {
            context.floatingPttIdleOpacityPercent = 100
            context.floatingPttIdleOpacityPercent = 72
            context.floatingPttIdleOpacityPercent = 72
            context.floatingPttIdleOpacityPercent = 20
            context.floatingPttIdleOpacityPercent = 35
            assertEquals(35, context.floatingPttIdleOpacityPercent)
            assertEquals(2, edits)
        } finally {
            target.deleteSharedPreferences(name)
        }
    }

    @Test fun oldStyleChoiceSurvivesAndTheRadioChoiceUsesTheSamePreference() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureName = "ptt_style_fixture_${UUID.randomUUID()}"
        val preferences = target.getSharedPreferences(fixtureName, Context.MODE_PRIVATE)
        val context =
            object : ContextWrapper(target) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = preferences
            }
        try {
            assertEquals(FloatingPttStyle.STANDARD, context.floatingPttStyle)
            preferences.edit().putBoolean("minimal_style", true).apply()
            assertEquals(FloatingPttStyle.MINIMAL, context.floatingPttStyle)
            context.floatingPttStyle = FloatingPttStyle.STANDARD
            assertEquals(false, preferences.getBoolean("minimal_style", true))
            context.floatingPttStyle = FloatingPttStyle.MINIMAL
            assertEquals(true, preferences.getBoolean("minimal_style", false))
        } finally {
            target.deleteSharedPreferences(fixtureName)
        }
    }

    @Test fun preUpgradeSharedPositionRemainsTheFallbackUntilEachOrientationIsSaved() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ptt_placement_fixture_${UUID.randomUUID()}"
        val preferences = target.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            preferences.edit().putBoolean("right", false).putFloat("height", .25f).apply()
            val positions = FloatingPttPlacementPreferences(preferences)
            assertEquals(OverlayDock(false, .25f), positions.dock(landscape = true))
            assertEquals(OverlayFreePosition(0f, .25f), positions.free(landscape = true))
            positions.save(landscape = true, OverlayDock(true, .75f))
            positions.save(landscape = true, OverlayFreePosition(.4f, .3f))
            assertEquals(OverlayDock(false, .25f), positions.dock(landscape = false))
            positions.save(landscape = false, OverlayDock(false, .1f))
            val reopened = FloatingPttPlacementPreferences(target.getSharedPreferences(name, Context.MODE_PRIVATE))
            assertEquals(OverlayDock(true, .75f), reopened.dock(landscape = true))
            assertEquals(OverlayDock(false, .1f), reopened.dock(landscape = false))
            assertEquals(OverlayFreePosition(.4f, .3f), reopened.free(landscape = true))
        } finally {
            target.deleteSharedPreferences(name)
        }
    }
}
