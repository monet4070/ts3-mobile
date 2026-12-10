package io.github.ts3mobile.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class Ts3IdentitySecurityImproverTest {
    @Test fun leadingZeroBitsUsesTeamSpeakLittleEndianBitOrderInFirstNonZeroByte() {
        assertEquals(0, Ts3IdentitySecurityImprover.leadingZeroBitsLittleEndian(byteArrayOf(0x01)))
        assertEquals(1, Ts3IdentitySecurityImprover.leadingZeroBitsLittleEndian(byteArrayOf(0x02)))
        assertEquals(7, Ts3IdentitySecurityImprover.leadingZeroBitsLittleEndian(byteArrayOf(0x80.toByte())))
        assertEquals(10, Ts3IdentitySecurityImprover.leadingZeroBitsLittleEndian(byteArrayOf(0x00, 0x04)))
        assertEquals(16, Ts3IdentitySecurityImprover.leadingZeroBitsLittleEndian(byteArrayOf(0x00, 0x00)))
    }

    @Test fun improveRaisesSecurityLevelPreservesUidAndPassesCodecInspect() =
        runBlocking {
            val base = Ts3IdentityCodec.generate(securityLevel = 4)
            val before = Ts3IdentityCodec.inspect(base)
            val target = maxOf(before.securityLevel + 4, 12)
            val progressLevels = mutableListOf<Int>()

            val result =
                Ts3IdentitySecurityImprover.improve(base, target) { progress ->
                    progressLevels += progress.currentLevel
                }

            assertTrue(result.reachedTarget)
            assertTrue(result.hashesChecked > 0L)
            assertEquals(before.uid, result.summary.uid)
            assertTrue(result.summary.securityLevel >= target)
            assertTrue(result.summary.keyOffset > before.keyOffset)
            assertEquals(result.summary, Ts3IdentityCodec.inspect(result.material))
            assertTrue(progressLevels.last() >= target)
            assertFalse(result.toString().contains("V"))
        }

    @Test fun alreadySatisfiedTargetReturnsImmediatelyWithoutWork() =
        runBlocking {
            val base = Ts3IdentityCodec.generate(securityLevel = 10)
            val before = Ts3IdentityCodec.inspect(base)
            val result = Ts3IdentitySecurityImprover.improve(base, before.securityLevel)
            assertTrue(result.reachedTarget)
            assertEquals(0L, result.hashesChecked)
            assertEquals(base, result.material)
            assertEquals(before, result.summary)
        }

    @Test fun gracefulStopReturnsBestIntermediateOffsetWhenHigherLevelWasFound() =
        runBlocking {
            val base = Ts3IdentityCodec.generate(securityLevel = 2)
            val before = Ts3IdentityCodec.inspect(base)
            val stop = AtomicBoolean(false)

            val result =
                Ts3IdentitySecurityImprover.improve(
                    material = base,
                    targetLevel = 28,
                    shouldStop = { stop.get() },
                ) { progress ->
                    if (progress.currentLevel > before.securityLevel) {
                        stop.set(true)
                    }
                }

            assertFalse(result.reachedTarget)
            assertEquals(before.uid, result.summary.uid)
            assertTrue(result.summary.securityLevel > before.securityLevel)
            assertEquals(result.summary, Ts3IdentityCodec.inspect(result.material))
        }

    @Test fun coroutineCancellationStopsComputationPromptly() =
        runBlocking {
            val base = Ts3IdentityCodec.generate(securityLevel = 4)
            val started = CompletableDeferred<Unit>()
            var cancelled = false
            val job =
                launch(Dispatchers.Default) {
                    try {
                        Ts3IdentitySecurityImprover.improve(base, 30) {
                            started.complete(Unit)
                        }
                    } catch (_: CancellationException) {
                        cancelled = true
                    }
                }
            started.await()
            job.cancel()
            job.join()
            assertTrue(cancelled)
        }
}
