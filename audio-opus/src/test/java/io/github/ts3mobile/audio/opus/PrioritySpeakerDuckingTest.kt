package io.github.ts3mobile.audio.opus

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PrioritySpeakerDuckingTest {
    @Test
    fun ducksNonPrioritySpeakerSmoothlyWhenPrioritySpeakerTalksAndRecoversAfterwards() {
        val mixer = ParticipantGainMixer()
        val sampleCount = 480
        val priorityPcm = ShortArray(sampleCount) { 2000 }
        val normalPcm = ShortArray(sampleCount) { 4000 }

        // Establish steady-state output with priority speaker active.
        repeat(4) {
            mixer.mix(
                listOf(
                    ParticipantGainMixer.Input(clientId = 1, samples = priorityPcm, gain = 1f, prioritySpeaker = true),
                    ParticipantGainMixer.Input(clientId = 2, samples = normalPcm, gain = 1f, prioritySpeaker = false),
                ),
                sampleCount,
                priorityDuckingEnabled = true,
            )
        }
        val duckedMix =
            mixer.mix(
                listOf(
                    ParticipantGainMixer.Input(clientId = 1, samples = priorityPcm, gain = 1f, prioritySpeaker = true),
                    ParticipantGainMixer.Input(clientId = 2, samples = normalPcm, gain = 1f, prioritySpeaker = false),
                ),
                sampleCount,
                priorityDuckingEnabled = true,
            )
        val expectedDucked = 2000 + 4000 * ParticipantGainMixer.PRIORITY_SPEAKER_DUCKING_GAIN
        assertTrue(
            "Expected non-priority level near $expectedDucked, got ${duckedMix.last()}",
            abs(duckedMix.last() - expectedDucked) < 250f,
        )

        val silent =
            listOf(
                ParticipantGainMixer.Input(1, ShortArray(sampleCount), 1f, prioritySpeaker = true),
                ParticipantGainMixer.Input(2, normalPcm, 1f),
            )
        // A 100 ms syllable pause (10 ticks x 10 ms) must stay ducked without pumping back up.
        var duringPause = ShortArray(0)
        repeat(10) { duringPause = mixer.mix(silent, sampleCount, true) }
        val expectedDuckedNormal = 4000 * ParticipantGainMixer.PRIORITY_SPEAKER_DUCKING_GAIN
        assertTrue(
            "Expected ducking to hold across brief speech pause near $expectedDuckedNormal, got ${duringPause.last()}",
            abs(duringPause.last() - expectedDuckedNormal) < 150f,
        )

        // After the remaining 200 ms hold + 150 ms release (35+ ticks), recovery reaches unity smoothly.
        val releaseSamples = mutableListOf<Short>()
        repeat(40) {
            val frame = mixer.mix(silent, sampleCount, true)
            for (s in frame) releaseSamples += s
        }
        assertTrue(releaseSamples.first() < 2000)
        assertTrue(releaseSamples.last() == 4000.toShort())
        assertTrue(releaseSamples.zipWithNext().all { (before, after) -> after >= before && after - before <= 2 })
        assertTrue(ParticipantGainMixer().mix(silent, sampleCount, true).all { it == 4000.toShort() })
    }

    @Test
    fun disablingDuckingMidHoldReleasesWithoutWaitingForHoldTimer() {
        val mixer = ParticipantGainMixer()
        val sampleCount = 480
        val priorityPcm = ShortArray(sampleCount) { 2000 }
        val normalPcm = ShortArray(sampleCount) { 4000 }

        repeat(4) {
            mixer.mix(
                listOf(
                    ParticipantGainMixer.Input(1, priorityPcm, 1f, prioritySpeaker = true),
                    ParticipantGainMixer.Input(2, normalPcm, 1f, prioritySpeaker = false),
                ),
                sampleCount,
                priorityDuckingEnabled = true,
            )
        }
        val firstDisabled =
            mixer.mix(
                listOf(ParticipantGainMixer.Input(2, normalPcm, 1f, prioritySpeaker = false)),
                sampleCount,
                priorityDuckingEnabled = false,
            )
        assertTrue("Expected recovery to begin immediately when setting turns off", firstDisabled.last() > firstDisabled.first())
        var recovered = firstDisabled
        repeat(20) {
            recovered =
                mixer.mix(
                    listOf(ParticipantGainMixer.Input(2, normalPcm, 1f, prioritySpeaker = false)),
                    sampleCount,
                    priorityDuckingEnabled = false,
                )
        }
        assertTrue("Expected unity recovery after disabling ducking, got ${recovered.last()}", recovered.last() == 4000.toShort())
    }

    @Test
    fun mutedPrioritySpeakerOrDisabledSettingDoesNotDuckOthers() {
        val mixer = ParticipantGainMixer()
        val sampleCount = 480
        val pcm = ShortArray(sampleCount) { 3000 }

        var output = ShortArray(0)
        repeat(4) {
            output =
                mixer.mix(
                    listOf(
                        ParticipantGainMixer.Input(clientId = 1, samples = pcm, gain = 0f, prioritySpeaker = true),
                        ParticipantGainMixer.Input(clientId = 2, samples = pcm, gain = 1f, prioritySpeaker = false),
                    ),
                    sampleCount,
                    priorityDuckingEnabled = true,
                )
        }
        assertTrue("Muted priority speaker should not duck others: ${output.last()}", abs(output.last() - 3000) < 200)

        val mixer2 = ParticipantGainMixer()
        repeat(4) {
            output =
                mixer2.mix(
                    listOf(
                        ParticipantGainMixer.Input(
                            clientId = 1,
                            samples = pcm,
                            gain = 1f,
                            prioritySpeaker = true,
                        ),
                        ParticipantGainMixer.Input(clientId = 2, samples = pcm, gain = 1f, prioritySpeaker = false),
                    ),
                    sampleCount,
                    priorityDuckingEnabled = false,
                )
        }
        assertTrue("Disabled ducking should keep full level: ${output.last()}", abs(output.last() - 6000) < 200)
    }
}
