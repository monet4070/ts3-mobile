package io.github.ts3mobile.app.settings

import android.content.Context

internal data class StarPromptRecord(
    val successfulSessions: Int = 0,
    val totalConnectedMs: Long = 0L,
    val shownCount: Int = 0,
    val snoozedUntilMs: Long = 0L,
    val permanentlySuppressed: Boolean = false,
)

/**
 * Pure, fail-closed policy for the tasteful post-session GitHub Star prompt.
 * Prompts only after multiple clean voice sessions, while idle, at most twice total,
 * and never again after starring, dismissing forever, or opening the repository.
 */
internal object StarPromptPolicy {
    const val MIN_SESSION_DURATION_MS = 60_000L
    const val MIN_SUCCESSFUL_SESSIONS = 3
    const val MIN_TOTAL_CONNECTED_MS = 10L * 60_000L
    const val FALLBACK_SESSION_COUNT = 5
    const val MAX_SHOWN_COUNT = 2
    const val SNOOZE_DURATION_MS = 14L * 24L * 3_600_000L

    fun recordSessionCompleted(
        record: StarPromptRecord,
        durationMs: Long,
        cleanDisconnect: Boolean,
    ): StarPromptRecord {
        if (record.permanentlySuppressed || !cleanDisconnect || durationMs < MIN_SESSION_DURATION_MS) return record
        val clampedDuration = durationMs.coerceAtMost(24L * 3_600_000L)
        return record.copy(
            successfulSessions = (record.successfulSessions + 1).coerceAtMost(1_000),
            totalConnectedMs = (record.totalConnectedMs + clampedDuration).coerceAtLeast(record.totalConnectedMs),
        )
    }

    fun shouldPrompt(
        record: StarPromptRecord,
        nowMs: Long,
        sessionEndedCleanly: Boolean,
    ): Boolean {
        if (!sessionEndedCleanly || record.permanentlySuppressed) return false
        if (record.shownCount >= MAX_SHOWN_COUNT) return false
        if (record.snoozedUntilMs > 0L && nowMs < record.snoozedUntilMs) return false
        val metUsage =
            record.successfulSessions >= MIN_SUCCESSFUL_SESSIONS &&
                (record.totalConnectedMs >= MIN_TOTAL_CONNECTED_MS || record.successfulSessions >= FALLBACK_SESSION_COUNT)
        return metUsage
    }

    fun canSnooze(record: StarPromptRecord): Boolean = record.shownCount < MAX_SHOWN_COUNT

    fun onPromptShown(record: StarPromptRecord): StarPromptRecord = record.copy(shownCount = record.shownCount + 1)

    fun onSnoozed(
        record: StarPromptRecord,
        nowMs: Long,
    ): StarPromptRecord =
        if (record.shownCount >= MAX_SHOWN_COUNT) {
            record.copy(permanentlySuppressed = true)
        } else {
            record.copy(snoozedUntilMs = nowMs + SNOOZE_DURATION_MS)
        }

    fun onPermanentlySuppressed(record: StarPromptRecord): StarPromptRecord = record.copy(permanentlySuppressed = true)
}

internal object StarPromptPrefs {
    private const val PREFS_NAME = "star_prompt_state"
    private const val KEY_SESSIONS = "successful_sessions"
    private const val KEY_CONNECTED_MS = "total_connected_ms"
    private const val KEY_SHOWN_COUNT = "shown_count"
    private const val KEY_SNOOZED_UNTIL = "snoozed_until_ms"
    private const val KEY_SUPPRESSED = "permanently_suppressed"

    /** Fail-closed: if local storage cannot be read, suppress prompts rather than nagging repeatedly. */
    fun read(context: Context): StarPromptRecord =
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            StarPromptRecord(
                successfulSessions = prefs.getInt(KEY_SESSIONS, 0).coerceAtLeast(0),
                totalConnectedMs = prefs.getLong(KEY_CONNECTED_MS, 0L).coerceAtLeast(0L),
                shownCount = prefs.getInt(KEY_SHOWN_COUNT, 0).coerceAtLeast(0),
                snoozedUntilMs = prefs.getLong(KEY_SNOOZED_UNTIL, 0L).coerceAtLeast(0L),
                permanentlySuppressed = prefs.getBoolean(KEY_SUPPRESSED, false),
            )
        }.getOrElse { StarPromptRecord(permanentlySuppressed = true) }

    fun write(
        context: Context,
        record: StarPromptRecord,
    ) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_SESSIONS, record.successfulSessions)
                .putLong(KEY_CONNECTED_MS, record.totalConnectedMs)
                .putInt(KEY_SHOWN_COUNT, record.shownCount)
                .putLong(KEY_SNOOZED_UNTIL, record.snoozedUntilMs)
                .putBoolean(KEY_SUPPRESSED, record.permanentlySuppressed)
                .apply()
        }
    }

    fun markRepositoryVisited(context: Context) {
        val current = read(context)
        if (!current.permanentlySuppressed) {
            write(context, StarPromptPolicy.onPermanentlySuppressed(current))
        }
    }
}
