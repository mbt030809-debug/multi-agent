package com.mbta.app.network

import com.mbta.app.data.AppPrefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeRefineSchedulerTest {
    private val hour = 3_600_000L

    @Test
    fun manualNeverRuns() {
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_MANUAL, 6, 0L, 100 * hour, afterWork = true))
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_MANUAL, 6, 0L, 100 * hour, afterWork = false))
    }

    @Test
    fun onDoneRunsOnlyAfterWorkAndNotTooOften() {
        val now = 10 * hour
        assertTrue(KnowledgeRefineScheduler.due(AppPrefs.REFINE_ON_DONE, 6, 0L, now, afterWork = true))
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_ON_DONE, 6, 0L, now, afterWork = false))
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_ON_DONE, 6, now - 30_000L, now, afterWork = true))
        assertTrue(KnowledgeRefineScheduler.due(AppPrefs.REFINE_ON_DONE, 6, now - 61_000L, now, afterWork = true))
    }

    @Test
    fun intervalRunsWhenEnoughHoursPassed() {
        val now = 10 * hour
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_INTERVAL, 3, now - 2 * hour, now, afterWork = false))
        assertTrue(KnowledgeRefineScheduler.due(AppPrefs.REFINE_INTERVAL, 3, now - 3 * hour, now, afterWork = false))
        // 작업이 끝났다고 주기가 앞당겨지지는 않음
        assertFalse(KnowledgeRefineScheduler.due(AppPrefs.REFINE_INTERVAL, 3, now - hour, now, afterWork = true))
    }
}
