package io.github.ts3mobile.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkUpdateOrderTest {
    @Test
    fun coordinatorNetworkStateIsUpdatedBeforeAvailabilityWakesReconnectWaiters() {
        val events = mutableListOf<String>()
        val network = DefaultNetworkState(isAvailable = true, networkKey = "network-2", generation = 2)
        applyDefaultNetworkUpdate(
            network = network,
            currentAvailable = false,
            onCoordinatorChanged = { events += "coordinator:${it.generation}" },
            onDiagnostic = { kind, generation -> events += "diagnostic:${kind.name}:$generation" },
            publishAvailable = { events += "available:$it" },
        )

        assertEquals(
            listOf("coordinator:2", "diagnostic:NETWORK_CHANGED:2", "available:true"),
            events,
        )
    }

    @Test
    fun pendingCallbackKeepsCurrentAvailabilityAndStillPublishesCoordinatorFirst() {
        val events = mutableListOf<String>()
        applyDefaultNetworkUpdate(
            network = DefaultNetworkState(isPending = true, networkKey = "network-2", generation = 3),
            currentAvailable = true,
            onCoordinatorChanged = { events += "coordinator:${it.generation}" },
            onDiagnostic = { kind, _ -> events += "diagnostic:${kind.name}" },
            publishAvailable = { events += "available:$it" },
        )

        assertEquals(listOf("coordinator:3", "diagnostic:NETWORK_PENDING", "available:true"), events)
        assertFalse(events.indexOf("available:true") < events.indexOf("coordinator:3"))
        assertTrue(events.last().startsWith("available:"))
    }
}
