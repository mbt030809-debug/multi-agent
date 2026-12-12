package com.mbta.app.chat

import org.json.JSONObject

/**
 * 폴더 메인이 배분 JSON(`{"summary":…,"assignments":[…],"directAnswer":…}`)으로 낸 답을 사용자에게 보일 글로 바꾼 것.
 * [hasAssignments] 가 true 면 서브에게 일을 나누려던 답 (이 글만으로는 서브에게 보내지 못함)
 */
data class PlanReply(val text: String, val hasAssignments: Boolean)

/**
 * 메인 답 [raw] 가 배분 JSON 이면 보일 글을 돌려줌: 직접 답(directAnswer)이 있으면 그 글, 없으면 summary. 배분 JSON 이 아니거나 읽을 수 없으면 null.
 * JSON 원문을 사용자에게 보이지 않기 위한 것 (질문 표식 `<<ASK>>` 는 directAnswer 안에서 그대로 두어 질문 카드로 처리됨)
 */
fun readablePlanReply(raw: String): PlanReply? {
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    if (!cleaned.startsWith("{")) return null
    val s = cleaned.indexOf('{')
    val e = cleaned.lastIndexOf('}')
    if (e <= s) return null
    val obj = runCatching { JSONObject(cleaned.substring(s, e + 1)) }.getOrNull() ?: return null
    // 배분 JSON 의 표지: assignments 배열 또는 directAnswer 글. 그 밖의 JSON(사용자가 달라고 한 데이터 등)은 그대로 둠
    val assignments = obj.optJSONArray("assignments")
    if (assignments == null && !obj.has("directAnswer")) return null
    val text = obj.optString("directAnswer").trim().ifBlank { obj.optString("summary").trim() }
    return PlanReply(text, hasAssignments = (assignments?.length() ?: 0) > 0)
}

/** 메인 답을 화면에 둘 글로: 배분 JSON 이면 읽을 수 있는 글(없으면 [fallback]), 아니면 원문 그대로 */
fun mainReplyForDisplay(raw: String, fallback: String = ""): String =
    readablePlanReply(raw)?.text?.ifBlank { fallback } ?: raw
