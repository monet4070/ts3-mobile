package io.github.ts3mobile.app.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ts3mobile.app.service.HardwarePttController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HardwarePttPreferencesTest {
    @Test fun firstConnectedPressUsesTheStoredKeyAfterStartupRead() =
        runTest {
            val store = DeferredStore()
            val preferences = HardwarePttPreferences(store, backgroundScope)
            val startup = async { preferences.awaitInitialRead() }
            runCurrent()
            assertFalse(startup.isCompleted)

            store.allowRead.complete(Unit)
            startup.await()

            val presses = mutableListOf<Boolean>()
            assertTrue(
                HardwarePttController().onKeyEvent(
                    HardwarePttController.KEYCODE_VOLUME_DOWN,
                    HardwarePttController.ACTION_DOWN,
                    0,
                    preferences.key.value,
                    eligible = true,
                    setPttPressed = presses::add,
                ),
            )
            assertEquals(listOf(true), presses)
        }

    @Test fun startupReadDoesNotReplaceAnExplicitOffSelection() =
        runTest {
            val store = DeferredStore()
            val preferences = HardwarePttPreferences(store, backgroundScope)
            preferences.select(HardwarePttKey.OFF)
            store.allowRead.complete(Unit)
            preferences.awaitInitialRead()
            runCurrent()

            assertEquals(HardwarePttKey.OFF, preferences.key.value)
            assertEquals("OFF", store.saved.value[KEY])
        }

    private class DeferredStore : DataStore<Preferences> {
        val allowRead = CompletableDeferred<Unit>()
        val saved = MutableStateFlow(preferencesOf(KEY to "VOLUME_DOWN"))
        override val data =
            flow {
                allowRead.await()
                emitAll(saved)
            }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(saved.value).also { saved.value = it }
    }

    private companion object {
        val KEY = stringPreferencesKey("hardware_ptt_key")
    }
}
