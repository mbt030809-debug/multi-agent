package com.mbta.app.chat

import com.mbta.app.model.WebMedia
import com.mbta.app.agent.stripAskMarker
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.HANDOFF_PROGRESS_PREFIX
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.MessageRole

/** 세션 전달에 쓰는 글 (요약 요청문, 요약 검사, 새 AI에게 보낼 인수인계 글) */
object HandoffText {
    /** 새 AI에게 보내는 인수인계 글의 첫 글자. 화면에서는 이 글을 접어서 보여줌 */
    const val CONTEXT_PREFIX = "[세션 인수인계 —"

    /** 요약을 만드는 동안 대화에 잠깐 두는 안내의 시작 글자 */
    const val PROGRESS_PREFIX = HANDOFF_PROGRESS_PREFIX

    /** 요청문에만 있는 표시. 답에 들어 있으면 요청문을 그대로 읽어 온 것 */
    const val REQUEST_TAG = "[MbtA 인수인계 요약 요청]"

    /** 새 AI에게 요약과 함께 원문으로 넘기는 마지막 메시지 수 */
    const val RECENT_COUNT = 4

    /** 웹·CLI 연결에서 이 길이를 넘기면 본문 대신 .txt 파일로 전달 */
    const val TXT_THRESHOLD = 6000

    private const val TRAILING_INSTRUCTION =
        "위 인수인계 맥락을 정확히 숙지했다면 핵심만 2~3줄로 확인 응답해 주세요. 바로 이어서 작업하겠습니다."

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

    /** 웹·CLI 에서 다시 읽어 온 대화에서 앱이 보낸 요약 요청(인수인계·압축)과 그 답을 뺌 */
    fun withoutSummaryExchange(messages: List<ChatMessage>): List<ChatMessage> {
        var skipReply = false
        return messages.filter { m ->
            val isRequest = m.role == MessageRole.USER &&
                (m.content.contains(REQUEST_TAG) || ContextCompaction.isCachedSummarizePrompt(m.content))
            val isItsReply = skipReply && m.role == MessageRole.ASSISTANT
            if (m.role == MessageRole.USER) skipReply = isRequest
            !isRequest && !isItsReply
        }
    }

    private fun plain(content: String) = WebMedia.forPrompt(stripAttMarker(stripAskMarker(content)))

    /**
     * 이미 이전 대화 복사본(imp_)이 들어 있는 세션에서 다시 전달할 때,
     * 복사본과 내용이 겹치는 이전 [세션 인수인계 — ...] 사용자 말풍선은 제외한다.
     */
    fun withoutRedundantHandoffs(messages: List<ChatMessage>): List<ChatMessage> {
        var sawImported = false
        return messages.filter { m ->
            if (m.id.startsWith(IMPORTED_ID_PREFIX)) {
                sawImported = true
                return@filter true
            }
            val isRedundantHandoff = sawImported &&
                m.role == MessageRole.USER &&
                m.content.trimStart().startsWith(CONTEXT_PREFIX)
            !isRedundantHandoff
        }
    }

    /**
     * 웹에서 다시 읽어 온 대화처럼 복사본 없이 [세션 인수인계 — ...] 메시지만 남아 있을 때,
     * 중첩된 인수인계 머리말·안내문·꼬리말을 재귀적으로 벗겨 평탄한 대화 기록만 남긴다.
     */
    fun unwrapNestedHandoff(content: String): String {
        var text = content.trim()
        repeat(8) {
            if (text.startsWith("[User]: $CONTEXT_PREFIX")) {
                text = text.removePrefix("[User]: ").trimStart()
            }
            if (!text.startsWith(CONTEXT_PREFIX)) return text
            val fullIdx = text.indexOf("\n### 이전 대화 원문\n")
            val summaryIdx = text.indexOf("\n### 이전 대화 요약")
            text = when {
                summaryIdx >= 0 && (fullIdx < 0 || summaryIdx < fullIdx) ->
                    text.substring(summaryIdx + 1)
                fullIdx >= 0 ->
                    text.substring(fullIdx + "\n### 이전 대화 원문\n".length)
                else -> return text
            }
            text = text.trim()
            if (text.endsWith(TRAILING_INSTRUCTION)) {
                text = text.removeSuffix(TRAILING_INSTRUCTION).trimEnd()
            }
        }
        return text
    }

