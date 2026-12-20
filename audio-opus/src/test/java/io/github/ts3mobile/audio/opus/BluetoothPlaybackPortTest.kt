package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothPlaybackPortTest {
    private enum class Profile(val type: Int) {
        MEDIA(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        CALL(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
        LE(AudioDeviceInfo.TYPE_BLE_HEADSET),
    }

    private class Fixture(profile: Profile, val guard: BluetoothPlaybackGuard = BluetoothPlaybackGuard()) {
        val selected = RoutedOutput(profile.type, 7)
        val other = RoutedOutput(profile.type, 9)
        var actual: RoutedOutput? = selected
        var time = 0L
        var notifications = 0
        var writes = 0
        var reads = 0
        val volumes = mutableListOf<Float>()

        init {
            guard.select(selected.id, requireBluetooth = true, bluetoothCall = profile == Profile.CALL)
        }

        val output =
            PlaybackRouteController(
                routeGuard = guard,
                clockMs = { time },
                readRoutedDevice = {
                    reads++
                    actual
                },
                setTrackVolume = volumes::add,
                onUnsafeRoute = { notifications++ },
            ).apply { initializeVolume() }

        fun write(samples: Int) =
            output.writeGuarded {
                writes++
                samples
            }
    }

    @Test fun waitForTheRequestedPortBeforeRaisingVolume() {
        for (profile in Profile.entries) {
            val f = Fixture(profile)
            f.actual = f.other
            assertFalse(f.output.isRouteReady())
            f.time = 4999
            assertNull(f.output.onRoutingChanged())
            assertEquals(listOf(0f), f.volumes)
            assertEquals(0, f.notifications)
            f.actual = f.selected
            assertEquals(f.selected.id, f.output.onRoutingChanged())
            assertEquals(480, f.write(480))
            assertEquals(listOf(0f, 1f), f.volumes)
        }
    }

    @Test fun alternatingUnknownAndWrongPortCannotExtendStartupWait() {
        val f = Fixture(Profile.MEDIA)
        f.actual = f.other
        assertFalse(f.output.isRouteReady())
        f.actual = null
        f.time = 4999
        assertFalse(f.output.isRouteReady())
        f.actual = f.other
        f.time = 5000
        assertFalse(f.output.isRouteReady())
        assertEquals(1, f.notifications)
        assertEquals(listOf(0f), f.volumes)
    }

    @Test fun changingPortWithoutChangingProfileStopsWritesWithOrWithoutCallback() {
        val failures = mutableListOf<String>()
        println("PORT profile,callback,prior,accepted,notifications,volume")
        for (profile in Profile.entries) {
            for (callback in listOf(false, true)) {
                for (prior in listOf(-1, 0, 137, 480)) {
                    val f = Fixture(profile)
                    assertTrue(f.output.isRouteReady())
                    if (prior >= 0) assertEquals(prior, f.write(prior))
                    val before = f.writes
                    val reads = f.reads
                    f.actual = f.other
                    if (callback) f.output.onRoutingChanged()
                    val accepted = f.write(if (prior == 137) 343 else 480)
                    val row = "$profile,$callback,$prior,$accepted,${f.notifications},${f.volumes.last()}"
                    println("PORT $row")
                    if (f.writes != before || f.notifications != 1 || f.volumes.last() != 0f || f.reads != reads + 1) failures += row
                }
            }
        }
        assertTrue("${failures.size} port changes mishandled, first=${failures.firstOrNull()}", failures.isEmpty())
    }

    @Test fun returningToTheSelectedPortCannotReviveTheMutedTrack() {
        val f = Fixture(Profile.CALL)
        assertTrue(f.output.isRouteReady())
        f.actual = f.other
        assertNull(f.output.onRoutingChanged())
        f.actual = f.selected
        assertNull(f.output.onRoutingChanged())
        assertEquals(0, f.write(480))
        assertEquals(0, f.writes)
        assertEquals(1, f.notifications)
        assertEquals(listOf(0f, 1f, 0f), f.volumes)
    }

    @Test fun aNewTalkspurtStillRejectsAnotherHeadsetUntilExplicitReselection() {
        val f = Fixture(Profile.LE)
        assertTrue(f.output.isRouteReady())
        val next = Fixture(Profile.LE, f.guard)
        next.actual = next.other
        assertFalse(next.output.isRouteReady())
        assertEquals(1, next.notifications)
        f.guard.select(f.other.id, requireBluetooth = true)
        f.actual = f.other
        assertNull(f.output.onRoutingChanged())
        assertEquals(0, f.notifications)
        assertEquals(PlaybackRouteDecision.WAIT_FOR_BLUETOOTH, f.guard.evaluate(f.selected))
        assertEquals(PlaybackRouteDecision.ALLOW, f.guard.evaluate(f.other))
    }

    @Test fun automaticRoutingCanFollowBluetoothButStillRejectsSpeakerFallback() {
        val guard = BluetoothPlaybackGuard()
        for (id in listOf(7, 9)) {
            assertEquals(PlaybackRouteDecision.ALLOW, guard.evaluate(RoutedOutput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, id)))
        }
        assertEquals(PlaybackRouteDecision.MUTE, guard.evaluate(RoutedOutput(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, 1)))
    }
}
