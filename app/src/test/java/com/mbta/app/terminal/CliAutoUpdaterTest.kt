package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CliAutoUpdaterTest {

    @Test
    fun isCheckDue_respectsToggleAnd24HourInterval() {
        val now = 100_000_000L
        assertFalse(CliAutoUpdater.isCheckDue(enabled = false, lastCheckMs = 0L, nowMs = now))
        assertTrue(CliAutoUpdater.isCheckDue(enabled = true, lastCheckMs = 0L, nowMs = now))
        assertFalse(
            CliAutoUpdater.isCheckDue(
                enabled = true,
                lastCheckMs = now - CliAutoUpdater.CHECK_INTERVAL_MS + 1_000L,
                nowMs = now,
            )
        )
        assertTrue(
            CliAutoUpdater.isCheckDue(
                enabled = true,
                lastCheckMs = now - CliAutoUpdater.CHECK_INTERVAL_MS,
                nowMs = now,
            )
        )
    }

    @Test
    fun extractVersionAndCompareSemver() {
        assertEquals("2.1.353", CliAutoUpdater.extractVersion("2.1.353 (Claude Code)"))
        assertEquals("1.6.1", CliAutoUpdater.extractVersion("1.6.1\n"))
        assertTrue(CliAutoUpdater.isNewerVersion("2.1.353 (Claude Code)", "2.1.354"))
        assertFalse(CliAutoUpdater.isNewerVersion("2.1.353 (Claude Code)", "2.1.353"))
        assertFalse(CliAutoUpdater.isNewerVersion("2.1.354", "2.1.353"))
    }

    @Test
    fun parseShellResultAndSummarize() {
        val claudeUpdated = CliAutoUpdater.parseShellResult(
            label = "Claude",
            output = "MBTA_CUR=2.1.353 (Claude Code)\nMBTA_LAT=2.1.354\nMBTA_AFTER=2.1.354 (Claude Code)\nMBTA_STATUS=UPDATED\n",
            shellError = null,
        )
        val agyUpToDate = CliAutoUpdater.parseShellResult(
            label = "Antigravity",
            output = "MBTA_CUR=1.6.1\nMBTA_AFTER=1.6.1\nMBTA_STATUS=UP_TO_DATE\n",
            shellError = null,
        )
        assertTrue(claudeUpdated.updated)
        assertFalse(agyUpToDate.updated)
        val summary = CliAutoUpdater.summarizeResults(listOf(claudeUpdated, agyUpToDate))
        assertTrue(summary.updatedAny)
        assertTrue(summary.message.contains("Claude 2.1.353→2.1.354"))

        val allLatest = CliAutoUpdater.summarizeResults(listOf(agyUpToDate))
        assertFalse(allLatest.updatedAny)
        assertEquals("최신 유지 (Antigravity 1.6.1)", allLatest.message)
    }
}
