package com.mbta.app.agent

/** 웹·CLI 응답을 다루는 순수 함수 */
val askMarkerRegex = Regex("<<ASK>>\\s*(\\{(?:(?!<<ASK>>)[\\s\\S])*?\\})\\s*(?:<</ASK>>|<<ASK>>|</ASK>>|<</ASK>|</ASK>)")

private val askCodeFenceRegex = Regex("```[\\s\\S]*?```")
private val askInlineCodeRegex = Regex("`[^`\\n]+`")

/** 코드 블록·인라인 코드 범위를 구해, 문서 설명용 예시가 실제 질문 마커로 오인되지 않게 함 */
private fun codeSpanRanges(text: String): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    askCodeFenceRegex.findAll(text).forEach { ranges.add(it.range) }
    askInlineCodeRegex.findAll(text).forEach { m ->
        if (ranges.none { r -> m.range.first >= r.first && m.range.last <= r.last }) ranges.add(m.range)
    }
    return ranges
}

private fun isInsideCode(range: IntRange, codeRanges: List<IntRange>): Boolean =
    codeRanges.any { r -> range.first >= r.first && range.last <= r.last }

/** 코드 블록·인라인 코드 밖에 있는 마지막 <<ASK>> 마커 매치를 반환 */
fun lastAskMarkerMatch(text: String): MatchResult? {
    val codes = codeSpanRanges(text)
    return askMarkerRegex.findAll(text).lastOrNull { !isInsideCode(it.range, codes) }
}

/** 코드 블록·인라인 코드 밖에 있는 마지막 <<ASK>> 마커의 JSON 본문 */
fun lastAskMarkerJson(text: String): String? =
    lastAskMarkerMatch(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

/** 실제 유효한 질문 JSON(question/header + options 2개 이상 또는 questions 배열)인지 검증 */
private fun isValidAskJson(body: String): Boolean = runCatching {
    val obj = org.json.JSONObject(body)
    val qs = obj.optJSONArray("questions")
    val target = if (qs != null && qs.length() > 0) qs.getJSONObject(0) else obj
    val q = target.optString("question").ifBlank { target.optString("header") }
    val opts = target.optJSONArray("options")
    q.isNotBlank() && opts != null && opts.length() >= 2
}.getOrDefault(false)

/**
 * 서브/AI 응답이 실제로 사용자 질문을 던지고 멈춘 상태인지 판정.
 * - 코드 블록·인라인 코드 안의 문법 예시는 무시
 * - 유효한 질문 JSON이어야 함
 * - 마커 뒤에 긴 본문이나 '[결과] 완료'가 이어지면 설명용 인용으로 보고 질문 대기로 판정하지 않음
 */
fun hasActiveAskMarker(text: String): Boolean {
    val match = lastAskMarkerMatch(text) ?: return false
    val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
    if (!isValidAskJson(body)) return false
    val trailing = text.substring(match.range.last + 1).trim()
    if (trailing.length > 80) return false
    if (Regex("""(?m)^\s*`?\[결과]\s*완료""").containsMatchIn(trailing)) return false
    return true
}

fun stripAskMarker(text: String): String {
    val codes = codeSpanRanges(text)
    val sb = StringBuilder(text.length)
    var lastEnd = 0
    for (m in askMarkerRegex.findAll(text)) {
        if (isInsideCode(m.range, codes)) continue
        sb.append(text, lastEnd, m.range.first)
        lastEnd = m.range.last + 1
    }
    sb.append(text, lastEnd, text.length)
    return sb.toString().trim()
}

/** 메시지 끝에 질문 카드 표시를 붙임 (화면이 이 표시를 읽어 질문창을 그림) */
fun withAskMarker(text: String, cardJson: String?): String =
    if (cardJson == null) text else "$text\n\n<<ASK>>$cardJson<</ASK>>"

/** CLI 진행 줄에서 끝난 도구 표시와 중복을 걸러냄 */
fun filterProgressLines(lines: List<String>): List<String> {
    val hasTextOutput = lines.any { it.startsWith("💬 ") }
    val finishedTool = Regex("^⚙️.*\\((done|completed|finished)\\)$", RegexOption.IGNORE_CASE)
    return lines.filter { line ->
        val t = line.trim()
        !t.matches(finishedTool) && !(hasTextOutput && t.startsWith("⚙️ "))
    }.fold(mutableListOf()) { acc, line ->
        if (acc.lastOrNull() != line) acc.add(line)
        acc
    }
}

/** 다시 열었을 때 같은 대화로 돌아갈 수 있는 주소인지 */
fun isSavableConversationUrl(currentUrl: String, baseUrl: String): Boolean {
    val c = currentUrl.trim().trimEnd('/')
    val b = baseUrl.trim().trimEnd('/')
    if (c.isBlank() || c == b) return false
    val lower = c.lowercase()
    if (lower.contains("accounts.google.com") || lower.contains("/login") || lower.contains("/signin") || lower.contains("/oauth")) {
        return false
    }
    return lower.contains("/c/") ||
        lower.contains("/chat/") ||
        lower.contains("/app/") ||
        lower.contains("/r/") ||
        Regex("/code/(?:session_)?[a-z0-9_-]{8,}").containsMatchIn(lower)
}

/** 웹 모델·effort 전환 결과(JSON) → (성공 여부, 안내 문구) */
fun summarizeWebSwitch(label: String, json: String, target: String? = null): Pair<Boolean, String> {
    return runCatching {
        val o = org.json.JSONObject(json)
        val clicked = o.optString("clicked")
        val after = o.optString("after")
        val picker = o.optString("picker")
        val err = o.optString("error")
        // 모델은 눌렀는데 버튼 표시가 안 바뀌고 목표 모델 이름도 없으면 실제로는 적용되지 않은 것으로 봄
        val verified = target == null || o.optBoolean("already") || after.isBlank() || after != picker ||
            after.lowercase().contains(target.lowercase())
        if (clicked.isNotBlank() && verified) {
            true to "웹 $label 전환: $clicked → 현재 표시: ${after.ifBlank { "?" }}"
        } else if (clicked.isNotBlank()) {
            false to "웹 $label 전환 확인 실패 — 눌렀지만 표시가 그대로입니다 (현재: ${after.ifBlank { "?" }})"
        } else {
            val why = when (err) {
                "nopicker" -> "모델 버튼을 못 찾음"
                "nowebview" -> "웹 화면이 아직 준비되지 않음"
                "timeout" -> "응답 시간 초과"
                "dialog" -> "웹에 확인 창이 떠서 취소함: ${o.optString("dialog")}"
                else -> "메뉴에서 항목을 못 찾음"
            }
            false to "웹 $label 전환 실패 — $why" + (if (picker.isNotBlank()) " (버튼: $picker)" else "")
        }
    }.getOrDefault(false to "웹 $label 전환 결과를 읽지 못함")
}
