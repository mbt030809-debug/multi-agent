package com.mbta.app.model

import java.time.DateTimeException
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone

/** 한도 초과 문구의 리셋 시각 표현: "resets 8:10am (UTC)", "resets Monday 9:00am", "resets 20:10 KST", "resets 3pm (America/New_York)" 등 */
private val resetPhrase = Regex(
    """resets?\s+(?:(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s*\(([A-Za-z][A-Za-z0-9_+\-/]{0,40})\)|\s+([A-Za-z]{1,5})\b)?""",
    RegexOption.IGNORE_CASE
)

/** 약어 시간대 → 시간대 이름. 여기에 없는 약어는 해석하지 않음(재개 안 함) */
private val zoneIds = mapOf(
    "UTC" to "UTC", "GMT" to "UTC", "Z" to "UTC",
    "KST" to "Asia/Seoul", "JST" to "Asia/Tokyo",
    "PST" to "America/Los_Angeles", "PDT" to "America/Los_Angeles",
    "EST" to "America/New_York", "EDT" to "America/New_York",
    "CET" to "Europe/Paris", "CEST" to "Europe/Paris", "BST" to "Europe/London"
)

private val weekdays = mapOf(
    "sunday" to Calendar.SUNDAY, "monday" to Calendar.MONDAY, "tuesday" to Calendar.TUESDAY, "wednesday" to Calendar.WEDNESDAY,
    "thursday" to Calendar.THURSDAY, "friday" to Calendar.FRIDAY, "saturday" to Calendar.SATURDAY
)

/**
 * 괄호 안 시간대: "America/New_York" 같은 IANA 이름이면 그대로(대소문자 구분), 아니면 약어 표.
 * 알 수 없으면 null (TimeZone.getTimeZone 은 모르는 이름을 조용히 GMT 로 바꾸므로 ZoneId 로 확인)
 */
private fun resetZone(key: String): TimeZone? {
    if ('/' in key) return try { TimeZone.getTimeZone(ZoneId.of(key)) } catch (e: DateTimeException) { null }
    return zoneIds[key.uppercase()]?.let { TimeZone.getTimeZone(it) }
}

/** 날짜가 붙은 표현의 앞부분: "Resets Dec 27 at " */
private val datedReset = Regex(
    """resets?\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2}),?\s+(?:at\s+)?(?=\d)""",
    RegexOption.IGNORE_CASE
)
private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

/** 리셋 시각 뒤에 여유를 두는 시간(ms): 서버 쪽 리셋이 조금 늦게 풀리는 것을 피함 */
const val LIMIT_RESUME_MARGIN_MS = 90_000L

/**
 * 한도 문구의 리셋 시각을 다음 도래 시각(epoch ms, 여유 포함)으로. 시간대가 없으면 [deviceZone]. 지난 시각이면 다음 날(요일 지정이면 다음 해당 요일, 날짜 지정이면 그 날짜만).
 * 해석할 수 없으면(시각·요일·알 수 없는 시간대) null: 재개하지 않고 사용자 안내만 남김
 */
fun limitResumeAt(text: String, now: Long, deviceZone: TimeZone = TimeZone.getDefault()): Long? {
    val dated = datedReset.find(text)
    val month = dated?.let { months.indexOf(it.groupValues[1].lowercase()) }
    val day = dated?.groupValues?.get(2)?.toInt()
    val m = resetPhrase.find(if (dated == null) text else text.replaceRange(dated.range, "resets ")) ?: return null
    val weekday = m.groupValues[1].lowercase()
    var hour = m.groupValues[2].toIntOrNull() ?: return null
    val minute = if (m.groupValues[3].isBlank()) 0 else m.groupValues[3].toInt()
    val meridiem = m.groupValues[4].lowercase()
    if (minute !in 0..59) return null
    if (meridiem.isNotBlank()) {
        if (hour !in 1..12) return null
        hour = hour % 12 + if (meridiem == "pm") 12 else 0
    } else if (hour !in 0..23) return null
    val zoneKey = m.groupValues[5].ifBlank { m.groupValues[6] }
    val zone = if (zoneKey.isBlank()) deviceZone else resetZone(zoneKey) ?: return null
    val want = weekday.takeIf { it.isNotBlank() }?.let { weekdays[it] }
    val base = Calendar.getInstance(zone).apply { timeInMillis = now }
    for (i in 0..if (dated == null) 8 else 40) {
        val c = (base.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, i)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (want != null && c.get(Calendar.DAY_OF_WEEK) != want) continue
        if (dated != null && (c.get(Calendar.MONTH) != month || c.get(Calendar.DAY_OF_MONTH) != day)) continue
        if (c.timeInMillis > now) return c.timeInMillis + LIMIT_RESUME_MARGIN_MS
    }
    return null
}
