package io.github.ts3mobile.app.service

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineConnectedSessionTest {
    @Test fun standaloneSessionWaitsForBackgroundCleanupBeforeReturning() {
        lateinit var observer: Job
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.withOfflineConnectedSession(publishNotification = false, awaitServiceShutdown = true) { service, _ ->
            observer =
                service.serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        // Model a slow notification cancellation after the main thread becomes idle.
                        withContext(NonCancellable) { delay(150) }
                    }
                }
        }
        assertTrue("Service cleanup escaped the fixture", observer.isCompleted)
    }
}
