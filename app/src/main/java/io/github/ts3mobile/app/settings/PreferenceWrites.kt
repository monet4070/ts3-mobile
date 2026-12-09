package io.github.ts3mobile.app.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Enqueue edits in call order, including edits submitted while the store is loading. */
internal class PreferenceWrites(scope: CoroutineScope) {
    private val operations = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (operation in operations) operation()
        }.invokeOnCompletion { operations.cancel() }
    }

    fun submit(operation: suspend () -> Unit) {
        if (operations.trySend(operation).isFailure) {
            System.err.println("TS3_STORAGE: preference writer is unavailable")
        }
    }
}
