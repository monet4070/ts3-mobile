package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EarconPlayerRouteGuardTest {
    @Test fun rejectedPreferenceAndUnconfirmedBluetoothNeverRaiseVolumeOrTripSafetyMute() {
        for (output in listOf(Output(accepted = false), Output(type = null), Output(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))) {
            val unsafe = AtomicInteger()
            EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> output }).use { player ->
                player.updateRouting(bluetoothAvailable, null)
                player.play(EarconTone.PTT_START)
                assertTrue(output.released.await(2, TimeUnit.SECONDS))
                assertEquals(0, output.audibleFrames)
                assertEquals(0f, output.volume, 0f)
                assertEquals(0, unsafe.get())
            }
        }
    }

    @Test fun startupSpeakerBeforeBluetoothWaitsSilentlyWithoutTriggeringGlobalSafetyMute() {
        val transientSpeaker =
            Output(
                types = ArrayDeque(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)),
            )
        val unsafe = AtomicInteger()
        val selectedBluetooth =
            AudioRoutingState(
                routes = listOf(AudioRoutingState.SystemRoute, AudioRouteOption(3, AudioRouteKind.BLUETOOTH)),
                selectedRouteId = 3,
            )
        EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> transientSpeaker }).use { player ->
            // Preferred device is null only for Bluetooth call, so verify SYSTEM + Bluetooth available transient speaker.
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.PTT_START)
            assertTrue(transientSpeaker.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, transientSpeaker.audibleFrames)
            assertEquals(0, unsafe.get())
        }

        // Explicit Bluetooth call route that initially reports speaker then switches to SCO also avoids false safety mute.
        val callTransientSpeaker =
            Output(
                types = ArrayDeque(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)),
            )
        val callUnsafe = AtomicInteger()
        EarconPlayer({ callUnsafe.incrementAndGet() }, { _, _ -> callTransientSpeaker }).use { player ->
            player.updateRouting(selectedBluetoothCall, null)
            player.play(EarconTone.PTT_START)
            assertTrue(callTransientSpeaker.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, callTransientSpeaker.audibleFrames)
            assertEquals(0, callUnsafe.get())
        }

        // Explicit Bluetooth media route staying on speaker times out silently without tripping global safety mute.
        val stuckSpeaker = Output(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val stuckUnsafe = AtomicInteger()
        EarconPlayer({ stuckUnsafe.incrementAndGet() }, { _, _ -> stuckSpeaker }).use { player ->
            player.updateRouting(selectedBluetoothCall, null)
            player.play(EarconTone.PTT_START)
            assertTrue(stuckSpeaker.released.await(2, TimeUnit.SECONDS))
            assertEquals(0, stuckSpeaker.audibleFrames)
            assertEquals(0f, stuckSpeaker.volume, 0f)
            assertEquals(0, stuckUnsafe.get())
            assertEquals(3, selectedBluetooth.selectedRouteId)
        }
    }

    @Test fun explicitSpeakerSelectionWaitsThroughTheOldBluetoothRouteWithoutLatchingSafetyMute() {
        val output =
            Output(types = ArrayDeque(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        val unsafe = AtomicInteger()
        val speaker = AudioRouteOption(5, AudioRouteKind.SPEAKER)
        EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> output }).use { player ->
            player.updateRouting(AudioRoutingState(bluetoothAvailable.routes + speaker, selectedRouteId = speaker.id), null)
            player.play(EarconTone.PTT_START)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(0, unsafe.get())
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, output.firstAudibleDevice)
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, output.audibleFrames)
        }
    }

    @Test fun explicitWiredSelectionKeepsTheProbeSilentWhileAndroidReportsSpeaker() {
        val output = Output(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val wired = AudioRouteOption(6, AudioRouteKind.WIRED)
        EarconPlayer({}, { _, _ -> output }).use { player ->
            player.updateRouting(AudioRoutingState(listOf(AudioRoutingState.SystemRoute, wired), selectedRouteId = wired.id), null)
            player.play(EarconTone.CONNECTED)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(0, output.audibleFrames)
        }
    }

    @Test fun unpluggingAnExplicitPrivateOutputMutesWithinTheRoutingCallback() {
        val privateOutputs =
            listOf(
                AudioRouteKind.WIRED to AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioRouteKind.USB to AudioDeviceInfo.TYPE_USB_HEADSET,
            )
        for ((kind, deviceType) in privateOutputs) {
            lateinit var output: Output
            val callbackReturned = CountDownLatch(1)
            var releasedWithinCallback = false
            output =
                Output(type = deviceType, onFirstAudibleWrite = {
                    // Run inside the write so the worker cannot notice the new route in its next poll.
                    output.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    output.routingChanged()
                    releasedWithinCallback = output.released.count == 0L && output.volume == 0f
                    callbackReturned.countDown()
                })
            val unsafe = AtomicInteger()
            val selected = AudioRouteOption(5, kind)
            val routing = AudioRoutingState(listOf(AudioRoutingState.SystemRoute, selected), selectedRouteId = selected.id)
            EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> output }).use { player ->
                player.updateRouting(routing, null)
                player.play(EarconTone.CONNECTED)
                assertTrue(callbackReturned.await(2, TimeUnit.SECONDS))
                assertTrue(output.released.await(2, TimeUnit.SECONDS))
                assertTrue("$kind track was still active after the routing callback", releasedWithinCallback)
                assertEquals(0, unsafe.get())
            }
        }
    }

    @Test fun bluetoothCallModeUsesCommunicationTrackRequiresScoAndGuardsScoLoss() {
        val scoOutput = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        val usedBluetoothCall = AtomicBoolean(false)
        EarconPlayer({}, { _, isBluetoothCall ->
            usedBluetoothCall.set(isBluetoothCall)
            scoOutput
        }).use { player ->
            player.updateRouting(selectedBluetoothCall, null)
            player.play(EarconTone.CONNECTED)
            assertTrue(scoOutput.released.await(2, TimeUnit.SECONDS))
            assertTrue(usedBluetoothCall.get())
            assertEquals(EarconSynthesizer.synthesize(EarconTone.CONNECTED).size, scoOutput.audibleFrames)
        }

        val interruptedSco = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, pauseAfterFirstBlock = true)
        val unsafe = CountDownLatch(1)
        EarconPlayer({ unsafe.countDown() }, { _, _ -> interruptedSco }).use { player ->
            player.updateRouting(selectedBluetoothCall, null)
            player.play(EarconTone.CONNECTED)
            assertTrue(interruptedSco.started.await(2, TimeUnit.SECONDS))
            interruptedSco.type = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            interruptedSco.routingChanged()
            assertTrue(unsafe.await(2, TimeUnit.SECONDS))
            assertEquals(0f, interruptedSco.volume, 0f)
            assertEquals(0L, interruptedSco.released.count)
        }
    }

    @Test fun confirmedBluetoothPlaysCompletePcmAndRouteLossMutesAndDiscards() {
        val normal = Output()
        EarconPlayer({}, { _, _ -> normal }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.PTT_START)
            assertTrue(normal.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, normal.audibleFrames)
        }

        val interrupted = Output(pauseAfterFirstBlock = true)
        val tracks = AtomicInteger()
        val unsafe = CountDownLatch(1)
        EarconPlayer({ unsafe.countDown() }, { _, _ ->
            tracks.incrementAndGet()
            interrupted
        }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.RECONNECT_RESTORED)
            assertTrue(interrupted.started.await(2, TimeUnit.SECONDS))
            player.play(EarconTone.PTT_STOP)
            interrupted.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            interrupted.routingChanged()
            assertTrue(unsafe.await(2, TimeUnit.SECONDS))
            assertEquals(0f, interrupted.volume, 0f)
            assertEquals(0L, interrupted.released.count)
            assertEquals(1, tracks.get())
        }
    }

    @Test fun safetyMuteCancelsActiveAndPendingPlayback() {
        val output = Output(pauseAfterFirstBlock = true)
        val tracks = AtomicInteger()
        EarconPlayer({}, { _, _ ->
            tracks.incrementAndGet()
            output
        }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.RECONNECT_RESTORED)
            assertTrue(output.started.await(2, TimeUnit.SECONDS))
            player.play(EarconTone.PTT_STOP)
            player.updateRouting(bluetoothAvailable.copy(safetyMuted = true), null)
            assertEquals(0f, output.volume, 0f)
            assertEquals(0L, output.released.count)
            assertEquals(1, tracks.get())
        }
    }

    @Test fun realtimePttClicksPreemptVoiceAnnouncementsAndDropStaleClicks() {
        val voiceOutput = Output(pauseAfterFirstBlock = true)
        val pttOutput = Output()
        val queuedVoiceOutput = Output()
        val outputs = ArrayDeque(listOf(voiceOutput, pttOutput, queuedVoiceOutput))
        val playedKeys = mutableListOf<String>()
        val nowMs = AtomicLong(1_000L)
        EarconPlayer({}, { _, _ -> outputs.removeFirst() }, clockMs = nowMs::get).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("voice:long", priority = EarconPriority.NORMAL) {
                playedKeys += "voice:long"
                ShortArray(EarconPlayer.BLOCK_SAMPLES * 8) { 1000 }
            }
            assertTrue(voiceOutput.started.await(2, TimeUnit.SECONDS))

            // Queue extra voice cues while PTT click arrives; PTT must preempt voice and run ahead of queued voice.
            player.play("voice:queued1", priority = EarconPriority.NORMAL) {
                playedKeys += "voice:queued1"
                ShortArray(EarconPlayer.BLOCK_SAMPLES) { 800 }
            }
            player.play("ptt:start", priority = EarconPriority.REALTIME) {
                playedKeys += "ptt:start"
                EarconSynthesizer.synthesizeMicClick(start = true)
            }
            assertTrue(voiceOutput.released.await(2, TimeUnit.SECONDS))
            assertTrue(pttOutput.released.await(2, TimeUnit.SECONDS))
            assertTrue(queuedVoiceOutput.released.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("voice:long", "ptt:start", "voice:queued1"), playedKeys)
            assertEquals(EarconSynthesizer.synthesizeMicClick(start = true).size, pttOutput.audibleFrames)
        }

        // Stale realtime clicks that exceed the staleness window before starting are dropped when the worker advances.
        val blocker = Output(pauseAfterFirstBlock = true)
        val fresh = Output()
        val staleOutputs = ArrayDeque(listOf(blocker, fresh))
        val stalePlayed = AtomicBoolean(false)
        val staleClock = AtomicLong(5_000L)
        EarconPlayer({}, { _, _ -> staleOutputs.removeFirst() }, clockMs = staleClock::get).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("ptt:first", priority = EarconPriority.REALTIME) { EarconSynthesizer.synthesizeMicClick(true) }
            assertTrue(blocker.started.await(2, TimeUnit.SECONDS))
            player.play("ptt:stale", priority = EarconPriority.REALTIME) {
                stalePlayed.set(true)
                EarconSynthesizer.synthesizeMicClick(false)
            }
            staleClock.addAndGet(500L)
            blocker.pauseAfterFirstBlock = false
            assertTrue(blocker.released.await(2, TimeUnit.SECONDS))

            player.play("ptt:fresh", priority = EarconPriority.REALTIME) { EarconSynthesizer.synthesizeMicClick(false) }
            assertTrue(fresh.released.await(2, TimeUnit.SECONDS))
            assertFalse(stalePlayed.get())
            assertEquals(EarconSynthesizer.synthesizeMicClick(false).size, fresh.audibleFrames)
        }
    }

    @Test fun slowBluetoothProbeDropsExpiredPttStartAndLetsPttStopPreemptUnstartedProbe() {
        // Case 1: PTT_START is still probing Bluetooth when user releases PTT -> PTT_START aborts muted and PTT_STOP plays.
        val slowStart = Output(type = null)
        val stopOutput = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val outputs = ArrayDeque(listOf(slowStart, stopOutput))
        val transmitting = AtomicBoolean(true)
        EarconPlayer({}, { _, _ -> outputs.removeFirst() }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("ptt:start", priority = EarconPriority.REALTIME, shouldPlay = transmitting::get) {
                EarconSynthesizer.synthesizeMicClick(start = true)
            }
            assertTrue(slowStart.probing.await(2, TimeUnit.SECONDS))
            transmitting.set(false)
            player.play("ptt:stop", priority = EarconPriority.REALTIME, shouldPlay = { !transmitting.get() }) {
                EarconSynthesizer.synthesizeMicClick(start = false)
            }
            assertTrue(slowStart.released.await(2, TimeUnit.SECONDS))
            assertTrue(stopOutput.released.await(2, TimeUnit.SECONDS))
            assertEquals(0, slowStart.audibleFrames)
            assertEquals(0f, slowStart.volume, 0f)
            assertEquals(EarconSynthesizer.synthesizeMicClick(start = false).size, stopOutput.audibleFrames)
        }

        // Case 2: Slow Bluetooth route settles AFTER the 120 ms realtime window -> stale PTT_START stays silent.
        val expiredStart = Output(type = null)
        val nowMs = AtomicLong(10_000L)
        EarconPlayer({}, { _, _ -> expiredStart }, clockMs = nowMs::get).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("ptt:expired", priority = EarconPriority.REALTIME) {
                EarconSynthesizer.synthesizeMicClick(start = true)
            }
            assertTrue(expiredStart.probing.await(2, TimeUnit.SECONDS))
            nowMs.addAndGet(200L)
            expiredStart.type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            expiredStart.routingChanged()
            assertTrue(expiredStart.released.await(2, TimeUnit.SECONDS))
            assertEquals(0, expiredStart.audibleFrames)
            assertEquals(0f, expiredStart.volume, 0f)
        }
    }

    @Test fun realtimeCueRechecksAgeAndSendStateAfterTheLastRouteRead() {
        for (expires in listOf(false, true)) {
            val now = AtomicLong(1_000L)
            val sending = AtomicBoolean(true)
            val routeReads = AtomicInteger()
            val output =
                Output(onRouteRead = {
                    if (routeReads.incrementAndGet() == 2) {
                        if (expires) now.addAndGet(121L) else sending.set(false)
                    }
                })
            EarconPlayer({}, { _, _ -> output }, clockMs = now::get).use { player ->
                player.updateRouting(bluetoothAvailable, null)
                player.play("ptt:start", EarconPriority.REALTIME, shouldPlay = sending::get) {
                    EarconSynthesizer.synthesizeMicClick(start = true)
                }
                assertTrue(output.released.await(2, TimeUnit.SECONDS))
                assertEquals(0, output.audibleFrames)
                assertEquals(2, routeReads.get())
            }
        }
    }

    @Test fun cancelIfDisallowedStopsActiveAndQueuedClipsWhenPreferenceChanges() {
        val activeOutput = Output(pauseAfterFirstBlock = true)
        val queuedPlayed = AtomicBoolean(false)
        val allowed = AtomicBoolean(true)
        EarconPlayer({}, { _, _ -> activeOutput }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("voice:active", shouldPlay = allowed::get) { ShortArray(EarconPlayer.BLOCK_SAMPLES * 6) { 1000 } }
            assertTrue(activeOutput.started.await(2, TimeUnit.SECONDS))
            player.play("voice:queued", shouldPlay = allowed::get) {
                queuedPlayed.set(true)
                ShortArray(EarconPlayer.BLOCK_SAMPLES * 2) { 1000 }
            }
            allowed.set(false)
            player.cancelIfDisallowed()
            assertTrue(activeOutput.released.await(2, TimeUnit.SECONDS))
            assertEquals(0f, activeOutput.volume, 0f)
            assertFalse(queuedPlayed.get())
        }
    }

    @Test fun largeStartThresholdAbove100MsFillsSilenceAndPlaysWithoutTimingOut() {
        val output =
            Output(
                startThreshold = 5_760,
                requireStartThresholdToAdvance = true,
                hideRouteUntilStartThreshold = true,
            )
        EarconPlayer({}, { _, _ -> output }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.PTT_START)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, output.audibleFrames)
        }
    }

    @Test fun coarseHalPlaybackHeadMaintainsDeepCushionAndThrottlesRoutePolling() {
        val routeReads = AtomicInteger()
        var maxBufferedAudible = 0
        val clipSamples = EarconSynthesizer.SAMPLE_RATE_HZ / 2 // 500 ms clip
        val output =
            Output(
                onRouteRead = { routeReads.incrementAndGet() },
                onAudibleWrite = { buffered -> maxBufferedAudible = maxOf(maxBufferedAudible, buffered) },
                halBurstFrames = EarconPlayer.BLOCK_SAMPLES * 4,
            )
        EarconPlayer({}, { _, _ -> output }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("voice:smooth") { ShortArray(clipSamples) { 1200 } }
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(clipSamples, output.audibleFrames)
            // Must buffer comfortably above a 40 ms HAL burst to avoid AudioFlinger underruns.
            assertTrue("expected >= 100 ms cushion, got $maxBufferedAudible frames", maxBufferedAudible >= EarconPlayer.BLOCK_SAMPLES * 10)
            // Steady-state polling must not flood AudioTrack.routedDevice on every write.
            assertTrue("expected throttled route reads, got ${routeReads.get()}", routeReads.get() <= 10)
        }
    }

    @Test fun cancelAllStopsInFlightPlaybackWithoutMutingLaterPreviews() {
        val first = Output(pauseAfterFirstBlock = true)
        val second = Output()
        val outputs = ArrayDeque(listOf(first, second))
        EarconPlayer({}, { _, _ -> outputs.removeFirst() }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.RECONNECT_RESTORED)
            assertTrue(first.started.await(2, TimeUnit.SECONDS))
            player.cancelAll()
            assertEquals(0L, first.released.count)

            player.play(EarconTone.PTT_START)
            assertTrue(second.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, second.audibleFrames)
        }
    }

    @Test fun systemRouteAllowsWiredHeadsetWhenBluetoothIsAvailableButBlocksSpeaker() {
        val wired = Output(type = AudioDeviceInfo.TYPE_WIRED_HEADSET)
        val unsafeCount = AtomicInteger()
        EarconPlayer({ unsafeCount.incrementAndGet() }, { _, _ -> wired }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play(EarconTone.PTT_START)
            assertTrue(wired.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, wired.audibleFrames)
            assertEquals(0, unsafeCount.get())
        }
    }

    @Test fun customVoiceClipReusesRouteGuardAndCachesDecodedPcm() {
        val first = Output()
        val second = Output()
        val outputs = ArrayDeque(listOf(first, second))
        val decodeCount = AtomicInteger()
        val samplePcm = ShortArray(EarconPlayer.BLOCK_SAMPLES * 4) { 1200 }
        EarconPlayer({}, { _, _ -> outputs.removeFirst() }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("voice:test") {
                decodeCount.incrementAndGet()
                samplePcm
            }
            assertTrue(first.released.await(2, TimeUnit.SECONDS))
            assertEquals(samplePcm.size, first.audibleFrames)

            player.play("voice:test") {
                decodeCount.incrementAndGet()
                samplePcm
            }
            assertTrue(second.released.await(2, TimeUnit.SECONDS))
            assertEquals(samplePcm.size, second.audibleFrames)
            assertEquals(1, decodeCount.get())
        }
    }

    @Test fun warmTrackReusesSingleOutputAcrossConsecutiveClipsAndReleasesAfterIdleTimeout() {
        val output = Output()
        val created = AtomicInteger()
        val nowMs = AtomicLong(1_000L)
        val clip1 = ShortArray(EarconPlayer.BLOCK_SAMPLES * 2) { 900 }
        val clip2 = ShortArray(EarconPlayer.BLOCK_SAMPLES * 3) { 1_100 }
        EarconPlayer(
            onUnsafeRoute = {},
            outputFactory = { _, _ ->
                created.incrementAndGet()
                output
            },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("voice:first") { clip1 }
            awaitCondition { output.audibleFrames == clip1.size && output.volume == 0f }
            assertEquals(1L, output.released.count)

            nowMs.addAndGet(5_000L)
            player.play("voice:second") { clip2 }
            awaitCondition { output.audibleFrames == clip1.size + clip2.size && output.volume == 0f }
            assertEquals(1, created.get())
            assertEquals(1L, output.released.count)

            nowMs.addAndGet(15_001L)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(1, created.get())
        }
    }

    @Test fun proactiveBluetoothKeepWarmHoldsSilentTrackPastIdleTimeoutAndReleasesAfterBackgroundGrace() {
        val output = Output()
        val created = AtomicInteger()
        val nowMs = AtomicLong(10_000L)
        val clip = ShortArray(EarconPlayer.BLOCK_SAMPLES * 2) { 1_000 }
        EarconPlayer(
            onUnsafeRoute = {},
            outputFactory = { _, _ ->
                created.incrementAndGet()
                output
            },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.setBluetoothKeepWarm(true)
            assertTrue(output.probing.await(2, TimeUnit.SECONDS))
            awaitCondition { output.frames >= EarconPlayer.BLOCK_SAMPLES * 4 }
            assertEquals(0, output.audibleFrames)
            assertEquals(0f, output.volume, 0f)

            // Past normal 15 s idle window, foreground keep-warm still holds the silent track.
            nowMs.addAndGet(60_000L)
            Thread.sleep(40)
            assertEquals(1L, output.released.count)

            // Incoming cue reuses the warm track immediately without creating a second AudioTrack.
            player.play("voice:warm") { clip }
            awaitCondition { output.audibleFrames == clip.size && output.volume == 0f }
            assertEquals(1, created.get())

            // Moving to background starts the 15 s idle grace timer, then releases cleanly.
            nowMs.addAndGet(30_000L)
            player.setBluetoothKeepWarm(false)
            Thread.sleep(40)
            assertEquals(1L, output.released.count)
            nowMs.addAndGet(15_001L)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
        }
    }

    @Test fun bluetoothFallbackDuringWarmIdleReleasesTrackAndTripsSafetyMute() {
        val output = Output()
        val unsafe = CountDownLatch(1)
        val nowMs = AtomicLong(1_000L)
        EarconPlayer(
            onUnsafeRoute = { unsafe.countDown() },
            outputFactory = { _, _ -> output },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.setBluetoothKeepWarm(true)
            awaitCondition { output.frames >= EarconPlayer.BLOCK_SAMPLES * 4 }
            assertEquals(0, output.audibleFrames)

            output.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            output.routingChanged()
            assertTrue(unsafe.await(2, TimeUnit.SECONDS))
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(0f, output.volume, 0f)
        }
    }

    @Test fun unpluggingWiredHeadsetDuringWarmIdleReleasesWithinRoutingCallbackWithoutSafetyMute() {
        val output = Output(type = AudioDeviceInfo.TYPE_WIRED_HEADSET)
        val unsafe = AtomicInteger()
        val nowMs = AtomicLong(1_000L)
        val wired = AudioRouteOption(6, AudioRouteKind.WIRED)
        val routing = AudioRoutingState(listOf(AudioRoutingState.SystemRoute, wired), selectedRouteId = wired.id)
        EarconPlayer(
            onUnsafeRoute = { unsafe.incrementAndGet() },
            outputFactory = { _, _ -> output },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(routing, null)
            player.play(EarconTone.PTT_START)
            awaitCondition { output.audibleFrames == EarconSynthesizer.synthesize(EarconTone.PTT_START).size && output.volume == 0f }
            assertEquals(1L, output.released.count)

            output.type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            output.routingChanged()
            assertEquals(0L, output.released.count)
            assertEquals(0f, output.volume, 0f)
            assertEquals(0, unsafe.get())
        }
    }

    @Test fun failedProactiveBluetoothProbeBacksOffUntilRoutingChanges() {
        val first = Output(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val second = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val outputs = ArrayDeque(listOf(first, second))
        val created = AtomicInteger()
        val unsafe = AtomicInteger()
        EarconPlayer(
            onUnsafeRoute = { unsafe.incrementAndGet() },
            outputFactory = { _, _ ->
                created.incrementAndGet()
                outputs.removeFirst()
            },
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.setBluetoothKeepWarm(true)
            assertTrue(first.released.await(2, TimeUnit.SECONDS))
            Thread.sleep(60)
            // Must not spin creating more tracks after a failed proactive probe.
            assertEquals(1, created.get())
            assertEquals(0, unsafe.get())

            // A routing update clears backoff and allows warm-up to succeed.
            val refreshed = bluetoothAvailable.copy(routes = bluetoothAvailable.routes + AudioRouteOption(7, AudioRouteKind.SPEAKER))
            player.updateRouting(refreshed.copy(selectedRouteId = 7), null)
            player.updateRouting(bluetoothAvailable, null)
            awaitCondition { second.frames >= EarconPlayer.BLOCK_SAMPLES * 4 }
            assertEquals(2, created.get())
        }
    }

    @Test fun pttStopReusesWarmIdleTrackLeftByPttStartAndCancelClipsKeepsIdleTrack() {
        val output = Output()
        val created = AtomicInteger()
        val nowMs = AtomicLong(5_000L)
        EarconPlayer(
            onUnsafeRoute = {},
            outputFactory = { _, _ ->
                created.incrementAndGet()
                output
            },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            val startPcm = EarconSynthesizer.synthesizeMicClick(start = true)
            val stopPcm = EarconSynthesizer.synthesizeMicClick(start = false)
            player.play("ptt:start", priority = EarconPriority.REALTIME) { startPcm }
            awaitCondition { output.audibleFrames == startPcm.size && output.volume == 0f }

            player.cancelClips()
            assertEquals(1L, output.released.count)

            nowMs.addAndGet(50L)
            player.play("ptt:stop", priority = EarconPriority.REALTIME) { stopPcm }
            awaitCondition { output.audibleFrames == startPcm.size + stopPcm.size && output.volume == 0f }
            assertEquals(1, created.get())
        }
    }

    @Test fun bluetoothCallModeNeverHoldsWarmIdleTrack() {
        val output = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        val nowMs = AtomicLong(1_000L)
        EarconPlayer(
            onUnsafeRoute = {},
            outputFactory = { _, _ -> output },
            clockMs = nowMs::get,
            idleKeepAliveMs = 15_000L,
        ).use { player ->
            player.updateRouting(selectedBluetoothCall, null)
            player.setBluetoothKeepWarm(true)
            player.play(EarconTone.PTT_START)
            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, output.audibleFrames)
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 2_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("Condition did not become true within $timeoutMs ms", predicate())
    }

    @Test
    fun throwingCueGuardAndProviderDoNotKillTheWorker() {
        val output = Output(type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val outputs = ArrayDeque(listOf(output))
        val unsafe = AtomicInteger()
        EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> outputs.removeFirst() }).use { player ->
            player.updateRouting(bluetoothAvailable, null)
            player.play("throwing-guard", shouldPlay = { throw IllegalStateException("fixture guard") }) {
                error("guard failure must not decode")
            }
            player.play("throwing-provider") { throw UnsatisfiedLinkError("fixture decoder") }
            player.play(EarconTone.PTT_START)

            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, output.audibleFrames)
            assertEquals(0, unsafe.get())
        }
    }

    @Test
    fun scoOnlyCommunicationRouteDoesNotBlockSystemSpeakerCueOrTripSafetyMute() {
        val scoOnlyRouting =
            AudioRoutingState(
                routes =
                    listOf(
                        AudioRoutingState.SystemRoute,
                        AudioRouteOption(4, AudioRouteKind.BLUETOOTH, bluetoothCall = true),
                    ),
            )
        val output = Output(type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val unsafe = AtomicInteger()
        EarconPlayer({ unsafe.incrementAndGet() }, { _, _ -> output }).use { player ->
            player.updateRouting(scoOnlyRouting, null)
            player.play(EarconTone.PTT_START)

            assertTrue(output.released.await(2, TimeUnit.SECONDS))
            assertEquals(EarconSynthesizer.synthesize(EarconTone.PTT_START).size, output.audibleFrames)
            assertEquals(0, unsafe.get())
        }
    }

    private class Output(
        private val accepted: Boolean = true,
        @Volatile var type: Int? = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        private val types: ArrayDeque<Int?>? = null,
        @Volatile var pauseAfterFirstBlock: Boolean = false,
        private val startThreshold: Int = EarconPlayer.BLOCK_SAMPLES,
        private val requireStartThresholdToAdvance: Boolean = false,
        private val hideRouteUntilStartThreshold: Boolean = false,
        private val onRouteRead: () -> Unit = {},
        private val onFirstAudibleWrite: () -> Unit = {},
        private val onAudibleWrite: (bufferedAudible: Int) -> Unit = {},
        private val halBurstFrames: Int = 0,
    ) : EarconOutput {
        override val startThresholdFrames: Int get() = startThreshold
        val probing = CountDownLatch(1)
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        var routingChanged: () -> Unit = {}
        var audibleFrames = 0
        var firstAudibleDevice: Int? = null
            private set
        var frames = 0
        private var head = 0
        var volume = 0f
            private set

        override fun setPreferredDevice(): Boolean = accepted

        override fun setVolume(volume: Float) {
            this.volume = volume
        }

        override fun play() = Unit

        override fun write(
            pcm: ShortArray,
            offset: Int,
            size: Int,
        ): Int {
            frames += size
            if (volume > 0) {
                if (firstAudibleDevice == null) firstAudibleDevice = type
                if (audibleFrames == 0) onFirstAudibleWrite()
                audibleFrames += size
                onAudibleWrite((frames - head).coerceAtLeast(0))
                started.countDown()
            }
            return size
        }

        override fun playedFrames(): Int =
            when {
                halBurstFrames > 0 -> {
                    val current = head
                    // Advance in coarse HAL bursts once the player has filled a healthy cushion or finished writing.
                    if (frames - head >= EarconPlayer.BLOCK_SAMPLES * 11 || audibleFrames >= EarconSynthesizer.SAMPLE_RATE_HZ / 2) {
                        head = minOf(frames, head + halBurstFrames)
                    }
                    current
                }
                requireStartThresholdToAdvance -> {
                    val current = head
                    if (frames >= startThreshold) {
                        head = minOf(frames, head + EarconPlayer.BLOCK_SAMPLES)
                    }
                    current
                }
                pauseAfterFirstBlock && audibleFrames > 0 -> frames - audibleFrames
                else -> frames
            }

        override fun routedDeviceType(): Int? {
            onRouteRead()
            probing.countDown()
            if (hideRouteUntilStartThreshold && frames < startThreshold) return null
            val sequence = types
            if (sequence != null && sequence.isNotEmpty()) {
                val next = if (sequence.size > 1) sequence.removeFirst() else sequence.first()
                type = next
                return next
            }
            return type
        }

        override fun setRoutingListener(onChanged: () -> Unit) {
            routingChanged = onChanged
        }

        override fun stopAndRelease() = released.countDown()
    }

    private val bluetoothAvailable =
        AudioRoutingState(
            routes = listOf(AudioRoutingState.SystemRoute, AudioRouteOption(3, AudioRouteKind.BLUETOOTH)),
        )

    private val selectedBluetoothCall =
        AudioRoutingState(
            routes =
                listOf(
                    AudioRoutingState.SystemRoute,
                    AudioRouteOption(4, AudioRouteKind.BLUETOOTH, bluetoothCall = true),
                ),
            selectedRouteId = 4,
        )
}
