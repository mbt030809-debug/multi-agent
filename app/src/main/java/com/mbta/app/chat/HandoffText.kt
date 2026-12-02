package com.mbta.app.chat

import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole

/** 세션 전달에 쓰는 글 (요약 요청문, 요약 검사, 새 AI에게 보낼 인수인계 글) */
object HandoffText {
    /** 새 AI에게 보내는 인수인계 글의 첫 글자. 화면에서는 이 글을 접어서 보여줌 */
    const val CONTEXT_PREFIX = "[세션 인수인계 —"

    /** 요약을 만드는 동안 대화에 잠깐 두는 안내의 시작 글자 */
    const val PROGRESS_PREFIX = "⏳ 인수인계 요약 중"

    /** 요청문에만 있는 표시. 답에 들어 있으면 요청문을 그대로 읽어 온 것 */
    const val REQUEST_TAG = "[MbtA 인수인계 요약 요청]"

    /** 새 AI에게 요약과 함께 원문으로 넘기는 마지막 메시지 수 */
    const val RECENT_COUNT = 4

    private val sections = listOf(
        "목표",
        "사용자의 지시와 제약",
        "결정한 내용",
        "파일 경로",
        "한 작업",
        "현재 상태",
        "남은 일",
        "오류와 주의점"
    )

    /** 웹에서 다시 읽어 온 대화에서 요약 요청과 그 답을 뺌 */
    fun withoutSummaryExchange(messages: List<ChatMessage>): List<ChatMessage> {
        var skipReply = false
        return messages.filter { m ->
            val isRequest = m.role == MessageRole.USER && m.content.contains(REQUEST_TAG)
            val isItsReply = skipReply && m.role == MessageRole.ASSISTANT
            if (m.role == MessageRole.USER) skipReply = isRequest
            !isRequest && !isItsReply
        }
    }

    private fun plain(content: String) = stripAttMarker(stripAskMarker(content))

    fun transcript(messages: List<ChatMessage>): String = buildString {
        messages.forEach { m ->
            val who = if (m.role == MessageRole.USER) "User" else m.agentName.ifBlank { "Assistant" }
            append("[$who]: ${plain(m.content)}\n\n")
        }
    }.trimEnd()

    /** transcript 가 비어 있으면 AI가 지금 대화에서 직접 알고 있는 내용으로 요약 */
    fun summaryPrompt(transcript: String): String = buildString {
        append(REQUEST_TAG).append('\n')
        append("이 작업을 다른 세션의 AI가 이어받습니다. 이어받는 AI는 지금까지의 대화를 볼 수 없습니다.\n")
        if (transcript.isBlank()) append("지금까지 이 대화에서 한 내용을 요약해 주세요.\n")
        else append("아래 [대화 기록]의 내용을 요약해 주세요.\n")
        append("- 도구를 실행하거나 파일을 고치지 말고 요약 글만 답하세요.\n")
        append("- 아래 항목 이름을 그대로 쓰고, 해당 내용이 없으면 '없음'이라고 적으세요.\n")
        sections.forEach { append("  · ").append(it).append('\n') }
        append("- 파일 경로, 폴더, 저장소, 브랜치, 커밋, 명령어, 오류 문구, 버전은 줄이지 말고 정확히 적으세요.\n")
        append("- 확인되지 않은 내용은 지어내지 말고, 확인하지 않은 것은 '미확인'이라고 적으세요.")
        if (transcript.isNotBlank()) append("\n\n[대화 기록]\n").append(transcript)
    }

    /** 사용 한도 안내처럼 요약이 아닌 답으로 대화를 바꾸지 않도록 확인 */
    fun isUsableSummary(text: String): Boolean =
        !text.contains(REQUEST_TAG) && text.contains("파일 경로") && text.contains("남은 일")

    /** summary 가 null 이면 전체 원문 방식 (messages 전부를 넣음) */
    fun context(
        sessionTitle: String,
        fromName: String,
        toName: String,
        projectName: String,
        workDir: String,
        messages: List<ChatMessage>,
        summary: String?,
        summaryAuthor: String,
        gitSnapshot: String
    ): String = buildString {
        append("$CONTEXT_PREFIX 기존 세션 '$sessionTitle' ($fromName → $toName)]\n")
        append("[현재 프로젝트] $projectName")
        if (workDir.isNotBlank()) append(" · 작업 경로: $workDir")
        append("\n※ 이어서 작업할 대상은 위 프로젝트입니다. 아래 과거 대화에 등장하는 다른 프로젝트·앱(예: 키보드 앱)은 이미 끝났거나 별개 작업이므로, 사용자가 명시하지 않는 한 그쪽으로 작업하지 마세요. 최근 대화 원문을 최우선으로 따르세요.\n")
        if (summary != null) {
            append("\n### 이전 대화 요약 ($summaryAuthor 작성)\n").append(summary.trim()).append('\n')
            append("\n### 최근 대화 원문\n").append(transcript(messages.takeLast(RECENT_COUNT))).append('\n')
        } else {
            append("\n### 이전 대화 원문\n").append(transcript(messages)).append('\n')
        }
        if (gitSnapshot.isNotBlank()) append('\n').append(gitSnapshot)
        append("\n위 인수인계 맥락을 정확히 숙지했다면 핵심만 2~3줄로 확인 응답해 주세요. 바로 이어서 작업하겠습니다.")
    }
}
