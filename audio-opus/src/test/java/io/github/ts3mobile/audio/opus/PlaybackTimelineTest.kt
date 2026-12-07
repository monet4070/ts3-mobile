package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTimelineTest {
    @Test fun firstWriteToHeadUsesAcceptedWriteAndEmitsOnlyOnce() {
        val output = FakePlaybackOutput()
        output.writeResults.addAll(listOf(0, 1))
        val stats = ReceiveStats()
        val delays = mutableListOf<Long>()
        stats.observer =
            object : AudioDiagnosticsObserver {
                override fun onEvent(
                    kind: AudioDiagnosticEventKind,
                    value: Long,
                ) {
                    if (kind == AudioDiagnosticEventKind.FIRST_WRITE_TO_HEAD_US) delays += value
                }

                override fun onStopped(snapshot: AudioReceiveDiagnostics) = Unit
            }
        var clock = 0L
        val timeline = PlaybackTimeline(output, receiveStats = stats, clockNanos = { clock })
        timeline.start(clock)
        timeline.tick(shortArrayOf(7), clock)
        clock = TICK
        timeline.tick(null, clock)
        assertTrue(delays.isEmpty())
        output.playbackHead = 1L
        clock = 3 * TICK
        timeline.tick(null, clock)
        timeline.tick(null, 4 * TICK)
        assertEquals(listOf(20_000L), delays)
    }

    @Test
    fun temporaryStarvationPreservesSubmittedTailAndResumesWithoutFlush() {
        listOf(10L, 20L, 40L).forEach { gapMs ->
            val output = FakePlaybackOutput()
            val timeline = PlaybackTimeline(output)
            timeline.start()
            timeline.tick(shortArrayOf(11, 22, 33), 0L)
            timeline.tick(null, TICK)
            timeline.tick(null, TICK + gapMs * MILLIS)
            assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
            assertEquals(0, output.discardCount)
            timeline.tick(shortArrayOf(44), TICK + gapMs * MILLIS)
            assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
            assertArrayEquals(shortArrayOf(11, 22, 33, 44), output.accepted.toShortArray())
        }
    }

    @Test
    fun bluetoothResumesAfterShortStarvationWithoutRecreatingOrFillingTheOutput() {
        val output = FakePlaybackOutput().apply { routedKind = AudioRouteKind.BLUETOOTH }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(11, 22), 0L)
        output.playbackHead = 2
        for (gapMs in 10L..380L step 10) timeline.tick(null, gapMs * MILLIS)

        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
        assertEquals(0, output.discardCount)
        assertEquals(1, output.writeCalls)
        timeline.tick(shortArrayOf(33, 44), 390 * MILLIS)

        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(2, output.writeCalls)
        assertArrayEquals(shortArrayOf(11, 22, 33, 44), output.accepted.toShortArray())
    }

    @Test
    fun bluetoothDrainsAfterTheBoundedGapWithoutAppendingSilence() {
        val output = FakePlaybackOutput().apply { routedKind = AudioRouteKind.BLUETOOTH }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(11), 0L)
        output.playbackHead = 1
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + 499 * MILLIS)
        assertEquals(0, output.discardCount)
        timeline.tick(null, TICK + 500 * MILLIS)

        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1, output.discardCount)
        assertEquals(1, output.writeCalls)
    }

    @Test
    fun naturalEndWaitsForAllAcceptedSamplesBeforeDiscarding() {
        val output = FakePlaybackOutput()
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(ShortArray(480) { 12 }, 0L)
        timeline.tick(null, TICK)
        output.playbackHead = 240L
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        assertEquals(0, output.discardCount)
        output.playbackHead = 479L
        timeline.tick(null, 80 * MILLIS)
        assertEquals(0, output.discardCount)
        output.playbackHead = 480L
        timeline.tick(null, 90 * MILLIS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(480L, timeline.playedFrames)
        assertEquals(1, output.discardCount)
        assertEquals(0L, timeline.drainTimeoutCount)
    }

    @Test
    fun stalledPlaybackTimesOutWithinFiveHundredMillisecondsWithoutAppendingSilence() {
        val output = FakePlaybackOutput()
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(ShortArray(480), 0L)
        timeline.tick(null, TICK)
        val drainAt = TICK + PlaybackTimeline.RECOVERY_NANOS
        timeline.tick(null, drainAt)
        timeline.tick(null, drainAt + PlaybackTimeline.MAX_DRAIN_NANOS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1L, timeline.drainTimeoutCount)
        assertEquals(480L, timeline.submittedFrames)
        assertEquals(1, output.writeCalls)
    }

    @Test
    fun validSpeechDuringDrainResumesWithoutDiscarding() {
        val output = FakePlaybackOutput()
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(shortArrayOf(7), 0L)
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        timeline.tick(shortArrayOf(8), 80 * MILLIS)
        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(0, output.discardCount)
        assertArrayEquals(shortArrayOf(7, 8), output.accepted.toShortArray())
    }

    @Test
    fun partialAndZeroWritesCountOnlyAcceptedSamplesAndNeverReplayTheirPrefix() {
        val output = FakePlaybackOutput()
        output.writeResults.addAll(listOf(2, 0))
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(shortArrayOf(1, 2, 3, 4, 5), 0L)
        assertEquals(2L, timeline.submittedFrames)
        assertFalse(timeline.acceptsPcm)
        timeline.tick(null, TICK)
        assertEquals(5L, timeline.submittedFrames)
        assertTrue(timeline.acceptsPcm)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5), output.accepted.toShortArray())
    }

    @Test
    fun repeatedZeroWritesHaveADeadlineAndDoNotBusySpin() {
        val output = FakePlaybackOutput().apply { maxWriteSamples = 0 }
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(shortArrayOf(1), 0L)
        repeat(9) { index -> timeline.tick(null, (index + 1) * TICK) }
        assertEquals(10, output.writeCalls)
        assertEquals(0L, timeline.submittedFrames)
        assertThrows(IllegalStateException::class.java) {
            timeline.tick(null, PlaybackTimeline.WRITE_TIMEOUT_NANOS)
        }
        assertEquals(11, output.writeCalls)
    }

    @Test fun lateWakeWithHeadProgressWritesOnlyTheFreshUnsubmittedSuffix() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(2, 0)) }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(1, 2, 3, 4), 0L, 0L)
        output.playbackHead = 2
        timeline.tick(null, 110 * MILLIS)
        assertEquals(listOf<Short>(1, 2, 3, 4), output.accepted)
        assertEquals(2L, timeline.playedFrames)
        assertTrue(timeline.acceptsPcm)
    }

    @Test fun expiredSuffixIsNeverUsedToProbeAnOtherwiseHealthyOutput() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(2, 0)) }
        val stats = ReceiveStats()
        val timeline = PlaybackTimeline(output, receiveStats = stats)
        val mixedAt = PlaybackTimeline.MAX_PCM_AGE_NANOS - 100 * MILLIS
        timeline.start(mixedAt)
        timeline.tick(shortArrayOf(1, 2, 3, 4), mixedAt, 0L)
        timeline.tick(null, mixedAt + 110 * MILLIS)
        assertEquals(2, output.writeCalls)
        assertEquals(2L, stats.counters()[AudioReceiveCounter.OUTPUT_EXPIRED_PCM_SAMPLES])
        assertTrue(timeline.acceptsPcm)
        val resumedAt = mixedAt + 120 * MILLIS
        timeline.tick(shortArrayOf(5, 6), resumedAt, resumedAt)
        assertEquals(listOf<Short>(1, 2, 5, 6), output.accepted)
    }

    @Test fun droppingExpiredMediaDoesNotResetTheBudgetForAnOutputThatStillCannotWrite() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(2, 0)) }
        val timeline = PlaybackTimeline(output)
        val mixedAt = PlaybackTimeline.MAX_PCM_AGE_NANOS - 100 * MILLIS
        timeline.start(mixedAt)
        timeline.tick(shortArrayOf(1, 2, 3, 4), mixedAt, 0L)
        output.maxWriteSamples = 0
        timeline.tick(null, mixedAt + 110 * MILLIS)
        val resumedAt = mixedAt + 120 * MILLIS
        assertThrows(IllegalStateException::class.java) {
            timeline.tick(shortArrayOf(5, 6), resumedAt, resumedAt)
        }
        assertEquals(3, output.writeCalls)
    }

    @Test
    fun coldBluetoothKeepsPendingSpeechUntilConsumptionThenUsesNormalDeadline() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(2, 0)) }
        val timeline = PlaybackTimeline(output.apply { routedKind = AudioRouteKind.BLUETOOTH })
        timeline.start(0L)
        timeline.tick(shortArrayOf(1, 2, 3), 0L)
        output.maxWriteSamples = 0
        for (elapsed in 10L..1110L step 10) timeline.tick(null, elapsed * MILLIS)
        assertEquals(listOf<Short>(1, 2), output.accepted)
        assertEquals(0L, timeline.playedFrames)
        assertEquals(0, output.discardCount)

        output.playbackHead = 2L
        val readyAt = 1120 * MILLIS
        timeline.tick(null, readyAt)
        timeline.tick(null, readyAt + 200 * MILLIS)
        timeline.tick(null, readyAt + PlaybackTimeline.BLUETOOTH_WRITE_TIMEOUT_NANOS - TICK)
        assertThrows(IllegalStateException::class.java) {
            timeline.tick(null, readyAt + PlaybackTimeline.BLUETOOTH_WRITE_TIMEOUT_NANOS)
        }
    }

    @Test fun bluetoothWritesCanRecoverFromTwoHundredMillisecondBackpressure() {
        val output = FakePlaybackOutput().apply { routedKind = AudioRouteKind.BLUETOOTH }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(1), 0L)
        output.playbackHead = 1L
        output.maxWriteSamples = 0
        timeline.tick(shortArrayOf(2), TICK, TICK)
        timeline.tick(null, 200 * MILLIS)
        output.maxWriteSamples = Int.MAX_VALUE
        timeline.tick(null, 210 * MILLIS)
        assertEquals(listOf<Short>(1, 2), output.accepted)
        assertEquals(0, output.discardCount)
    }

    @Test fun shortBluetoothUtteranceMeetsStartThresholdAndDrainsWithoutCountingPaddingAsSpeech() {
        for (speechFrames in listOf(960, 1920)) {
            val output =
                FakePlaybackOutput().apply {
                    routedKind = AudioRouteKind.BLUETOOTH
                    startThresholdFrames = 1920
                }
            val stats = ReceiveStats()
            val timeline = PlaybackTimeline(output, receiveStats = stats)
            timeline.start(0L)
            timeline.tick(ShortArray(speechFrames) { 1 }, 0L)
            timeline.tick(null, TICK)
            timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS - MILLIS)
            assertEquals(speechFrames.toLong(), output.acceptedFrames)

            val drainTick = TICK + PlaybackTimeline.RECOVERY_NANOS
            timeline.tick(null, drainTick)
            assertEquals(1920L, output.acceptedFrames)
            assertTrue(output.accepted.take(speechFrames).all { it.toInt() == 1 })
            assertTrue(output.accepted.drop(speechFrames).all { it.toInt() == 0 })
            output.playbackHead = output.acceptedFrames
            timeline.tick(null, drainTick + TICK)
            timeline.tick(null, 600 * MILLIS)
            assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
            assertEquals(0L, timeline.drainTimeoutCount)
            assertEquals(speechFrames.toLong(), timeline.playedFrames)
            assertEquals(speechFrames.toLong(), stats.counters()[AudioReceiveCounter.OUTPUT_SAMPLES])
        }
    }

    @Test fun delayedSecondOpeningPacketDoesNotInsertSilenceBeforeRecoveryExpires() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                startThresholdFrames = 1920
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 7 }, 0L)
        timeline.tick(null, TICK)
        timeline.tick(null, 2 * TICK)
        assertEquals(960L, output.acceptedFrames)
        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)

        timeline.tick(ShortArray(960) { 9 }, 3 * TICK)
        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(1920L, output.acceptedFrames)
        assertTrue(output.accepted.take(960).all { it.toInt() == 7 })
        assertTrue(output.accepted.drop(960).all { it.toInt() == 9 })
    }

    @Test fun bluetoothMediaShortStarvationStaysInRecoveryWithoutInjectingSilence() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 5 }, 0L)
        output.playbackHead = 960L

        for (elapsedMs in 10L..60L step 10) {
            timeline.tick(null, elapsedMs * MILLIS)
            assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
            assertEquals(960L, output.acceptedFrames)
        }

        timeline.tick(ShortArray(480) { 6 }, 65 * MILLIS)
        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(1440L, output.acceptedFrames)
        assertTrue(output.accepted.none { it.toInt() == 0 })
    }

    @Test fun bluetoothMediaKeepAliveFeedsFullFortyMillisecondBatches() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 3 }, 0L)
        output.playbackHead = 960L
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)
        assertEquals(960L + PlaybackTimeline.BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES, output.acceptedFrames)

        var now = TICK + PlaybackTimeline.RECOVERY_NANOS
        repeat(5) {
            val batchFrames = 1920L
            val headBeforeBatch = output.playbackHead
            if (output.acceptedFrames - headBeforeBatch >= batchFrames) output.playbackHead += batchFrames
            assertEquals(headBeforeBatch + batchFrames, output.playbackHead)
            assertTrue(output.acceptedFrames > output.playbackHead)
            now += 40 * MILLIS
            timeline.tick(null, now)
            assertEquals(PlaybackTimeline.BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES.toLong(), output.acceptedFrames - output.playbackHead)
        }
        assertEquals(960L, timeline.submittedFrames)
        assertEquals(960L, timeline.playedFrames)
    }

    @Test fun bluetoothMediaKeepAliveFitsTheEffectiveOutputBuffer() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
                bufferSizeFrames = 1920
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960), 0L)
        output.playbackHead = 960L
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)

        assertEquals(1920L, output.acceptedFrames - output.playbackHead)
    }

    @Test fun bluetoothMediaKeepAliveTopsUpAcrossPartialWritesAndResumesSpeech() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 4 }, 0L)
        output.playbackHead = 960L
        timeline.tick(null, TICK)
        output.maxWriteSamples = 480
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)
        val cushion = PlaybackTimeline.BLUETOOTH_KEEP_ALIVE_CUSHION_FRAMES.toLong()
        assertEquals(cushion, output.acceptedFrames - output.playbackHead)

        for (tick in 2L..4L) {
            output.playbackHead += 960
            assertTrue(output.acceptedFrames > output.playbackHead)
            timeline.tick(null, tick * TICK + PlaybackTimeline.RECOVERY_NANOS)
            assertEquals(cushion, output.acceptedFrames - output.playbackHead)
        }

        output.maxWriteSamples = Int.MAX_VALUE
        timeline.tick(ShortArray(480) { 8 }, 5 * TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(1440L, timeline.submittedFrames)
    }

    @Test fun shortBluetoothUtteranceSurvivesColdStartupBeforeDraining() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                startThresholdFrames = 1920
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 2 }, 0L)
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        assertEquals(1920L, output.acceptedFrames)

        for (elapsedMs in 80L..990L step 10) {
            timeline.tick(null, elapsedMs * MILLIS)
            assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        }
        output.playbackHead = 480L
        timeline.tick(null, 1000 * MILLIS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        assertEquals(0L, timeline.drainTimeoutCount)

        output.playbackHead = 1920L
        timeline.tick(null, 1030 * MILLIS)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)
        assertEquals(0L, timeline.drainTimeoutCount)
        assertEquals(960L, timeline.playedFrames)
    }

    @Test fun firstBluetoothHeadProgressAfterALateTickStartsAFreshBoundedDrain() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                startThresholdFrames = 1920
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960) { 2 }, 0L)
        for (time in 10L..100L step 10) timeline.tick(null, time * MILLIS)
        assertEquals(1920L, output.acceptedFrames)

        output.playbackHead = 480L
        timeline.tick(null, 280 * MILLIS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        assertEquals(0L, timeline.drainTimeoutCount)
        assertEquals(480L, timeline.playedFrames)

        output.playbackHead = 960L
        timeline.tick(null, 300 * MILLIS)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)
        assertEquals(960L, timeline.playedFrames)
    }

    @Test fun firstBluetoothHeadProgressDoesNotMakeDrainUnbounded() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                startThresholdFrames = 1920
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960), 0L)
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        output.playbackHead = 480L
        timeline.tick(null, 280 * MILLIS)
        output.playbackHead = 720L
        timeline.tick(null, 400 * MILLIS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        timeline.tick(null, 410 * MILLIS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1L, timeline.drainTimeoutCount)
    }

    @Test fun keepAliveBackpressureAfterAPartialWritePreservesQueuedSilence() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960), 0L)
        output.playbackHead = 960
        timeline.tick(null, TICK)
        output.writeResults.addAll(listOf(480, 0))
        val keepAliveAt = TICK + PlaybackTimeline.RECOVERY_NANOS
        timeline.tick(null, keepAliveAt)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)
        assertEquals(480L, output.acceptedFrames - output.playbackHead)

        output.maxWriteSamples = 0
        timeline.tick(null, keepAliveAt + PlaybackTimeline.BLUETOOTH_WRITE_TIMEOUT_NANOS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1, output.discardCount)
    }

    @Test fun speechAfterWarmTrackBackpressureGetsItsOwnWriteBudget() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960), 0L)
        output.playbackHead = 960L
        timeline.tick(null, TICK)
        output.writeResults.addAll(listOf(480, 0))
        val warmAt = TICK + PlaybackTimeline.RECOVERY_NANOS
        timeline.tick(null, warmAt)
        assertEquals(PlaybackTimeline.State.KEEP_ALIVE, timeline.state)

        val speechAt = warmAt + PlaybackTimeline.BLUETOOTH_WRITE_TIMEOUT_NANOS
        output.writeResults.addLast(0)
        timeline.tick(ShortArray(960) { 3 }, speechAt)
        timeline.tick(null, speechAt + TICK)

        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(2400L, output.acceptedFrames)
        assertEquals(0, output.discardCount)
    }

    @Test fun drainBudgetStartsWhenDelayedThresholdPaddingFinishes() {
        val output = FakePlaybackOutput().apply { startThresholdFrames = 4800 }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(ShortArray(960), 0L)
        timeline.tick(null, TICK)
        output.writeResults.addAll(listOf(0, 3840))
        val drainAt = TICK + PlaybackTimeline.RECOVERY_NANOS
        timeline.tick(null, drainAt)
        val paddedAt = drainAt + 100 * MILLIS
        timeline.tick(null, paddedAt)
        assertEquals(4800L, output.acceptedFrames)

        timeline.tick(null, paddedAt + 100 * MILLIS)
        assertEquals(PlaybackTimeline.State.DRAINING, timeline.state)
        output.playbackHead = 4800L
        timeline.tick(null, paddedAt + 110 * MILLIS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(0L, timeline.drainTimeoutCount)
    }

    @Test fun idleBluetoothSilenceDoesNotSpendWriteFailureBudget() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val stats = ReceiveStats()
        val timeline = PlaybackTimeline(output, receiveStats = stats)
        timeline.start(0L)
        timeline.tick(shortArrayOf(1), 0L)
        output.playbackHead = 1L
        output.maxWriteSamples = 0
        timeline.tick(null, TICK)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1, output.discardCount)
        assertEquals(0L, stats.counters()[AudioReceiveCounter.ZERO_WRITES] ?: 0)
    }

    @Test
    fun coldBluetoothContinuesThePartialWriteWithoutRepeatingItsPrefix() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                writeResults.addAll(listOf(2, 0))
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(1, 2, 3), 0L)
        output.maxWriteSamples = 0
        timeline.tick(null, 1110 * MILLIS)
        output.playbackHead = 2L
        output.maxWriteSamples = Int.MAX_VALUE
        timeline.tick(null, 1120 * MILLIS)
        assertEquals(2L, timeline.playedFrames)
        assertEquals(listOf<Short>(1, 2, 3), output.accepted)
        assertTrue(timeline.acceptsPcm)
    }

    @Test
    fun bluetoothThatNeverConsumesStillTimesOutAtStartupDeadline() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                writeResults.addAll(listOf(1, 0))
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(1, 2), 0L)
        output.maxWriteSamples = 0
        val deadline = PlaybackTimeline.BLUETOOTH_STARTUP_NANOS
        timeline.tick(null, deadline - TICK)
        assertThrows(IllegalStateException::class.java) { timeline.tick(null, deadline) }
    }

    @Test
    fun shortBluetoothOpeningIsNotFlushedBeforeTheColdStreamStarts() {
        val output = FakePlaybackOutput().apply { routedKind = AudioRouteKind.BLUETOOTH }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(shortArrayOf(11, 22), 0L)
        timeline.tick(null, TICK)
        timeline.tick(null, 1110 * MILLIS)

        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
        assertEquals(0, output.discardCount)
        output.playbackHead = 2L
        timeline.tick(null, 1120 * MILLIS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(0L, timeline.drainTimeoutCount)
    }

    @Test
    fun writeErrorsAndImpossibleCountsAreNotReportedAsSuccess() {
        listOf(-6, 2).forEach { result ->
            val output = FakePlaybackOutput().apply { writeResults.addLast(result) }
            val timeline = PlaybackTimeline(output)
            timeline.start()
            assertThrows(IllegalStateException::class.java) { timeline.tick(shortArrayOf(1), 0L) }
            assertEquals(0L, timeline.submittedFrames)
        }
    }

    @Test
    fun unsignedPlaybackHeadWrapDoesNotLoseTailFrames() {
        val output = FakePlaybackOutput().apply { playbackHead = 0xffff_fff0L }
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(ShortArray(32), 0L)
        output.playbackHead = 0x10L
        timeline.tick(null, TICK)
        assertEquals(32L, timeline.playedFrames)
        timeline.tick(null, TICK + PlaybackTimeline.RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
    }

    @Test
    fun backwardsHeadDoesNotDeclareTailPlayed() {
        val output = FakePlaybackOutput().apply { playbackHead = 10L }
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(ShortArray(480), 0L)
        output.playbackHead = 9L
        timeline.tick(null, TICK)
        assertEquals(0L, timeline.playedFrames)
        output.playbackHead = 250L
        timeline.tick(null, 2 * TICK)
        assertEquals(240L, timeline.playedFrames)
    }

    @Test
    fun forcedDiscardRetiresPartialWriteAndResetsTheNextOutputOrigin() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(1, 0)) }
        val timeline = PlaybackTimeline(output)
        timeline.start()
        timeline.tick(shortArrayOf(11, 12, 13), 0L)
        timeline.discard()
        timeline.tick(shortArrayOf(99), TICK)
        assertEquals(listOf<Short>(11), output.accepted)
        timeline.start()
        timeline.tick(shortArrayOf(21, 22), 2 * TICK)
        assertEquals(0L, timeline.playedFrames)
        assertEquals(2L, timeline.submittedFrames)
        assertEquals(listOf<Short>(11, 21, 22), output.accepted)
    }

    @Test fun combinedResidenceIncludesPartialWriteWaitingUntilActualOutputAcceptance() {
        val output = FakePlaybackOutput().apply { writeResults.addAll(listOf(120, 0)) }
        val stats = ReceiveStats()
        val timeline = PlaybackTimeline(output, receiveStats = stats)
        timeline.start(0)
        timeline.tick(ShortArray(480), 60 * MILLIS, 10 * MILLIS)
        assertEquals(50 * MILLIS, stats.maxCombinedWaitNanos.get())
        timeline.tick(null, 90 * MILLIS)
        assertEquals(80 * MILLIS, stats.maxCombinedWaitNanos.get())
    }

    @Test fun freshlyStartedTimelineWithoutSpeechWaitsPastInitialDelayBeforeRetiring() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(null, 0L)
        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)

        // Survives a 90 ms stability startup delay without prematurely retiring at 60 ms.
        timeline.tick(null, 90 * MILLIS)
        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
        assertEquals(0, output.discardCount)

        // First PCM arriving within the startup grace resumes normal playback on the same track.
        timeline.tick(ShortArray(480) { 7 }, 100 * MILLIS)
        assertEquals(PlaybackTimeline.State.PLAYING, timeline.state)
        assertEquals(480L, timeline.submittedFrames)
        assertEquals(0, output.discardCount)
    }

    @Test fun freshlyStartedTimelineStillRetiresWhenNoSpeechEverArrives() {
        val output =
            FakePlaybackOutput().apply {
                routedKind = AudioRouteKind.BLUETOOTH
                keepBluetoothMediaWarm = true
            }
        val timeline = PlaybackTimeline(output)
        timeline.start(0L)
        timeline.tick(null, 0L)
        timeline.tick(null, PlaybackTimeline.STARTUP_NO_PCM_RECOVERY_NANOS - MILLIS)
        assertEquals(PlaybackTimeline.State.RECOVERING, timeline.state)
        assertEquals(0, output.discardCount)

        timeline.tick(null, PlaybackTimeline.STARTUP_NO_PCM_RECOVERY_NANOS)
        assertEquals(PlaybackTimeline.State.IDLE, timeline.state)
        assertEquals(1, output.discardCount)
    }

    private companion object {
        const val MILLIS = 1_000_000L
        const val TICK = 10 * MILLIS
    }
}
