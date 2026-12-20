package com.mbta.app.chat

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind

/**
 * 도구가 없는 AI(웹·API·agy·OpenCode)도 브리지 위키를 읽고 쓰게 하는 글 표식.
 * - 읽기: 답 전체가 `[[WIKI: 검색어]]` 한 줄이면 앱이 찾아서 결과를 다음 글로 보냄
 * - 쓰기: 답 안의 `[[WIKI+ 페이지 | 사실 | 출처]]` 줄(끝에 `| f2` 를 붙이면 그 사실을 끝내고 대체)을 앱이 기록함
 * Claude Code(브리지 /claude)는 MCP 위키 도구가 항상 붙으므로 표식 안내를 보내지 않음.
 */
object WikiLookup {
    const val HINT = "[위키 안내] 이 앱에는 사용자 위키가 있다. 이전 결정·원인·수치가 필요할 때만 답 전체를 " +
        "`[[WIKI: 검색어]]` 한 줄로 쓰면 앱이 찾아서 다음 글로 보낸다. 확인한 사실을 남길 때는 답 끝에 " +
        "`[[WIKI+ 페이지 | 사실 한 줄 | 출처]]` 줄을 쓴다(프로젝트는 projects/<이름>, 공통 개념은 concepts/<이름>). " +
        "출처(파일·커밋·대화·URL)는 반드시 적고, 바뀐 사실이면 끝에 `| f번호` 를 붙여 예전 사실을 끝낸다. " +
        "다른 페이지와 관계는 사실 안에 [[페이지]] 로 적는다."
    const val RESULT_TAG = "[위키 조회 결과"
    private val READ = Regex("""^\[\[WIKI:\s*(.{1,120}?)\s*]]$""", RegexOption.IGNORE_CASE)
    private val WRITE_START = Regex("""(?:^|\n)[ \t`]*\[\[WIKI\+\s*""", RegexOption.IGNORE_CASE)
    private val LINE_BREAK = Regex("""\s*\n\s*""")
    private val FACT_ID = Regex("""^f\d+$""", RegexOption.IGNORE_CASE)

    data class Record(val page: String, val fact: String, val source: String, val replaces: String = "")

    /** MCP 위키 도구가 붙는 연결: 브리지의 Claude Code */
    fun hasNativeTools(conn: AiConnection): Boolean =
        conn.kind == ConnectionKind.REMOTE_CONTROL && conn.endpointUrl.lowercase().contains("/claude")

    /** 답 전체가 조회 요청이면 검색어, 아니면 null (코드 서식 기호는 무시) */
    fun query(answer: String): String? =
        READ.find(answer.trim().trim('`').trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    /** 답 안의 기록 줄들(여러 줄로 나뉜 블록 포함). 페이지·사실·출처 중 하나라도 비면 뺌 */
    fun records(answer: String): List<Record> {
        val text = answer.replace("\r\n", "\n")
        val out = mutableListOf<Record>()
        var searchFrom = 0
        while (searchFrom < text.length) {
            val m = WRITE_START.find(text, searchFrom) ?: break
            val bodyStart = m.range.last + 1
            var i = bodyStart
            var depth = 1
            var endIdx = -1
            while (i < text.length) {
                if (text.startsWith("\n\n", i)) break
                when {
                    text.startsWith("[[", i) -> { depth++; i += 2; continue }
                    text.startsWith("]]", i) -> {
                        depth--
                        if (depth == 0) {
                            endIdx = i
                            break
                        }
                        i += 2
                        continue
                    }
                }
                i++
            }
            if (endIdx < 0) {
                searchFrom = bodyStart
                continue
            }
            val closeEnd = endIdx + 2
            val lineEnd = text.indexOf('\n', closeEnd).let { if (it < 0) text.length else it }
            val trailing = text.substring(closeEnd, lineEnd).trim().trim('`').trim()
            searchFrom = lineEnd
            if (trailing.isNotEmpty()) continue
            val body = text.substring(bodyStart, endIdx).replace(LINE_BREAK, " ").trim()
            val parts = splitOutsideLinks(body).map { it.trim() }.toMutableList()
            val replaces = if (parts.size >= 4 && FACT_ID.matches(parts.last())) parts.removeAt(parts.size - 1) else ""
            if (parts.size < 3) continue
            val page = parts.first()
            val source = parts.last()
            val fact = parts.subList(1, parts.size - 1).joinToString(" / ")
            if (page.isNotBlank() && fact.isNotBlank() && source.isNotBlank()) {
                out += Record(page, fact, source, replaces)
            }
        }
        return out
    }

    /** `|` 로 나누되 [[페이지|별칭]] 링크 안의 | 는 나누지 않음 */
    private fun splitOutsideLinks(text: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var depth = 0
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("[[", i) -> { depth++; cur.append("[["); i += 2; continue }
                text.startsWith("]]", i) && depth > 0 -> { depth--; cur.append("]]"); i += 2; continue }
                text[i] == '|' && depth == 0 -> { out += cur.toString(); cur.clear() }
                else -> cur.append(text[i])
            }
            i++
        }
        out += cur.toString()
        return out
    }

    /** 앱이 보낸 조회 결과 글인지. 한 번 조회한 턴에서 다시 조회하지 않게 하는 데 씀 */
    fun isResult(text: String): Boolean = text.startsWith(RESULT_TAG)

    fun followUp(query: String, found: String): String =
        "$RESULT_TAG: $query]\n${found.ifBlank { "관련 기록 없음" }}\n\n위 결과를 참고해 방금 요청에 이어서 답해라. 더 조회하지 마라."
}
