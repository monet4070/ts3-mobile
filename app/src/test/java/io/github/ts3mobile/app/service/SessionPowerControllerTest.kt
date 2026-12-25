package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SessionPowerControllerTest {
    @Test
    fun transientWifiReleaseFailureIsRetriedWithoutRenewingCpuAfterSpeechEnds() =
        runTest {
            val cpu = FakeLock()
            val wifi = FakeWifiLock()
            val failures = mutableListOf<RuntimeException>()
            val controller =
                SessionPowerController(
                    backgroundScope,
                    cpu,
                    { testScheduler.currentTime },
                    {},
                    wifiLock = wifi,
                    onWifiLockError = failures::add,
                )
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = true)
            wifi.failNextRelease = true
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = false, wifiConnected = true)
            assertTrue(wifi.isHeld)
            assertFalse(cpu.isHeld)

            advanceTimeBy(2_000L)
            assertFalse(wifi.isHeld)
            assertFalse(cpu.isHeld)
            assertEquals(1, cpu.acquisitions)
            assertEquals(1, failures.size)
            controller.close()
        }

    @Test
    fun speechLeasesCpuAndWifiOnlyDuringConnectedPlayback() =
        runTest {
            val cpu = FakeLock()
            val wifi = FakeWifiLock()
            val controller = SessionPowerController(backgroundScope, cpu, { testScheduler.currentTime }, {}, wifiLock = wifi)
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = true)
            assertTrue(cpu.isHeld)
            assertTrue(wifi.isHeld)
            assertEquals(SessionPowerPolicy.SPEECH_LEASE_MS, cpu.lastLease)
            advanceTimeBy(31_000L)
            assertEquals(2, cpu.acquisitions)
            assertEquals(1, wifi.acquisitions)
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = false)
            assertTrue(cpu.isHeld)
            assertFalse(wifi.isHeld)
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = false, wifiConnected = true)
            assertFalse(cpu.isHeld)
            assertFalse(wifi.isHeld)
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = true)
            controller.update(false, ConnectionPhase.CONNECTED, false, speechActive = true, wifiConnected = true)
            assertFalse(cpu.isHeld)
            assertFalse(wifi.isHeld)
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = true)
            controller.close()
            assertFalse(cpu.isHeld)
            assertFalse(wifi.isHeld)
            assertEquals(wifi.acquisitions, wifi.releases)
        }

    @Test
    fun wifiAcquisitionFailureLeavesTheCpuLeaseAndAllowsRecovery() =
        runTest {
            val cpu = FakeLock()
            val wifi = FakeWifiLock().apply { failAfterAcquire = true }
            val failures = mutableListOf<RuntimeException>()
            val controller =
                SessionPowerController(
                    backgroundScope,
                    cpu,
                    { testScheduler.currentTime },
                    {},
                    wifiLock = wifi,
                    onWifiLockError = failures::add,
                )
            controller.update(false, ConnectionPhase.CONNECTED, true, speechActive = true, wifiConnected = true)
            assertTrue(cpu.isHeld)
            assertFalse(wifi.isHeld)
            assertEquals(1, failures.size)
            assertEquals(1, wifi.releases)
            wifi.failAfterAcquire = false
            advanceTimeBy(31_000L)
            assertTrue(wifi.isHeld)
            controller.close()
            assertFalse(wifi.isHeld)
        }

    @Test
    fun silentConnectedSessionRenewsUntilDisconnect() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertTrue(lock.isHeld)
            advanceTimeBy(900_001)
            runCurrent()
            assertTrue(lock.acquisitions >= 4)
            controller.update(true, ConnectionPhase.DISCONNECTING, true)
            assertFalse(lock.isHeld)
            controller.close()
        }

    @Test
    fun recoveryExpiresAndNetworkFlapsCannotResetBudget() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            advanceTimeBy(60_000)
            controller.update(true, ConnectionPhase.RECONNECTING, false)
            assertFalse(lock.isHeld)
            advanceTimeBy(30_000)
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            assertEquals(30_000L, lock.lastLease)
            advanceTimeBy(30_001)
            runCurrent()
            assertFalse(lock.isHeld)
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            assertFalse(lock.isHeld)
            controller.close()
        }

    @Test
    fun failedRetriesAndPreferenceChangesCannotRenewRecoveryBudget() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            advanceTimeBy(60_000)
            controller.update(true, ConnectionPhase.ERROR, true)
            assertFalse(lock.isHeld)
            advanceTimeBy(30_000)
            controller.update(false, ConnectionPhase.RECONNECTING, true)
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            assertEquals(30_000L, lock.lastLease)
            advanceTimeBy(30_001)
            runCurrent()
            controller.update(true, ConnectionPhase.ERROR, true)
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            assertFalse(lock.isHeld)
            controller.close()
        }

    @Test
    fun aNewUserSessionGetsAFreshBudgetAfterRecoveryWasExhausted() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            advanceTimeBy(120_001)
            runCurrent()
            controller.update(true, ConnectionPhase.ERROR, true)
            assertFalse(lock.isHeld)
            controller.startManualSession(true, true)
            assertTrue(lock.isHeld)
            assertEquals(120_000L, lock.lastLease)
            controller.update(true, ConnectionPhase.CONNECTING, true)
            assertEquals(120_000L, lock.lastLease)
            controller.close()
        }

    @Test
    fun manualSessionUsesCurrentInputsAndCannotRestartAfterClose() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(false, ConnectionPhase.DISCONNECTED, false)
            controller.startManualSession(false, true)
            assertFalse(lock.isHeld)
            controller.startManualSession(true, false)
            assertFalse(lock.isHeld)
            controller.startManualSession(true, true)
            assertTrue(lock.isHeld)
            assertEquals(120_000L, lock.lastLease)
            controller.close()
            controller.startManualSession(true, true)
            assertFalse(lock.isHeld)
        }

    @Test
    fun expiryDuringReleaseDoesNotKillSubsequentLockUpdatesOrClose() =
        runTest {
            val lock = FakeLock()
            val reports = mutableListOf<Boolean>()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, { reports += it })
            controller.update(true, ConnectionPhase.CONNECTED, true)
            lock.expireOnRelease = true
            controller.update(true, ConnectionPhase.ERROR, true)
            assertFalse(lock.isHeld)
            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertTrue(lock.isHeld)
            controller.close()
            assertEquals(listOf(true, false, true, false), reports)
        }

    @Test
    fun systemTimeoutStillReportsAReleasedLock() =
        runTest {
            val lock = FakeLock()
            val reports = mutableListOf<Boolean>()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, { reports += it })
            controller.update(true, ConnectionPhase.RECONNECTING, true)
            runCurrent()
            // Android may expire the timed lock before the renewal coroutine resumes.
            lock.isHeld = false
            advanceTimeBy(120_001)
            runCurrent()
            assertEquals(listOf(true, false), reports)
            controller.close()
        }

    @Test
    fun staleConnectedUpdateCannotReacquireAfterUserDisconnect() =
        runTest {
            val lock = FakeLock()
            var active = true
            val controller =
                SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {}, isSessionActive = { active })
            controller.update(true, ConnectionPhase.CONNECTED, true)
            active = false
            controller.update(false, ConnectionPhase.CONNECTED, false)
            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertFalse(lock.isHeld)
            controller.close()
        }

    @Test
    fun optInTerminalExitAndCloseReleaseResources() =
        runTest {
            val lock = FakeLock()
            val controller = SessionPowerController(backgroundScope, lock, { testScheduler.currentTime }, {})
            controller.update(false, ConnectionPhase.CONNECTED, true)
            assertFalse(lock.isHeld)
            controller.update(true, ConnectionPhase.CONNECTED, true)
            controller.update(true, ConnectionPhase.ERROR, true)
            assertFalse(lock.isHeld)
            controller.update(true, ConnectionPhase.CONNECTED, true)
            controller.close()
            assertFalse(lock.isHeld)
            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertFalse(lock.isHeld)
        }

    @Test
    fun cpuLockFailureIsReportedWithoutKillingSubsequentUpdates() =
        runTest {
            val lock = FakeLock().apply { failNextAcquire = true }
            val failures = mutableListOf<RuntimeException>()
            val controller =
                SessionPowerController(
                    backgroundScope,
                    lock,
                    { testScheduler.currentTime },
                    {},
                    onCpuLockError = failures::add,
                )
            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertEquals(1, failures.size)
            assertFalse(lock.isHeld)

            controller.update(true, ConnectionPhase.CONNECTED, true)
            assertTrue(lock.isHeld)
            controller.close()
            assertFalse(lock.isHeld)
        }

    private class FakeLock : SessionCpuLock {
        override var isHeld = false
        var acquisitions = 0
        var lastLease = 0L
        var expireOnRelease = false
        var failNextAcquire = false

        override fun acquire(timeoutMs: Long) {
            if (failNextAcquire) {
                failNextAcquire = false
                throw IllegalStateException("fixture wake lock failure")
            }
            isHeld = true
            acquisitions++
            lastLease = timeoutMs
        }

        override fun release() {
            isHeld = false
            if (expireOnRelease) throw RuntimeException("timed lock already expired")
        }
    }

    private class FakeWifiLock : SessionWifiLock {
        override var isHeld = false
        var acquisitions = 0
        var releases = 0
        var failAfterAcquire = false
        var failNextRelease = false

        override fun acquire() {
            acquisitions++
            isHeld = true
            check(!failAfterAcquire)
        }

        override fun release() {
            if (failNextRelease) {
                failNextRelease = false
                error("Synthetic Wi-Fi release failure")
            }
            releases++
            isHeld = false
        }
    }
}
