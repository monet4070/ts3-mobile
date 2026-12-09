package io.github.ts3mobile.audio.opus

internal class ParticipantGainMixer {
    data class Input(
        val clientId: Int,
        val samples: ShortArray,
        val gain: Float,
        val prioritySpeaker: Boolean = false,
    )

    private val gains = mutableMapOf<Int, GainEnvelope>()
    private val limiter = PcmLimiter()
    private var hasPriorAudio = false
    private var priorityHoldRemainingSamples = 0
    private var duckingGain = 1f

    fun mix(
        inputs: List<Input>,
        sampleCount: Int,
        priorityDuckingEnabled: Boolean = false,
    ): ShortArray {
        require(sampleCount >= 0)
        require(inputs.map { it.clientId }.distinct().size == inputs.size)
        val priorityAudible =
            priorityDuckingEnabled &&
                inputs.any { it.prioritySpeaker && it.gain > 0f && hasAudibleSignal(it.samples) }
        if (!priorityDuckingEnabled) {
            priorityHoldRemainingSamples = 0
        } else if (priorityAudible) {
            priorityHoldRemainingSamples = PRIORITY_HOLD_SAMPLES
        }
        val shouldDuck = priorityDuckingEnabled && priorityHoldRemainingSamples > 0
        if (!hasPriorAudio && shouldDuck) duckingGain = PRIORITY_SPEAKER_DUCKING_GAIN
        val startDuck = duckingGain
        val duckTarget = if (shouldDuck) PRIORITY_SPEAKER_DUCKING_GAIN else 1f
        val duckStep =
            when {
                startDuck == duckTarget -> 0f
                shouldDuck -> -DUCKING_RANGE / PRIORITY_ATTACK_SAMPLES
                else -> DUCKING_RANGE / PRIORITY_RELEASE_SAMPLES
            }
        val applyDucking = startDuck < 1f || duckTarget < 1f
        var hasSamples = false
        val mixed = FloatArray(sampleCount)
        for (input in inputs) {
            require(input.samples.size <= sampleCount)
            val envelope = gains.getOrPut(input.clientId) { GainEnvelope() }
            envelope.setTarget(input.gain)
            if (input.gain == 0f || input.samples.isEmpty()) continue
            hasSamples = true
            val duckInput = applyDucking && !input.prioritySpeaker
            var currentDuck = startDuck
            for (sampleIndex in mixed.indices) {
                val gain = envelope.next()
                val effectiveGain =
                    if (duckInput) {
                        currentDuck = (currentDuck + duckStep).coerceIn(PRIORITY_SPEAKER_DUCKING_GAIN, 1f)
                        gain * currentDuck
                    } else {
                        gain
                    }
                if (sampleIndex < input.samples.size) mixed[sampleIndex] += input.samples[sampleIndex] * effectiveGain
            }
        }
        if (hasSamples) hasPriorAudio = true
        advanceDuckingState(sampleCount, priorityDuckingEnabled, priorityAudible, duckStep)
        if (!hasSamples) {
            limiter.advanceSilence(sampleCount)
            return ShortArray(0)
        }
        return limiter.process(mixed)
    }

    fun forget(clientId: Int) {
        gains.remove(clientId)
    }

    fun advanceSilence(samples: Int) {
        limiter.advanceSilence(samples)
        if (samples <= 0) return
        val holdConsumed = minOf(priorityHoldRemainingSamples, samples)
        priorityHoldRemainingSamples -= holdConsumed
        val releaseSamples = samples - holdConsumed
        if (releaseSamples > 0 && duckingGain < 1f) {
            duckingGain = (duckingGain + (DUCKING_RANGE / PRIORITY_RELEASE_SAMPLES) * releaseSamples).coerceAtMost(1f)
        }
    }

    fun resetOutputHistory() = limiter.reset()

    fun reset() {
        gains.clear()
        limiter.reset()
        hasPriorAudio = false
        priorityHoldRemainingSamples = 0
        duckingGain = 1f
    }

    private fun advanceDuckingState(
        sampleCount: Int,
        priorityDuckingEnabled: Boolean,
        priorityAudible: Boolean,
        duckStep: Float,
    ) {
        if (sampleCount <= 0) return
        if (duckStep != 0f) {
            duckingGain = (duckingGain + duckStep * sampleCount).coerceIn(PRIORITY_SPEAKER_DUCKING_GAIN, 1f)
        }
        if (priorityDuckingEnabled && !priorityAudible && priorityHoldRemainingSamples > 0) {
            priorityHoldRemainingSamples = (priorityHoldRemainingSamples - sampleCount).coerceAtLeast(0)
        }
    }

    private fun hasAudibleSignal(samples: ShortArray): Boolean {
        for (sample in samples) {
            if (sample > PRIORITY_SPEECH_THRESHOLD || sample < -PRIORITY_SPEECH_THRESHOLD) return true
        }
        return false
    }

    internal companion object {
        private const val PRIORITY_SPEECH_THRESHOLD = 32

        /** -10 dB amplitude attenuation (10^(-10/20)). */
        const val PRIORITY_SPEAKER_DUCKING_GAIN = 0.31622776f
        private const val DUCKING_RANGE = 1f - PRIORITY_SPEAKER_DUCKING_GAIN

        /** 300 ms hold at 48 kHz bridges natural syllable pauses and single lost packets. */
        const val PRIORITY_HOLD_SAMPLES = 14_400

        /** 20 ms fast attack at 48 kHz. */
        const val PRIORITY_ATTACK_SAMPLES = 960

        /** 150 ms smooth recovery at 48 kHz after hold expires. */
        const val PRIORITY_RELEASE_SAMPLES = 7_200
    }
}
