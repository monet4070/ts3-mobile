package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedPlaybackWriteTest {
    private enum class Route(val type: Int) {
        MEDIA(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        CALL(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
        LE(AudioDeviceInfo.TYPE_BLE_HEADSET),
        SYSTEM(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
    }

    private class Fixture(val route: Route) {
        private val lock = Any()
        val guard =
            BluetoothPlaybackGuard().apply {
                if (route != Route.SYSTEM) select(7, requireBluetooth = true, bluetoothCall = route == Route.CALL)
            }
        var now = 0L
        var type: Int? = route.type
        var reads = 0
        var unsafe = 0
        var writes = 0
        val volumes = mutableListOf<Float>()
        val output =
            PlaybackRouteController(
                routeGuard = guard,
                lock = lock,
                clockMs = { now },
                readRoutedDevice = {
                    reads++
                    type?.let { RoutedOutput(it, 7) }
                },
                setTrackVolume = volumes::add,
                onUnsafeRoute = {
                    assertFalse(Thread.holdsLock(lock))
                    unsafe++
                },
            ).apply { initializeVolume() }

        fun write(frames: Int = 480) =
            output.writeGuarded {
                writes++
                frames
            }
    }

    @Test fun silentFallbackBetweenReadinessAndAnyWriteNeverReachesTheTrack() {
        val failures = mutableListOf<String>()
        println("GUARD route,delayMs,priorFrames,fallback,submitted,notifications,volume")
        for (route in Route.entries) {
            for (delay in 0L..9L) {
                for (prior in listOf(-1, 0, 137, 480)) {
                    for (fallback in listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) {
                        val f = Fixture(route)
                        assertTrue(f.output.isRouteReady())
                        if (prior >= 0) assertEquals(prior, f.write(prior))
                        val before = f.writes
                        f.now = delay
                        f.type = fallback
                        val written = f.write(if (prior == 137) 343 else 480)
                        val row = "$route,$delay,$prior,$fallback,$written,${f.unsafe},${f.volumes.last()}"
                        println("GUARD $row")
                        if (written != 0 || f.writes != before || f.unsafe != 1 || f.volumes.last() != 0f) failures += row
                        assertNull(f.output.onRoutingChanged())
                        assertEquals(1, f.unsafe)
                        assertEquals(0, f.write())
                    }
                }
            }
        }
        assertTrue("${failures.size} unsafe decisions, first=${failures.firstOrNull()}", failures.isEmpty())
    }

    @Test fun lostRouteCannotResumePendingPcmWhenBluetoothReturnsBeforeTheNextTick() {
        for (route in Route.entries) {
            val f = Fixture(route)
            assertTrue(f.output.isRouteReady())
            assertEquals(137, f.write(137))
            f.type = null
            assertNull(f.output.onRoutingChanged())
            f.type = route.type
            assertNull(f.output.onRoutingChanged())
            assertFalse(f.output.isRouteReady())
            assertEquals(0, f.write(343))
            assertEquals(1, f.writes)
            assertEquals(0, f.unsafe)
            assertEquals(listOf(0f, 1f, 0f), f.volumes)
            f.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            assertNull(f.output.onRoutingChanged())
            assertEquals(1, f.unsafe)
        }
    }

    @Test fun unknownAtFirstWriteRetiresThatTimelineOnly() {
        val f = Fixture(Route.MEDIA)
        assertTrue(f.output.isRouteReady())
        f.type = null
        assertEquals(0, f.write())
        f.type = f.route.type
        assertFalse(f.output.isRouteReady())
        assertEquals(0, f.write())
        assertEquals(0, f.unsafe)
        assertEquals(0f, f.volumes.last())
    }

    @Test fun actualSystemBluetoothTransitionBetweenChecksCannotGoUnobserved() {
        val f = Fixture(Route.SYSTEM)
        f.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertTrue(f.output.isRouteReady())
        f.type = f.route.type
        assertEquals(480, f.write())
        assertTrue(f.guard.expectsBluetooth())
        f.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertEquals(0, f.write())
        assertEquals(1, f.unsafe)
    }

    @Test fun switchingFromScoToMediaBetweenWritesRequiresManualRecovery() {
        val f = Fixture(Route.CALL)
        assertTrue(f.output.isRouteReady())
        assertEquals(480, f.write())
        f.type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        assertEquals(0, f.write())
        assertEquals(1, f.unsafe)
    }

    @Test fun unconfirmedTrackCanStillAcquireBluetoothOrTimeOut() {
        for (available in listOf(true, false)) {
            val f = Fixture(Route.CALL)
            f.type = null
            assertFalse(f.output.isRouteReady())
            f.now = 4999
            assertFalse(f.output.isRouteReady())
            assertEquals(0, f.unsafe)
            f.type = if (available) f.route.type else AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            f.now = 5000
            assertEquals(available, f.output.isRouteReady())
            assertEquals(if (available) 480 else 0, f.write())
            assertEquals(if (available) 0 else 1, f.unsafe)
        }
    }

    @Test fun extraWriteCheckCannotPostponeTheNextDrainCheck() {
        val f = Fixture(Route.MEDIA)
        assertTrue(f.output.isRouteReady())
        f.now = 3
        assertEquals(480, f.write())
        f.now = 10
        f.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertFalse(f.output.isRouteReady())
        assertEquals(1, f.unsafe)
        assertEquals(0f, f.volumes.last())
    }

    @Test fun measureSteadyReadinessAndWriteChecksSeparately() {
        println("COST route,writesPerTick,reads,writes,volumeChanges")
        for (route in Route.entries) {
            for (count in listOf(0, 1, 4)) {
                val f = Fixture(route)
                repeat(100) { tick ->
                    f.now = tick * 10L
                    repeat(2) { assertTrue(f.output.isRouteReady()) }
                    f.now += 3
                    repeat(count) { assertEquals(480, f.write()) }
                }
                println("COST $route,$count,${f.reads},${f.writes},${f.volumes.size}")
                assertEquals(listOf(0f, 1f), f.volumes)
                assertEquals(100 * count, f.writes)
                assertEquals(100 * (1 + count), f.reads)
                f.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                assertNull(f.output.onRoutingChanged())
                assertEquals(100 * (1 + count) + 1, f.reads)
                assertEquals(0f, f.volumes.last())
                assertEquals(0, f.write())
                assertEquals(1, f.unsafe)
            }
        }
    }
}
