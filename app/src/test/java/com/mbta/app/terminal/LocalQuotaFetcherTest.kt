package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalQuotaFetcherTest {
    @Test
    fun parseClaudeUsageJson_extractsRemainingAndResets() {
        val raw = """
            {
              "five_hour": { "utilization": 28.4, "resets_at": "2026-12-19T08:00:00Z" },
              "seven_day": { "utilization": 61.0, "resets_at": "2026-12-24T00:00:00Z" }
            }
        """.trimIndent()
        val res = LocalQuotaFetcher.parseClaudeUsageJson(raw)
        assertEquals(72, res.pct)
        assertEquals("5시간 72% · 주간 39%", res.label)
        assertTrue(res.fiveHourResetMs > 0L)
        assertTrue(res.weekResetMs > res.fiveHourResetMs)
    }

    @Test
    fun parseAgyUsageOutput_parsesTabSeparatedRows() {
        val out = """
            Gemini	Five Hour	84%	2h 30m
            Gemini	Weekly	65%	4d 1h
            Claude/GPT	Five Hour	90%	1h 15m
            Claude/GPT	Weekly	80%	5d
        """.trimIndent()
        val now = 1_700_000_000_000L
        val res = LocalQuotaFetcher.parseAgyUsageOutput(out, nowMs = now)
        assertEquals(84, res.pct)
        assertEquals("5시간 84% · 주간 65% · Claude/GPT 5시간 90% · 주간 80%", res.label)
        assertEquals(now + (2 * 3600 + 30 * 60) * 1000L, res.fiveHourResetMs)
        assertEquals(now + (4 * 86400 + 3600) * 1000L, res.weekResetMs)
    }

    @Test
    fun parseAgyUsageOutput_returnsNullOnEmpty() {
        val res = LocalQuotaFetcher.parseAgyUsageOutput("no quota info")
        assertNull(res.pct)
        assertEquals("", res.label)
    }
}
