package com.mbta.app.model

private val weekRemaining = Regex("주간\\s*(\\d{1,3})%")

/** `!` 마크를 띄울지: 조회한 5시간 또는 주간 한도가 다 찼고 아직 초기화 시각 전인 경우만 */
fun isLimitHit(usage: AgentTokenUsage?, nowMs: Long): Boolean {
    if (usage == null) return false
    fun open(resetMs: Long) = resetMs <= 0L || nowMs < resetMs
    val fiveHour = usage.quotaPercent == 0 && open(usage.quotaResetFiveHourMs)
    val week = weekRemaining.find(usage.quotaLabel)?.groupValues?.get(1)?.toIntOrNull() == 0 && open(usage.quotaResetWeekMs)
    return fiveHour || week
}
