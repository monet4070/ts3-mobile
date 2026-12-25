package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.sanitizedFailureTypes
import kotlinx.coroutines.CancellationException

/** Runs one teardown step so a component failure cannot truncate the remaining cleanup chain. */
internal fun runIsolatedTeardown(
    name: String,
    onFailure: (String) -> Unit = { System.err.println(it) },
    action: () -> Unit,
): Boolean =
    try {
        action()
        true
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        onFailure("TS3_SERVICE: $name teardown failed: ${error.sanitizedFailureTypes()}")
        false
    }
