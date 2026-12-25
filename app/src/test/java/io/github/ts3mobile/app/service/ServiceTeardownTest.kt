package io.github.ts3mobile.app.service

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceTeardownTest {
    @Test
    fun failedComponentDoesNotSkipLaterTeardownStepsOrLeakMessages() {
        val events = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val routerClosed =
            runIsolatedTeardown("audio router", logs::add) {
                events += "router-start"
                throw IllegalStateException("private fixture detail")
            }
        runIsolatedTeardown("notifications", logs::add) { events += "notifications" }
        runIsolatedTeardown("identity lease", logs::add) { events += "lease" }

        assertFalse(routerClosed)
        assertEquals(listOf("router-start", "notifications", "lease"), events)
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("IllegalStateException"))
        assertFalse(logs.single().contains("private fixture detail"))
    }

    @Test
    fun cancellationExceptionIsNeverSwallowed() {
        val logs = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runIsolatedTeardown("cancelled step", logs::add) { throw CancellationException("fixture cancellation") }
        }
        assertTrue(logs.isEmpty())
    }
}
