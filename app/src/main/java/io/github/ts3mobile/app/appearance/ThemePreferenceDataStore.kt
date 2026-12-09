package io.github.ts3mobile.app.appearance

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.settings.resetCorruptPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val Context.appearanceDataStore by preferencesDataStore(
    name = "ts3_appearance",
    corruptionHandler = resetCorruptPreferences("appearance"),
)

internal fun themePreferenceStore(context: Context): ThemePreferenceStore =
    ThemePreferenceDataStore(context.applicationContext.appearanceDataStore)

private const val APPEARANCE_BOOT_PREFS = "ts3_appearance_boot"
private const val APPEARANCE_BOOT_THEME_KEY = "theme"

internal fun readCachedThemeMode(context: Context): ThemeMode {
    val stored =
        context.applicationContext
            .getSharedPreferences(APPEARANCE_BOOT_PREFS, Context.MODE_PRIVATE)
            .getString(APPEARANCE_BOOT_THEME_KEY, null)
    return ThemeMode.entries.firstOrNull { it.stored == stored } ?: ThemeMode.LIGHT
}

internal fun syncPlatformThemeMode(
    context: Context,
    mode: ThemeMode,
) {
    val appContext = context.applicationContext
    appContext
        .getSharedPreferences(APPEARANCE_BOOT_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(APPEARANCE_BOOT_THEME_KEY, mode.stored)
        .apply()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val uiModeManager = appContext.getSystemService(UiModeManager::class.java) ?: return
        val nightMode =
            when (mode) {
                ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            }
        runCatching { uiModeManager.setApplicationNightMode(nightMode) }
    }
}

/** Unsupported values are preserved until explicit reset. Corrupt containers are recreated by DataStore. */
internal class ThemePreferenceDataStore(private val store: DataStore<Preferences>) : ThemePreferenceStore {
    override suspend fun read(): ThemeMode = withContext(Dispatchers.IO) { decode(store.data.first()) }

    override suspend fun write(
        mode: ThemeMode,
        reset: Boolean,
    ) {
        withContext(Dispatchers.IO) {
            store.edit {
                if (reset) it.clear() else decode(it)
                it[version] = 1
                it[theme] = mode.stored
            }
        }
    }

    private fun decode(preferences: Preferences): ThemeMode {
        if (preferences[version] == null) {
            require(preferences.asMap().isEmpty()) { "Missing appearance version" }
            return ThemeMode.LIGHT
        }
        require(preferences[version] == 1) { "Unsupported appearance version" }
        val value = preferences[theme] ?: return ThemeMode.LIGHT
        return requireNotNull(ThemeMode.entries.firstOrNull { it.stored == value }) { "Unsupported appearance mode" }
    }

    private companion object {
        val version = intPreferencesKey("version")
        val theme = stringPreferencesKey("theme")
    }
}
