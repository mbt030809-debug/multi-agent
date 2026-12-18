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
private val openEndedSignoffRegex = Regex(
    "(?:도와드릴까요|궁금한|있으신가요|있으세요|있나요|있을까요|말씀해\\s*주세요|알려\\s*주세요|확인해\\s*보시고)",
    RegexOption.IGNORE_CASE
)
private val confirmQuestionEndingRegex = Regex(
    "(?:할까요|진행할까요|적용할까요|수정할까요|푸시할까요|빌드할까요|드릴까요|하시겠습니까|할래요|원하시나요|어떨까요|괜찮을까요|좋을까요|맞나요|맞을까요)\\s*\\??$"
)
private val englishYesNoQuestionRegex = Regex(
    "^(?:shall|should|would|do|can|could|may)\\s+[^\\n]{3,}\\?$",
    RegexOption.IGNORE_CASE
)
private val numberedOptionRegex = Regex("^\\s*([1-8])[.)]\\s+(.+)$")

internal data class DetectedQuestion(
    val title: String,
    val options: List<String>,
    val isPermission: Boolean = false,
    val webCard: Boolean = false,
    /** false 면 하나만 고름 */
    val multiSelect: Boolean = true,
    /** 질문이 여러 개일 때(AskUserQuestion) 지금이 몇 번째인지(0부터)와 전체 개수. 하나뿐이면 0/1 */
    val step: Int = 0,
    val total: Int = 1
)

/**
 * 질문창을 숨기거나 열 때 쓰는 구분값. 웹 질문 카드는 질문이 여러 개면 같은 메시지에서 다음 질문으로 바뀌므로
 * 질문 내용까지 구분함. 그 밖의 질문은 글이 늘면 제목이 달라질 수 있어 메시지로만 구분.
 */
internal fun DetectedQuestion.dismissKey(messageId: String): String =
    if (webCard) "$messageId\n$title\n${options.joinToString("\n")}" else if (total > 1) "$messageId#$step" else messageId

/** 선택지를 눌렀을 때의 새 선택. 단일 선택은 하나만 남고, 선택된 것을 다시 누르면 해제 */
internal fun toggleChoice(selected: Set<Int>, index: Int, multiSelect: Boolean): Set<Int> = when {
    index in selected -> selected - index
    multiSelect -> selected + index
    else -> setOf(index)
}

/** AI가 보낸 구조화 질문(<<ASK>>{json}<</ASK>>)을 그대로 파싱 — AskUserQuestion 입력 형식과 단순 형식 모두 지원 */
internal fun parseAskMarker(raw: String, index: Int = 0): DetectedQuestion? {
    val body = com.mbta.app.agent.lastAskMarkerJson(raw) ?: return null
    return runCatching {
        val obj = org.json.JSONObject(body)
        val qs = obj.optJSONArray("questions")
        val web = obj.optBoolean("web")
        // 웹 질문 카드는 같은 메시지에서 다음 질문으로 바뀌므로 한 개씩만 다룸. 그 밖의 여러 질문은 앱이 차례로 묻고 답을 모아 한 번에 보냄
        val total = if (qs != null && !web) qs.length().coerceAtLeast(1) else 1
        val step = index.coerceIn(0, total - 1)
        val first = if (qs != null && qs.length() > 0) qs.getJSONObject(if (web) 0 else step) else obj
        val question = first.optString("question").ifBlank { first.optString("header") }
        val arr = first.optJSONArray("options") ?: return@runCatching null
        val opts = (0 until arr.length()).mapNotNull { i ->
            val o = arr.get(i)
            val label = if (o is org.json.JSONObject) {
                val l = o.optString("label")
                val d = o.optString("description")
                if (d.isNotBlank()) "$l — $d" else l
            } else o.toString()
            label.trim().takeIf { it.isNotEmpty() }
        }
        if (question.isBlank() || opts.size < 2) return@runCatching null
        val extra = if (qs != null && web && qs.length() > 1) {
            "\n(추가 질문 ${qs.length() - 1}개는 세부 답변란에 함께 답해 주세요: " +
                (1 until qs.length()).joinToString(" / ") { qs.getJSONObject(it).optString("question") } + ")"
        } else ""
        DetectedQuestion(
            title = (if (total > 1) "(${step + 1}/$total) " else "") + question + extra, options = opts, isPermission = false, webCard = web,
            multiSelect = first.optBoolean("multiSelect", true), step = step, total = total
        )
    }.getOrNull()
}

/**
 * 알림·상태 마크(?)에 쓰는 질문 신호: AI 가 구조화해서 보낸 <<ASK>> 마커의 선택지뿐 (브리지가 AskUserQuestion 도구 호출을 이 마커로 넘김).
 * 글 모양(물음표·번호 목록·권한 문구)으로 추측하지 않는다. 웹 질문 카드는 사이트 화면 신호(webQuestion)로 따로 받음
 */
internal fun questionSignalOptions(content: String): List<String> =
    parseAskMarker(content)?.takeIf { !it.webCard }?.options.orEmpty()

