package com.mbta.app.chat

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind

/**
 * AI 가 필요할 때만 LLM Wiki 를 읽게 하는 약속.
 * 요청마다 짧은 안내만 붙이고, AI 가 답 전체를 `[[WIKI: 검색어]]` 한 줄로 쓰면 앱이 위키를 검색해 결과를 다음 글로 보냄.
 * 웹·API·CLI 어느 연결이든 글만 주고받으면 되므로 같은 방식으로 동작함.
 */
object WikiLookup {
    const val HINT = "[LLM 위키 안내] 이 앱은 카파시 LLM Wiki(~/storage/shared/MbtA-Vault/llm-wiki/wiki/)를 사용한다. " +
        "과거 결정·수치·원인·금지사항이 필요할 때만 참고하라: " +
        "로컬 파일 도구가 있으면 `wiki/index.md`를 먼저 읽고 관련 문서·`[[링크]]`를 직접 확인하며, 중요한 결정이 확정되면 `SCHEMA.md` 규칙대로 위키와 `index.md`·`log.md`를 갱신하라. " +
        "파일 도구가 없는 연결이면 답 전체를 `[[WIKI: 검색어]]` 한 줄로만 써서 조회하라."
    const val RESULT_TAG = "[위키 조회 결과"
    private val MARKER = Regex("""^\[\[WIKI:\s*(.{1,120}?)\s*]]$""", RegexOption.IGNORE_CASE)

    /** 도구 호출을 직접 지원하는 연결: API 3종(앱이 실행), Claude Code 브릿지(MCP), OpenCode(자체 도구). 이들은 표식 안내가 필요 없음 */
    fun hasNativeTools(conn: AiConnection): Boolean = when (conn.kind) {
        ConnectionKind.CLAUDE_API, ConnectionKind.OPENAI_API, ConnectionKind.GEMINI_API -> true
        ConnectionKind.REMOTE_CONTROL -> conn.endpointUrl.lowercase().let {
            it.contains("/claude") || it.contains("/opencode")
        }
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
