package com.mbta.app.agent

/** 웹·CLI 응답을 다루는 순수 함수 */
private val askMarkerRegex = Regex("<<ASK>>([\\s\\S]*?)<</ASK>>")

fun stripAskMarker(text: String): String = text.replace(askMarkerRegex, "").trim()

/** 메시지 끝에 질문 카드 표시를 붙임 (화면이 이 표시를 읽어 질문창을 그림) */
fun withAskMarker(text: String, cardJson: String?): String =
    if (cardJson == null) text else "$text\n\n<<ASK>>$cardJson<</ASK>>"

/** 웹 화면에서 긁은 응답 텍스트에서 질문 카드(질문/선택지/기타/건너뛰기/제출) 줄을 제거 */
fun removeCardLines(text: String, cardJson: String?): String {
    if (cardJson.isNullOrBlank()) return text
    return runCatching {
        val obj = org.json.JSONObject(cardJson)
        val drop = mutableSetOf("기타", "건너뛰기", "제출", "skip", "submit", "other")
        obj.optString("question").trim().takeIf { it.isNotEmpty() }?.let { drop.add(it) }
        val arr = obj.optJSONArray("options")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                o.optString("label").trim().takeIf { it.isNotEmpty() }?.let { drop.add(it) }
                o.optString("description").trim().takeIf { it.isNotEmpty() }?.let { drop.add(it) }
            }
        }
        text.lines().filter { it.trim() !in drop && !it.trim().matches(Regex("^\\d+$")) }
            .joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }.getOrDefault(text)
}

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