internal fun detectQuickReplies(rawContent: String, structuredOnly: Boolean = false): List<String> =
    detectQuestionPrompt(rawContent, structuredOnly)?.options ?: emptyList()

internal fun detectQuestionPrompt(rawContent: String, structuredOnly: Boolean = false, askStep: Int = 0): DetectedQuestion? {
    if (rawContent.isBlank()) return null
    parseAskMarker(rawContent, askStep)?.let { return it }
    val cleaned = rawContent
        .replace(codeFenceRegex, "")
        .replace(mdLinkRegex, "$1")
        .replace(inlineCodeRegex, "$1")
        .replace(urlRegex, "")
        .trim()
    if (cleaned.isEmpty()) return null

    val nonBlankLines = cleaned.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (nonBlankLines.isEmpty()) return null

    val permBlock = nonBlankLines.takeLast(12).joinToString("\n")
    val tailThree = nonBlankLines.takeLast(3).map { it.lowercase() }
    val lastLine = nonBlankLines.last()
    val isBulletOrQuotedLast = lastLine.startsWith("-") || lastLine.startsWith("*") || lastLine.startsWith("•") || lastLine.startsWith("\"") || lastLine.startsWith("'")

    // 1. 실제 권한/승인/위험 명령 확인 프롬프트만 엄격하게 감지 (일반 대화의 '허용' 단어 오탐 방지)
    val hasExplicitAllowDenyPair =
        (tailThree.any { it == "허용" } && tailThree.any { it == "허용 안 함" || it == "거부" }) ||
            (tailThree.any { it == "allow" || it == "approve" } && tailThree.any { it == "deny" || it == "don't allow" || it == "reject" })
    val isWebApprovalCard = hasExplicitAllowDenyPair ||
        (permissionCardRegex.containsMatchIn(permBlock) && (tailThree.any { it == "허용" || it == "allow" || it == "허용 안 함" || it == "deny" }))
    val isDirectCliPermPrompt = !isBulletOrQuotedLast && permissionLastLineRegex.containsMatchIn(lastLine)
    if (isWebApprovalCard || isDirectCliPermPrompt) {
        val opts = if (permBlock.contains("허용 안 함") || tailThree.any { it == "허용 안 함" }) {
            listOf("허용", "허용 안 함")
        } else {
            listOf("허용", "항상 허용", "거부")
        }
        return DetectedQuestion(title = permBlock.take(500), options = opts, isPermission = true)
    }

    // Claude 세션: 구조화된 <<ASK>> 질문과 권한 카드만 허용 (글자 추측 오탐 방지)
    if (structuredOnly) return null

    // 2. 마지막 문장이 의례적인 마무리 인사/열린 질문이면 표시하지 않음
    if (openEndedSignoffRegex.containsMatchIn(lastLine)) {
        return null
    }

    // 3. 꼬리 영역(마지막 14줄)에 실제 질문 + 1번부터 시작하는 연속 선택지(2~8개)가 함께 있을 때만 질문지 추출
    val tailBlock = nonBlankLines.takeLast(14)
    val questionLine = tailBlock.lastOrNull { line ->
        !openEndedSignoffRegex.containsMatchIn(line) &&
            !numberedOptionRegex.matches(line) && (
            line.endsWith("?") ||
                confirmQuestionEndingRegex.containsMatchIn(line) ||
                englishYesNoQuestionRegex.containsMatchIn(line)
            )
    } ?: return null

    val optionMatches = tailBlock.mapNotNull { line ->
        val m = numberedOptionRegex.matchEntire(line) ?: return@mapNotNull null
        val num = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
        val label = m.groupValues[2]
            .replace("**", "")
            .replace("__", "")
            .trim()
            .take(180)
        if (label.isNotEmpty()) num to label else null
    }
    val startsFromOne = optionMatches.size >= 2 && optionMatches.first().first == 1 &&
        optionMatches.map { it.first } == (1..optionMatches.size).toList()
    if (startsFromOne) {
        return DetectedQuestion(
            title = questionLine.replace("**", "").trim(),
            options = optionMatches.map { it.second },
            isPermission = false
        )
    }

    // 4. 마지막 줄 자체가 명확한 확인/예·아니오 질문(?로 끝남)일 때만 표시
    // 단, 직전에 글머리(-, *, •) 항목이 2개 이상 있으면 여러 선택지를 나열한 것이므로 예·아니오로 오인하지 않음
    val bulletCount = tailBlock.count { it.startsWith("- ") || it.startsWith("* ") || it.startsWith("• ") }
    val isClearConfirmation = bulletCount < 2 && !isBulletOrQuotedLast && lastLine.endsWith("?") && (
        confirmQuestionEndingRegex.containsMatchIn(lastLine) ||
            englishYesNoQuestionRegex.containsMatchIn(lastLine) ||
            Regex("(?:할까요|하시겠습니까|할래요|괜찮을까요|맞나요|진행해|바꿀까요|넣을까요|뺄까요)").containsMatchIn(lastLine)
        )

    return if (isClearConfirmation) {
        DetectedQuestion(
            title = lastLine.replace("**", "").trim(),
            options = listOf("네, 진행해줘", "아니요"),
            isPermission = false
        )
    } else null
}
