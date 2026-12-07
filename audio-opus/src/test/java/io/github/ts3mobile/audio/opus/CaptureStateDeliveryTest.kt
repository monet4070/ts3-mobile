package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CaptureStateDeliveryTest {
    @Test fun observerErrorCannotPermanentlyWedgeTheDispatcher() {
        val captured = MicrophoneCaptureState(capturing = true)
        val released = MicrophoneCaptureState()
        val delivered = mutableListOf<MicrophoneCaptureState>()
        val delivery =
            CaptureStateDelivery {
                if (it == captured) throw AssertionError("fixture observer failure")
                delivered += it
            }
        delivery.offer(captured)
        assertThrows(AssertionError::class.java, delivery::dispatch)

        delivery.offer(released)
        delivery.dispatch()

        assertEquals(listOf(released), delivered)
    }

    @Test(timeout = 5_000)
    fun slowObserverAllowsNewSnapshotsAndReceivesTheLatestOneInOrder() {
        val first = MicrophoneCaptureState(capturing = true)
        val intermediate = first.copy(transmitting = true)
        val released = MicrophoneCaptureState()
        val entered = CountDownLatch(1)
        val allowDelivery = CountDownLatch(1)
        val delivered = CopyOnWriteArrayList<MicrophoneCaptureState>()
        val delivery =
            CaptureStateDelivery {
                if (it == first) {
                    entered.countDown()
                    allowDelivery.await()
                }
                delivered += it
            }
        delivery.offer(first)
        val worker =
            Thread(delivery::dispatch).apply {
                isDaemon = true
                start()
            }

        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            delivery.offer(intermediate)
            delivery.dispatch()
            delivery.offer(released)
            delivery.dispatch()
            assertTrue(delivered.isEmpty())
        } finally {
            allowDelivery.countDown()
            worker.join(2000)
        }
        assertEquals(listOf(first, released), delivered)
    }
}
