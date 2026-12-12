package io.github.ts3mobile.app.settings

import android.content.Context

internal object ModerationPreferences {
    private const val PREFS_NAME = "ts3_moderation_preferences"
    private const val KEY_ENABLED = "show_admin_actions"

    fun isEnabled(context: Context): Boolean =
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
        } catch (_: Exception) {
            false
        }

    fun setEnabled(
        context: Context,
        enabled: Boolean,
    ) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        } catch (_: Exception) {
            // Non-critical UI preference; fail closed to false on error.
        }
    }
}
