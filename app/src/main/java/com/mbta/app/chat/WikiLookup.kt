package com.mbta.app.chat

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind

/**
 * AI 가 필요할 때만 wiki-connect 를 읽게 하는 약속.
 * 요청마다 짧은 안내만 붙이고, AI 가 답 전체를 `[[WIKI: 검색어]]` 한 줄로 쓰면 앱이 위키를 검색해 결과를 다음 글로 보냄.
 * 웹·API·CLI 어느 연결이든 글만 주고받으면 되므로 같은 방식으로 동작함.
 */
object WikiLookup {
    const val HINT = "[작업 위키 안내] 이 앱에는 이전 작업 기록 위키가 있다. 과거 작업·결정·원인을 알아야 답할 수 있을 때만 조회하고, 아니면 조회 없이 바로 답해라. " +
        "조회하려면 답 전체를 `[[WIKI: 검색어]]` 한 줄로만 써라. 앱이 결과를 보내 준다."
    const val RESULT_TAG = "[위키 조회 결과"
    private val MARKER = Regex("""^\[\[WIKI:\s*(.{1,120}?)\s*]]$""", RegexOption.IGNORE_CASE)

    /** 도구 호출을 직접 지원하는 연결: API 3종(앱이 실행)과 Claude Code 브릿지(MCP). 이들은 표식 안내가 필요 없음 */
    fun hasNativeTools(conn: AiConnection): Boolean = when (conn.kind) {
        ConnectionKind.CLAUDE_API, ConnectionKind.OPENAI_API, ConnectionKind.GEMINI_API -> true
        ConnectionKind.REMOTE_CONTROL -> conn.endpointUrl.lowercase().contains("/claude")
        else -> false
    }

    /** 답 전체가 조회 요청이면 검색어, 아니면 null (코드 서식 기호는 무시) */
    fun query(answer: String): String? =
        MARKER.find(answer.trim().trim('`').trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    /** 앱이 보낸 조회 결과 글인지. 한 번 조회한 턴에서 다시 조회하지 않게 하는 데 씀 */
    fun isResult(text: String): Boolean = text.startsWith(RESULT_TAG)

    fun followUp(query: String, context: String): String =
        "$RESULT_TAG: $query]\n${context.ifBlank { "관련 기록 없음" }}\n\n위 결과를 참고해 방금 요청에 이어서 답해라. 더 조회하지 마라."
}
