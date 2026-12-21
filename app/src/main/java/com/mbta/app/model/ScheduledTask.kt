package com.mbta.app.model

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
enum class ScheduleRepeat {
    ONCE,
    DAILY,
    WEEKLY,
    INTERVAL_HOURS
}

@Serializable
enum class ScheduleActionKind {
    AI_PROMPT,
    SHELL_COMMAND
}

@Serializable
data class ScheduledTask(
    val id: String,
    val title: String,
    val enabled: Boolean = true,
    val repeat: ScheduleRepeat = ScheduleRepeat.DAILY,
    val hour: Int = 9,
    val minute: Int = 0,
    /** ISO 요일 (1=월 .. 7=일), WEEKLY 반복에서 사용 */
    val dayOfWeek: Int = 1,
    /** 시간 간격 (1..168), INTERVAL_HOURS 반복에서 사용 */
    val intervalHours: Int = 6,
    val actionKind: ScheduleActionKind = ScheduleActionKind.AI_PROMPT,
    /** AI_PROMPT 실행 CLI 종류: agy | claude | opencode */
    val cliKind: String = "agy",
    /** 작업 폴더 (비면 홈 ~) */
    val cwd: String = "",
    /** AI 프롬프트 또는 셸 명령 */
    val payload: String = "",
    val lastRunAtMs: Long = 0L,
    val lastStatus: String = "",
    val lastOutput: String = "",
    val nextRunAtMs: Long = 0L
)

object ScheduleCalculator {
    private val shortTimeFmt = DateTimeFormatter.ofPattern("MM/dd HH:mm", Locale.US)

    fun dayOfWeekKo(isoDay: Int): String = when (isoDay.coerceIn(1, 7)) {
        1 -> "월"
        2 -> "화"
        3 -> "수"
        4 -> "목"
        5 -> "금"
        6 -> "토"
        else -> "일"
    }

    fun formatScheduleSummary(task: ScheduledTask): String {
        val hm = String.format(Locale.US, "%02d:%02d", task.hour.coerceIn(0, 23), task.minute.coerceIn(0, 59))
        return when (task.repeat) {
            ScheduleRepeat.ONCE -> "1회 $hm"
            ScheduleRepeat.DAILY -> "매일 $hm"
            ScheduleRepeat.WEEKLY -> "매주 ${dayOfWeekKo(task.dayOfWeek)} $hm"
            ScheduleRepeat.INTERVAL_HOURS -> "${task.intervalHours.coerceIn(1, 168)}시간마다"
        }
    }

    fun formatRunTimeShort(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return "-"
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId).format(shortTimeFmt)
    }

    /**
     * 다음 실행 시각(epoch ms)을 계산한다.
     * 비활성이거나 이미 실행된 1회성 작업은 null 을 반환한다.
     */
    fun computeNextRunAtMs(
        task: ScheduledTask,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long? {
        if (!task.enabled) return null
        val h = task.hour.coerceIn(0, 23)
        val m = task.minute.coerceIn(0, 59)
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)

        return when (task.repeat) {
            ScheduleRepeat.ONCE -> {
                if (task.lastRunAtMs > 0L) return null
                val todayTarget = nowZdt.withHour(h).withMinute(m).withSecond(0).withNano(0)
                val target = if (todayTarget.toInstant().toEpochMilli() > nowMs) {
                    todayTarget
                } else {
                    todayTarget.plusDays(1)
                }
                target.toInstant().toEpochMilli()
            }
            ScheduleRepeat.DAILY -> {
                val todayTarget = nowZdt.withHour(h).withMinute(m).withSecond(0).withNano(0)
                val target = if (todayTarget.toInstant().toEpochMilli() > nowMs) {
                    todayTarget
                } else {
                    todayTarget.plusDays(1)
                }
                target.toInstant().toEpochMilli()
            }
            ScheduleRepeat.WEEKLY -> {
                val targetDow = DayOfWeek.of(task.dayOfWeek.coerceIn(1, 7))
                val todayDowVal = nowZdt.dayOfWeek.value
                val deltaDays = ((targetDow.value - todayDowVal) + 7) % 7
                var target = nowZdt.plusDays(deltaDays.toLong())
                    .withHour(h).withMinute(m).withSecond(0).withNano(0)
                if (target.toInstant().toEpochMilli() <= nowMs) {
                    target = target.plusWeeks(1)
                }
                target.toInstant().toEpochMilli()
            }
            ScheduleRepeat.INTERVAL_HOURS -> {
                val stepMs = task.intervalHours.coerceIn(1, 168) * 3_600_000L
                val candidate = if (task.lastRunAtMs > 0L) task.lastRunAtMs + stepMs else nowMs + stepMs
                if (candidate > nowMs) candidate else nowMs + stepMs
            }
        }
    }
}
