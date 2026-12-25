package com.mbta.app.chat

internal val codeFenceRegex = Regex("```[\\s\\S]*?```")
private val inlineCodeRegex = Regex("`([^`\\n]+)`")
private val mdLinkRegex = Regex("\\[([^\\]\\n]+)]\\((?:https?|file)://[^)\\s]+\\)")
private val urlRegex = Regex("(?:https?|file)://\\S+")
private val permissionCardRegex = Regex(
    "(?:flagged\\s+as\\s+potentially\\s+unsafe|위험\\s*요소\\s*검토|민감하다고\\s*생각하실\\s*수도\\s*있는\\s*작업)",
    RegexOption.IGNORE_CASE
)
private val permissionLastLineRegex = Regex(
    "(?:\\[y/n]|\\(y/n\\)|\\(yes/no\\)|allow\\s+once|always\\s+allow|" +
        "^(?:do\\s+you\\s+want\\s+to|would\\s+you\\s+like\\s+to)\\s+(?:allow|approve|grant|run|execute)\\b|" +
        "^(?:이\\s*작업을|명령\\s*실행을|권한을|파일\\s*(?:수정|삭제)을).{0,20}(?:허용|승인)(?:할까요|하시겠습니까)\\s*\\??$)",
    RegexOption.IGNORE_CASE
)
/** 사용자의 답을 기다리는 질문 하나 */
internal data class DetectedQuestion(
    /** 질문 글 그대로. 웹은 화면의 질문과 글자까지 같아야 답을 받으므로 다른 말을 붙이지 않음 */
    val title: String,
    val options: List<String>,
    val isPermission: Boolean = false,
    val webCard: Boolean = false,
    /** false 면 하나만 고름 */
    val multiSelect: Boolean = true,
    /** 질문 아래에 덧붙일 안내 */
    val note: String = ""
)

/**
 * 구조화 질문(<<ASK>>{json}<</ASK>>)을 읽음 — AskUserQuestion 입력 형식과 단순 형식 모두 지원. 읽지 못하면 빈 목록.
 * 웹 질문 카드는 같은 메시지에서 다음 질문으로 바뀌므로 하나만 다룸. 선택지가 [minOptions] 보다 적은 질문이 있으면 읽지 못한 것으로 봄
 */
internal fun parseAskQuestions(raw: String, minOptions: Int = 2): List<DetectedQuestion> {
    val body = com.mbta.app.agent.lastAskMarkerJson(raw) ?: return emptyList()
    return runCatching {
        val obj = org.json.JSONObject(body)
        val web = obj.optBoolean("web")
        val all = obj.optJSONArray("questions")?.takeIf { it.length() > 0 }?.let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } } ?: listOf(obj)
        val asked = if (web) all.take(1) else all
        val extra = if (web && all.size > 1) {
            "(추가 질문 ${all.size - 1}개는 직접 입력에 함께 답해 주세요: " + all.drop(1).joinToString(" / ") { it.optString("question") } + ")"
        } else ""
        asked.map { q ->
            val title = q.optString("question").ifBlank { q.optString("header") }
            val arr = q.optJSONArray("options")
            val options = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                val o = arr!!.get(i)
                val label = if (o is org.json.JSONObject) {
                    val d = o.optString("description")
                    if (d.isNotBlank()) "${o.optString("label")} — $d" else o.optString("label")
                } else o.toString()
                label.trim().takeIf { it.isNotEmpty() }
            }
            if (title.isBlank() || options.size < minOptions) return emptyList()
            DetectedQuestion(title, options, obj.optBoolean("permission", false), web, q.optBoolean("multiSelect", true), extra)
        }
    }.getOrDefault(emptyList())
}

internal fun parseAskMarker(raw: String): DetectedQuestion? = parseAskQuestions(raw).firstOrNull()

/** 답의 끝이 권한·위험 명령을 허용할지 묻는 글이면 그 질문. 일반 대화의 '허용' 이라는 낱말은 세지 않음 */
internal fun permissionPromptOf(rawContent: String): DetectedQuestion? {
    val lines = rawContent
        .replace(codeFenceRegex, "")
        .replace(mdLinkRegex, "$1")
        .replace(inlineCodeRegex, "$1")
        .replace(urlRegex, "")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    val block = lines.takeLast(12).joinToString("\n")
    val tail = lines.takeLast(3).map { it.lowercase() }
    val last = lines.last()
    val explicitPair =
        (tail.any { it == "허용" } && tail.any { it == "허용 안 함" || it == "거부" }) ||
            (tail.any { it == "allow" || it == "approve" } && tail.any { it == "deny" || it == "don't allow" || it == "reject" })
    val webApproval = explicitPair ||
        (permissionCardRegex.containsMatchIn(block) && tail.any { it == "허용" || it == "allow" || it == "허용 안 함" || it == "deny" })
    val listedOrQuoted = last.first() in "-*•\"'"
    if (!webApproval && (listedOrQuoted || !permissionLastLineRegex.containsMatchIn(last))) return null
    val options = if (block.contains("허용 안 함") || tail.any { it == "허용 안 함" }) listOf("허용", "허용 안 함") else listOf("허용", "항상 허용", "거부")
    return DetectedQuestion(title = block.take(500), options = options, isPermission = true)
}
