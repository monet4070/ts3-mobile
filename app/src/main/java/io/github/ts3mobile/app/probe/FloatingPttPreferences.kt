package io.github.ts3mobile.app.probe

import android.content.Context

internal const val FLOATING_PTT_MIN_OPACITY = 35
internal const val FLOATING_PTT_MAX_OPACITY = 100
internal const val FLOATING_PTT_DEFAULT_OPACITY = 100

internal fun Context.floatingPttPreferences() = getSharedPreferences("floating_ptt_overlay", Context.MODE_PRIVATE)

internal var Context.autoShowFloatingPtt: Boolean
    get() = floatingPttPreferences().getBoolean("auto_show", false)
    set(value) = floatingPttPreferences().edit().putBoolean("auto_show", value).apply()

internal enum class FloatingPttStyle { STANDARD, MINIMAL }

internal var Context.floatingPttStyle: FloatingPttStyle
    get() = if (floatingPttPreferences().getBoolean("minimal_style", false)) FloatingPttStyle.MINIMAL else FloatingPttStyle.STANDARD
    set(value) = floatingPttPreferences().edit().putBoolean("minimal_style", value == FloatingPttStyle.MINIMAL).apply()

internal var Context.floatingPttEdgeSnap: Boolean
    get() = floatingPttPreferences().getBoolean("edge_snap", true)
    set(value) = floatingPttPreferences().edit().putBoolean("edge_snap", value).apply()

internal var Context.floatingPttIdleOpacityPercent: Int
    get() =
        floatingPttPreferences()
            .getInt("idle_opacity", FLOATING_PTT_DEFAULT_OPACITY)
            .coerceIn(FLOATING_PTT_MIN_OPACITY, FLOATING_PTT_MAX_OPACITY)
    set(value) {
        val percent = value.coerceIn(FLOATING_PTT_MIN_OPACITY, FLOATING_PTT_MAX_OPACITY)
        val preferences = floatingPttPreferences()
        if (percent != preferences.getInt("idle_opacity", FLOATING_PTT_DEFAULT_OPACITY)) {
            preferences.edit().putInt("idle_opacity", percent).apply()
        }
    }
