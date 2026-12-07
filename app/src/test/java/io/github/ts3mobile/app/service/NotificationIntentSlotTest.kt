package io.github.ts3mobile.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NotificationIntentSlotTest {
    @Test fun slotReusesCurrentActionAndCancelsEachRetiredActionOnce() {
        val cancelled = mutableListOf<Any>()
        val slot = NotificationIntentSlot(create = { Any() }, cancel = { cancelled += it })
        val first = slot.get("first")
        assertSame(first, slot.get("first"))

        val second = slot.get("second")
        assertEquals(listOf(first), cancelled)
        assertSame(second, slot.get("second"))

        slot.clear()
        slot.clear()
        assertEquals(listOf(first, second), cancelled)
    }
}
