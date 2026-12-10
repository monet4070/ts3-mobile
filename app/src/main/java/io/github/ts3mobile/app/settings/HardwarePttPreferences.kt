package io.github.ts3mobile.app.settings

import android.content.Context
import androidx.annotation.MainThread
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.hardwarePttDataStore by preferencesDataStore(
    name = "ts3_hardware_ptt",
    corruptionHandler = resetCorruptPreferences("hardware_ptt"),
)

internal fun hardwarePttPreferences(
    context: Context,
    scope: CoroutineScope,
): HardwarePttPreferences = HardwarePttPreferences(context.applicationContext.hardwarePttDataStore, scope)

enum class HardwarePttKey {
    OFF,
    VOLUME_DOWN,
    VOLUME_UP,
}

internal class HardwarePttPreferences(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
) {
    private val mutableKey = MutableStateFlow(HardwarePttKey.OFF)
    val key = mutableKey.asStateFlow()
    private var selectedDuringLoad = false

    private val initialRead =
        scope.launch {
            val loaded =
                try {
                    parseKey(store.data.first()[KEY_PREF])
                } catch (_: IOException) {
                    System.err.println("TS3_PREFERENCES: could not read hardware PTT preference")
                    HardwarePttKey.OFF
                }
            if (!selectedDuringLoad) mutableKey.value = loaded
        }

    suspend fun awaitInitialRead() = initialRead.join()

    @MainThread
    fun select(next: HardwarePttKey) {
        selectedDuringLoad = true
        mutableKey.value = next
        scope.launch {
            try {
                store.edit { prefs -> prefs[KEY_PREF] = next.name }
            } catch (_: IOException) {
                // Keep in-memory choice; DataStore write failure must not crash foreground audio.
            }
        }
    }

    private companion object {
        val KEY_PREF = stringPreferencesKey("hardware_ptt_key")

        fun parseKey(raw: String?): HardwarePttKey = HardwarePttKey.entries.firstOrNull { it.name == raw } ?: HardwarePttKey.OFF
    }
}
