package com.mbta.app.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitMarkTest {
    private fun usage(pct: Int?, label: String = "", r5: Long = 0L, r7: Long = 0L) =
        AgentTokenUsage(panelId = "c", quotaPercent = pct, quotaLabel = label, quotaResetFiveHourMs = r5, quotaResetWeekMs = r7)

    @Test
    fun isLimitHit_onlyWhenFiveHourOrWeekIsUsedUp() {
        assertTrue(isLimitHit(usage(0), 100L))
        assertTrue(isLimitHit(usage(60, "5시간 60% · 주간 0%"), 100L))
        assertFalse(isLimitHit(usage(1, "5시간 1% · 주간 10%"), 100L))
        assertFalse(isLimitHit(usage(null), 100L))
        assertFalse(isLimitHit(null, 100L))
    }

    @Test
    fun isLimitHit_clearsAfterResetTime() {
        assertTrue(isLimitHit(usage(0, r5 = 200L), 100L))
        assertFalse(isLimitHit(usage(0, r5 = 200L), 200L))
        assertFalse(isLimitHit(usage(50, "주간 0%", r7 = 200L), 300L))
    }
}
