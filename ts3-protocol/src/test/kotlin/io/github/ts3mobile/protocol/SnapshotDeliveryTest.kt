package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotDeliveryTest {
    @Test
    fun coalescesPendingSnapshotsAndAllowsAnotherDrainAfterIdle() {
        val delivery = SnapshotDelivery()
        val observed = mutableListOf<Int>()
        assertTrue(
            delivery.enqueue {
                observed += 0
                for (i in 1..100) assertFalse(delivery.enqueue { observed += i })
            },
        )
        delivery.drain()
        assertTrue(delivery.enqueue { observed += 101 })
        delivery.drain()
        assertEquals(listOf(0, 100, 101), observed)
    }

    @Test
    fun invalidationDiscardsPendingStateBeforeTheOwnerStartsDraining() {
        val delivery = SnapshotDelivery()
        val observed = mutableListOf<String>()
        assertTrue(delivery.enqueue { observed += "old" })
        delivery.invalidate()
        assertFalse(delivery.enqueue { observed += "terminal" })
        delivery.drain()
        assertEquals(listOf("terminal"), observed)
    }
}
