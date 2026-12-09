package io.github.ts3mobile.app.settings

import io.github.ts3mobile.app.service.MAX_PARTICIPANT_VOLUME_PERCENT
import io.github.ts3mobile.app.service.ParticipantAudioSettings

internal const val MAX_PERSISTED_PARTICIPANT_AUDIO = 200
private const val FORMAT_HEADER = "v1"
private const val SESSION_KEY_PREFIX = "session:"

internal fun isPersistableParticipantAudioKey(key: String): Boolean =
    key.isNotBlank() &&
        !key.startsWith(SESSION_KEY_PREFIX) &&
        key.none { it == '\n' || it == '\r' || it == '\t' }

internal fun applyParticipantAudioLruUpdate(
    existing: Map<String, ParticipantAudioSettings>,
    key: String,
    settings: ParticipantAudioSettings,
    maxEntries: Int = MAX_PERSISTED_PARTICIPANT_AUDIO,
): LinkedHashMap<String, ParticipantAudioSettings> {
    val normalized =
        settings.copy(volumePercent = settings.volumePercent.coerceIn(0, MAX_PARTICIPANT_VOLUME_PERCENT))
    val result = LinkedHashMap<String, ParticipantAudioSettings>(existing.size + 1)
    for ((existingKey, existingValue) in existing) {
        if (existingKey != key) result[existingKey] = existingValue
    }
    if (normalized != ParticipantAudioSettings()) {
        result[key] = normalized
    }
    while (result.size > maxEntries) {
        val eldest = result.keys.firstOrNull() ?: break
        result.remove(eldest)
    }
    return result
}

internal fun encodeParticipantAudioEntries(entries: Map<String, ParticipantAudioSettings>): String =
    buildString {
        append(FORMAT_HEADER)
        for ((uid, value) in entries) {
            if (!isPersistableParticipantAudioKey(uid)) continue
            append('\n')
            append(uid)
            append('\t')
            append(value.volumePercent.coerceIn(0, MAX_PARTICIPANT_VOLUME_PERCENT))
            append('\t')
            append(if (value.muted) '1' else '0')
        }
    }

internal fun decodeParticipantAudioEntries(
    raw: String,
    maxEntries: Int = MAX_PERSISTED_PARTICIPANT_AUDIO,
): LinkedHashMap<String, ParticipantAudioSettings> {
    if (raw.isBlank()) return LinkedHashMap()
    val lines = raw.lineSequence().iterator()
    if (!lines.hasNext() || lines.next() != FORMAT_HEADER) return LinkedHashMap()
    val result = LinkedHashMap<String, ParticipantAudioSettings>()
    while (lines.hasNext()) {
        val parts = lines.next().split('\t')
        if (parts.size != 3) continue
        val uid = parts[0]
        if (!isPersistableParticipantAudioKey(uid)) continue
        val volume = parts[1].toIntOrNull()?.coerceIn(0, MAX_PARTICIPANT_VOLUME_PERCENT) ?: continue
        val muted =
            when (parts[2]) {
                "1" -> true
                "0" -> false
                else -> continue
            }
        val settings = ParticipantAudioSettings(volumePercent = volume, muted = muted)
        if (settings == ParticipantAudioSettings()) continue
        result.remove(uid)
        result[uid] = settings
        while (result.size > maxEntries) {
            val eldest = result.keys.firstOrNull() ?: break
            result.remove(eldest)
        }
    }
    return result
}
