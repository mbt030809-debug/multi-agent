package com.mbta.app.service

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleCompactSchedulerTest {

    @After
    fun tearDown() {
        IdleCompactScheduler.registerHandler(null)
        IdleCompactScheduler.registerHeadlessCompactedListener(null)
        IdleCompactScheduler.consumePendingHeadlessCompactedIds()
        IdleCompactScheduler.setHeadlessRunning(false)
    }

    @Test
    fun foregroundHandlerUnregistrationSwitchesDispatchToHeadless() {
        assertFalse(IdleCompactScheduler.shouldDispatchForeground())
        IdleCompactScheduler.registerHandler { }
        assertTrue(IdleCompactScheduler.shouldDispatchForeground())
        IdleCompactScheduler.registerHandler(null)
        assertFalse(IdleCompactScheduler.shouldDispatchForeground())
    }

    @Test
    fun followUpTriggerAppliesRetryBackoffWhenStillDue() {
        val now = 1_000_000L
        assertNull(IdleCompactScheduler.resolveFollowUpTriggerAtMs(null, now))
        assertEquals(
            now + IdleCompactScheduler.RETRY_DELAY_MS,
            IdleCompactScheduler.resolveFollowUpTriggerAtMs(now, now)
        )
        assertEquals(
            now + IdleCompactScheduler.RETRY_DELAY_MS,
            IdleCompactScheduler.resolveFollowUpTriggerAtMs(now - 5_000L, now)
        )
        assertEquals(
            now + 60_000L,
            IdleCompactScheduler.resolveFollowUpTriggerAtMs(now + 60_000L, now)
        )
    }

    @Test
    fun shouldSkipRescheduleDeduplicatesWithinTenSecondsUnlessForced() {
        val base = 5_000_000L
        assertFalse(IdleCompactScheduler.shouldSkipReschedule(0L, base))
        assertTrue(IdleCompactScheduler.shouldSkipReschedule(base, base + 9_999L))
        assertFalse(IdleCompactScheduler.shouldSkipReschedule(base, base + 10_000L))
        assertFalse(IdleCompactScheduler.shouldSkipReschedule(base, base + 1_000L, force = true))
    }

    @Test
    fun headlessCompactedIdsAreBufferedUntilConsumedOrListenerAttached() {
        IdleCompactScheduler.notifyHeadlessCompacted(setOf("s1", "s2"))
        val received = mutableListOf<Set<String>>()
        IdleCompactScheduler.registerHeadlessCompactedListener { received.add(it) }
        assertEquals(listOf(setOf("s1", "s2")), received)
        assertTrue(IdleCompactScheduler.consumePendingHeadlessCompactedIds().isEmpty())

        IdleCompactScheduler.notifyHeadlessCompacted(setOf("s3"))
        assertEquals(listOf(setOf("s1", "s2"), setOf("s3")), received)
    }
}
