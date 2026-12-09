package io.github.ts3mobile.app.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StarPromptPolicyTest {
    private val minute = 60_000L
    private val day = 24L * 3_600_000L

    @Test fun ignoresShortAndUncleanSessions() {
        var record = StarPromptRecord()
        record = StarPromptPolicy.recordSessionCompleted(record, 30_000L, cleanDisconnect = true)
        record = StarPromptPolicy.recordSessionCompleted(record, 20 * minute, cleanDisconnect = false)
        assertEquals(0, record.successfulSessions)
        assertEquals(0L, record.totalConnectedMs)
        assertFalse(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = true))
    }

    @Test fun becomesEligibleAfterThreeCleanSessionsAndTenMinutes() {
        var record = StarPromptRecord()
        repeat(2) {
            record = StarPromptPolicy.recordSessionCompleted(record, 5 * minute, cleanDisconnect = true)
            assertFalse(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = true))
        }
        record = StarPromptPolicy.recordSessionCompleted(record, 2 * minute, cleanDisconnect = true)
        assertTrue(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = true))
        assertFalse(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = false))
    }

    @Test fun fallbackEligibilityTriggersAtFiveShortValidSessions() {
        var record = StarPromptRecord()
        repeat(4) {
            record = StarPromptPolicy.recordSessionCompleted(record, minute, cleanDisconnect = true)
            assertFalse(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = true))
        }
        record = StarPromptPolicy.recordSessionCompleted(record, minute, cleanDisconnect = true)
        assertTrue(StarPromptPolicy.shouldPrompt(record, nowMs = 1_000L, sessionEndedCleanly = true))
    }

    @Test fun snoozeDelaysFourteenDaysAndCapsAtTwoTotalPrompts() {
        val t0 = 10_000L
        var record = StarPromptRecord(successfulSessions = 3, totalConnectedMs = 15 * minute)
        assertTrue(StarPromptPolicy.shouldPrompt(record, t0, sessionEndedCleanly = true))

        record = StarPromptPolicy.onPromptShown(record)
        assertTrue(StarPromptPolicy.canSnooze(record))
        record = StarPromptPolicy.onSnoozed(record, t0)
        assertFalse(StarPromptPolicy.shouldPrompt(record, t0 + 13 * day, sessionEndedCleanly = true))
        assertTrue(StarPromptPolicy.shouldPrompt(record, t0 + 14 * day, sessionEndedCleanly = true))

        record = StarPromptPolicy.onPromptShown(record)
        assertFalse(StarPromptPolicy.canSnooze(record))
        record = StarPromptPolicy.onSnoozed(record, t0 + 14 * day)
        assertTrue(record.permanentlySuppressed)
        assertFalse(StarPromptPolicy.shouldPrompt(record, t0 + 100 * day, sessionEndedCleanly = true))
    }

    @Test fun permanentSuppressionStopsAllFuturePromptsAndCounting() {
        val base = StarPromptRecord(successfulSessions = 5, totalConnectedMs = 30 * minute)
        val suppressed = StarPromptPolicy.onPermanentlySuppressed(base)
        assertFalse(StarPromptPolicy.shouldPrompt(suppressed, nowMs = 1_000L, sessionEndedCleanly = true))
        val afterAnother = StarPromptPolicy.recordSessionCompleted(suppressed, 10 * minute, cleanDisconnect = true)
        assertEquals(suppressed, afterAnother)
    }
}
