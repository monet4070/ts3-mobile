package io.github.ts3mobile.audio.opus

enum class PlaybackComparison(internal val diagnosticCode: Long) {
    BASELINE(0),
    DYNAMIC(1),
    FIXED_130(2),
    PREFILL_20(3),
    STANDARD_BLUETOOTH(4),
    ;

    internal fun receivePolicy(profile: ReceiveDelayProfile): ReceivePolicy =
        ReceivePolicy(
            adaptive = this != FIXED_130,
            delayProfile = profile,
            dynamicSpeechPlayout = this == DYNAMIC,
            fixedDelayMs = if (this == FIXED_130) 130 else null,
        )
}
