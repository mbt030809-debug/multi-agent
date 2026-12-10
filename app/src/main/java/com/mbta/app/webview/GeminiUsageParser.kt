package com.mbta.app.webview

internal data class GeminiUsageQuad(val first: Int, val second: String, val third: Long, val fourth: Long)

internal fun parseGeminiUsageText(text: String): GeminiUsageQuad? {
    if (text.isBlank()) return null
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    var curUsed: Int? = null
    var weekUsed: Int? = null
    var curResetMs = 0L
    var weekResetMs = 0L
    var section = "" // "cur" | "week"

    val pctRegex = Regex("""(\d{1,3})\s*%\s*(?:사용됨|used)""", RegexOption.IGNORE_CASE)
    for (line in lines) {
        when {
            line.contains("현재 사용량") || line.contains("Current usage", ignoreCase = true) -> section = "cur"
            line.contains("주간 한도") || line.contains("Weekly limit", ignoreCase = true) -> section = "week"
        }
        val pm = pctRegex.find(line)
        if (pm != null) {
            val u = pm.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
            if (u != null) {
                if (section == "week") weekUsed = u
                else if (section == "cur") curUsed = u
            }
        }
        if (line.contains("초기화") || line.contains("Resets", ignoreCase = true)) {
            val ms = parseKoreanOrEnglishResetTime(line)
            if (ms > 0L) {
                if (section == "week") weekResetMs = ms
                else if (section == "cur") curResetMs = ms
            }
        }
    }
    if (curUsed == null && weekUsed == null) return null
    val h5 = curUsed?.let { 100 - it }
    val d7 = weekUsed?.let { 100 - it }
    val primary = h5 ?: d7 ?: return null
    val parts = buildList {
        if (h5 != null) add("5시간 ${h5}%")
        if (d7 != null) add("주간 ${d7}%")
    }
    return GeminiUsageQuad(primary, parts.joinToString(" · "), curResetMs, weekResetMs)
}

private fun parseKoreanOrEnglishResetTime(line: String): Long {
    val now = java.util.Calendar.getInstance()
    val cal = java.util.Calendar.getInstance()
    val dateMatch = Regex("""(\d{1,2})월\s*(\d{1,2})일""").find(line)
    val timeMatch = Regex("""(오전|오후|AM|PM)?\s*(\d{1,2}):(\d{2})""", RegexOption.IGNORE_CASE).find(line)
        ?: return 0L
    val ampm = timeMatch.groupValues[1].trim().uppercase()
    var hour = timeMatch.groupValues[2].toIntOrNull() ?: return 0L
    val minute = timeMatch.groupValues[3].toIntOrNull() ?: return 0L
    if (ampm == "오후" || ampm == "PM") {
        if (hour < 12) hour += 12
    } else if (ampm == "오전" || ampm == "AM") {
        if (hour == 12) hour = 0
    }
    cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
    cal.set(java.util.Calendar.MINUTE, minute)
    cal.set(java.util.Calendar.SECOND, 0)
    cal.set(java.util.Calendar.MILLISECOND, 0)
    if (dateMatch != null) {
        val month = (dateMatch.groupValues[1].toIntOrNull() ?: return 0L) - 1
        val day = dateMatch.groupValues[2].toIntOrNull() ?: return 0L
        cal.set(java.util.Calendar.MONTH, month)
        cal.set(java.util.Calendar.DAY_OF_MONTH, day)
        if (cal.timeInMillis < now.timeInMillis - 24L * 3600_000L) {
            cal.add(java.util.Calendar.YEAR, 1)
        }
    } else if (cal.timeInMillis <= now.timeInMillis) {
        cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
    }
    return cal.timeInMillis
}