    fun transcript(messages: List<ChatMessage>): String = buildString {
        withoutRedundantHandoffs(messages).forEach { m ->
            val text = plain(m.content)
            if (m.role == MessageRole.USER && text.trimStart().startsWith(CONTEXT_PREFIX)) {
                val inner = unwrapNestedHandoff(text)
                if (inner.isNotBlank()) append(inner).append("\n\n")
            } else {
                val who = if (m.role == MessageRole.USER) "User" else m.agentName.ifBlank { "Assistant" }
                append("[$who]: $text\n\n")
            }
        }
    }.trimEnd()

    /** 다른 AI 로 바꾼 뒤 첫 전송 앞에 붙이는 앞 대화 원문. 기록이 없으면 빈 글 */
    fun carryBlock(messages: List<ChatMessage>): String {
        val text = transcript(messages)
        if (text.isBlank()) return ""
        return "[이전 대화 원문 — 다른 AI 와 하던 대화를 이어서 맡습니다. 아래를 참고해 마지막 요청에 답하세요]\n$text\n\n[이번 요청]\n"
    }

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

    /** 대화 원문이 길어 .txt 파일로 넘겨 요약을 요청할 때 쓰는 프롬프트 */
    fun summaryFilePrompt(filename: String, charCount: Int, filePath: String? = null): String = buildString {
        append(REQUEST_TAG).append('\n')
        append("이 작업을 다른 세션의 AI가 이어받습니다. 이어받는 AI는 지금까지의 대화를 볼 수 없습니다.\n")
        if (!filePath.isNullOrBlank()) {
            append("대화 기록이 길어(${charCount}자) 아래 경로의 txt 파일로 전달합니다. 먼저 해당 파일을 읽어 내용을 요약해 주세요.\n")
            append("[📎 첨부: $filename]\n경로: $filePath\n")
            append("- 파일을 고치거나 명령을 실행하지 말고, 위 파일만 읽어 요약 글만 답하세요.\n")
        } else {
            append("대화 기록이 길어(${charCount}자) 첨부된 `$filename` 파일로 전달합니다. 첨부 파일을 읽어 내용을 요약해 주세요.\n")
            append("- 도구를 실행하거나 파일을 고치지 말고 요약 글만 답하세요.\n")
        }
        append("- 아래 항목 이름을 그대로 쓰고, 해당 내용이 없으면 '없음'이라고 적으세요.\n")
        sections.forEach { append("  · ").append(it).append('\n') }
        append("- 파일 경로, 폴더, 저장소, 브랜치, 커밋, 명령어, 오류 문구, 버전은 줄이지 말고 정확히 적으세요.\n")
        append("- 확인되지 않은 내용은 지어내지 말고, 확인하지 않은 것은 '미확인'이라고 적으세요.")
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
        append('\n').append(TRAILING_INSTRUCTION)
    }

    /** 인수인계 내용을 담을 .txt 파일 이름 생성 */
    fun txtFilename(sessionTitle: String): String {
        val safe = sessionTitle.trim()
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
            .trim('_')
            .take(32)
            .ifBlank { "session" }
        return "handoff_${safe}.txt"
    }

    /** 본문이 길어 .txt 파일로 넘길 때 함께 보내는 짧은 안내 프롬프트 */
    fun fileContext(
        sessionTitle: String,
        fromName: String,
        toName: String,
        projectName: String,
        workDir: String,
        filename: String,
        charCount: Int,
        filePath: String? = null
    ): String = buildString {
        append("$CONTEXT_PREFIX 기존 세션 '$sessionTitle' ($fromName → $toName)]\n")
        append("[현재 프로젝트] $projectName")
        if (workDir.isNotBlank()) append(" · 작업 경로: $workDir")
        append('\n')
        if (!filePath.isNullOrBlank()) {
            append("[📎 첨부: $filename]\n경로: $filePath\n")
            append("\n인수인계 본문이 길어(${charCount}자) 위 경로의 txt 파일로 전달합니다. 해당 파일을 먼저 읽어 전체 맥락을 파악해 주세요.\n")
        } else {
            append("\n인수인계 본문이 길어(${charCount}자) 첨부된 `$filename` 파일로 전달합니다. 첨부 파일을 먼저 읽어 전체 맥락을 파악해 주세요.\n")
        }
        append('\n').append(TRAILING_INSTRUCTION)
    }
}
