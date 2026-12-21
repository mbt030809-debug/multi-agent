package com.mbta.app.model

import com.mbta.app.data.ScheduleStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleCalculatorTest {
    private val kst = ZoneId.of("Asia/Seoul")

    @Test
    fun dailyComputesTodayIfFutureOtherwiseTomorrow() {
        val now = ZonedDateTime.of(2026, 12, 22, 8, 30, 0, 0, kst).toInstant().toEpochMilli()
        val taskFuture = ScheduledTask(id = "1", title = "오전", repeat = ScheduleRepeat.DAILY, hour = 9, minute = 0)
        val expectedToday = ZonedDateTime.of(2026, 12, 22, 9, 0, 0, 0, kst).toInstant().toEpochMilli()
        assertEquals(expectedToday, ScheduleCalculator.computeNextRunAtMs(taskFuture, now, kst))

        val taskPast = ScheduledTask(id = "2", title = "새벽", repeat = ScheduleRepeat.DAILY, hour = 8, minute = 0)
        val expectedTomorrow = ZonedDateTime.of(2026, 12, 23, 8, 0, 0, 0, kst).toInstant().toEpochMilli()
        assertEquals(expectedTomorrow, ScheduleCalculator.computeNextRunAtMs(taskPast, now, kst))
    }

    @Test
    fun weeklyComputesNextMatchingWeekday() {
        // 2026-12-22 는 화요일 (ISO 2)
        val now = ZonedDateTime.of(2026, 12, 22, 10, 0, 0, 0, kst).toInstant().toEpochMilli()
        val tuesdayMorning = ScheduledTask(
            id = "w1", title = "주간", repeat = ScheduleRepeat.WEEKLY,
            dayOfWeek = 2, hour = 9, minute = 0
        )
        val nextTue = ZonedDateTime.of(2026, 12, 29, 9, 0, 0, 0, kst).toInstant().toEpochMilli()
        assertEquals(nextTue, ScheduleCalculator.computeNextRunAtMs(tuesdayMorning, now, kst))

        val thursday = ScheduledTask(
            id = "w2", title = "목요일", repeat = ScheduleRepeat.WEEKLY,
            dayOfWeek = 4, hour = 18, minute = 30
        )
        val expectedThu = ZonedDateTime.of(2026, 12, 24, 18, 30, 0, 0, kst).toInstant().toEpochMilli()
        assertEquals(expectedThu, ScheduleCalculator.computeNextRunAtMs(thursday, now, kst))
    }

    @Test
    fun onceReturnsNullAfterRunAndDisabledReturnsNull() {
        val now = ZonedDateTime.of(2026, 12, 22, 8, 0, 0, 0, kst).toInstant().toEpochMilli()
        val ranOnce = ScheduledTask(id = "o1", title = "1회", repeat = ScheduleRepeat.ONCE, lastRunAtMs = now - 1000L)
        assertNull(ScheduleCalculator.computeNextRunAtMs(ranOnce, now, kst))

        val disabled = ScheduledTask(id = "d1", title = "꺼짐", enabled = false)
        assertNull(ScheduleCalculator.computeNextRunAtMs(disabled, now, kst))
    }

    @Test
    fun intervalHoursRespectsLastRunAndSummaryFormats() {
        val now = 1_700_000_000_000L
        val task = ScheduledTask(
            id = "iv1", title = "간격", repeat = ScheduleRepeat.INTERVAL_HOURS,
            intervalHours = 4, lastRunAtMs = now - 3_600_000L
        )
        assertEquals(now + 3 * 3_600_000L, ScheduleCalculator.computeNextRunAtMs(task, now, kst))
        assertEquals("4시간마다", ScheduleCalculator.formatScheduleSummary(task))
        assertEquals(
            "매주 화 09:05",
            ScheduleCalculator.formatScheduleSummary(
                ScheduledTask(id = "f", title = "f", repeat = ScheduleRepeat.WEEKLY, dayOfWeek = 2, hour = 9, minute = 5)
            )
        )
    }

    @Test
    fun scheduleStoreRoundTripPersistsTasks() {
        val dir = Files.createTempDirectory("mbta-sched-test").toFile()
        try {
            val file = File(dir, "scheduled_tasks.json")
            val sample = listOf(
                ScheduledTask(
                    id = "s1",
                    title = "주간 점검",
                    repeat = ScheduleRepeat.WEEKLY,
                    dayOfWeek = 2,
                    hour = 9,
                    minute = 0,
                    actionKind = ScheduleActionKind.AI_PROMPT,
                    cliKind = "agy",
                    payload = "점검 실행"
                )
            )
            ScheduleStore.saveToFile(file, sample)
            val loaded = ScheduleStore.loadFromFile(file)
            assertEquals(1, loaded.size)
            assertEquals("주간 점검", loaded[0].title)
            assertEquals(ScheduleActionKind.AI_PROMPT, loaded[0].actionKind)
            assertTrue(file.isFile)
        } finally {
            dir.deleteRecursively()
        }
    }
}
