package com.mbta.app.model

/** AI 가 일한 시간과 그동안 만든(출력) 토큰. 토큰을 알 수 없는 연결은 0 */
data class WorkStat(val elapsedMs: Long, val outputTokens: Long = 0L)

/** "45초", "3분 12초", "1시간 3분 12초" */
fun formatElapsed(ms: Long): String {
    val total = (ms / 1_000L).coerceAtLeast(0L)
    val hours = total / 3_600L
    val minutes = total % 3_600L / 60L
    return buildString {
        if (hours > 0L) append("${hours}시간 ")
        if (hours > 0L || minutes > 0L) append("${minutes}분 ")
        append("${total % 60L}초")
    }
}

/** 작업 중 표시: "3분 12초 · 출력 8.4K" */
fun WorkStat.label(): String =
    formatElapsed(elapsedMs) + if (outputTokens > 0L) " · 출력 ${formatTokens(outputTokens)}" else ""

/** 끝난 답 아래 표시: "입력 47.5K · 출력 73 · 3분 12초". 아는 값이 없으면 null */
fun answerStats(message: ChatMessage): String? = listOfNotNull(
    if (message.inputTokens > 0L || message.outputTokens > 0L) {
        "입력 ${formatTokens(message.inputTokens)} · 출력 ${formatTokens(message.outputTokens)}"
    } else null,
    if (message.elapsedMs > 0L && !message.isError) formatElapsed(message.elapsedMs) else null,
).joinToString(" · ").ifEmpty { null }
