package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean

class ChannelFileTransferSlotTest {
    @Test fun manualOperationReservesTheNextSlotWithoutInterruptingTheActivePreview() {
        val slot = ChannelFileTransferSlot()
        assertNull(slot.acquire(automatic = true) { true })
        val manual = ManualRequest(slot)
        try {
            assertTrue(manual.waiting.await(2, SECONDS))
            assertEquals(ChannelFileFailure.BUSY, slot.acquire(automatic = true) { true })
            assertEquals(ChannelFileFailure.BUSY, slot.acquire(automatic = false) { true })
            slot.release()

            assertNull(manual.result.get(2, SECONDS))
            assertEquals(ChannelFileFailure.BUSY, slot.acquire(automatic = true) { true })
            slot.release()
            assertNull(slot.acquire(automatic = true) { true })
        } finally {
            slot.close()
        }
    }

    @Test fun cancelledManualReservationLetsTheNextAutomaticRequestProceed() {
        val slot = ChannelFileTransferSlot()
        assertNull(slot.acquire(automatic = true) { true })
        val live = AtomicBoolean(true)
        val manual = ManualRequest(slot, live::get)
        try {
            assertTrue(manual.waiting.await(2, SECONDS))
            live.set(false)
            assertEquals(ChannelFileFailure.SESSION_CHANGED, manual.result.get(2, SECONDS))
            slot.release()
            assertNull(slot.acquire(automatic = true) { true })
        } finally {
            slot.close()
        }
    }

    @Test fun closingTheSessionWakesTheWaitingManualRequest() {
        val slot = ChannelFileTransferSlot()
        assertNull(slot.acquire(automatic = true) { true })
        val manual = ManualRequest(slot)
        try {
            assertTrue(manual.waiting.await(2, SECONDS))
        } finally {
            slot.close()
        }

        assertEquals(ChannelFileFailure.SESSION_CHANGED, manual.result.get(2, SECONDS))
        assertEquals(ChannelFileFailure.SESSION_CHANGED, slot.acquire(automatic = true) { true })
    }

    private class ManualRequest(
        slot: ChannelFileTransferSlot,
        current: () -> Boolean = { true },
    ) {
        val waiting = CountDownLatch(1)
        val result =
            FutureTask {
                var checks = 0
                slot.acquire(automatic = false) {
                    if (++checks >= 2) waiting.countDown()
                    current()
                }
            }

        init {
            Thread(result, "Manual File Test").apply { isDaemon = true }.start()
        }
    }
}
