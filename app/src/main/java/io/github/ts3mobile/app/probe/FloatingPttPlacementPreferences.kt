package io.github.ts3mobile.app.probe

import android.content.SharedPreferences

/** The unsuffixed keys are the shared 1.3.1 position. Once set, each orientation wins independently. */
internal class FloatingPttPlacementPreferences(private val preferences: SharedPreferences) {
    fun dock(landscape: Boolean): OverlayDock {
        val suffix = suffix(landscape)
        return OverlayDock(
            preferences.getBoolean("right$suffix", preferences.getBoolean("right", true)),
            preferences.getFloat("height$suffix", preferences.getFloat("height", .5f)),
        )
    }

    fun free(landscape: Boolean): OverlayFreePosition {
        val suffix = suffix(landscape)
        val dock = dock(landscape)
        return OverlayFreePosition(
            preferences.getFloat("free_x$suffix", preferences.getFloat("free_x", if (dock.right) 1f else 0f)),
            preferences.getFloat("free_y$suffix", preferences.getFloat("free_y", dock.height)),
        )
    }

    fun save(
        landscape: Boolean,
        dock: OverlayDock,
    ) {
        val suffix = suffix(landscape)
        preferences.edit().putBoolean("right$suffix", dock.right).putFloat("height$suffix", dock.height).apply()
    }

    fun save(
        landscape: Boolean,
        free: OverlayFreePosition,
    ) {
        val suffix = suffix(landscape)
        preferences.edit().putFloat("free_x$suffix", free.xFraction).putFloat("free_y$suffix", free.yFraction).apply()
    }

    private fun suffix(landscape: Boolean): String = if (landscape) "_land" else "_portrait"
}

internal fun floatingPttOpacity(
    idleOpacityPercent: Int,
    expanded: Boolean,
    active: Boolean,
): Float = if (expanded || active) 1f else idleOpacityPercent.coerceIn(FLOATING_PTT_MIN_OPACITY, FLOATING_PTT_MAX_OPACITY) / 100f
