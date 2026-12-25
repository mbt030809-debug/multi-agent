package com.mbta.app.chat

import com.mbta.app.model.WebMedia
import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.MessageRole

sealed class CompactionReason {
    data class Length(val totalChars: Int) : CompactionReason()
    data object FeatureDone : CompactionReason()
}

/**
 * 컨텍스트 압축(Compaction) 제안 판정 및 로컬 요약 생성.
 * 순수 Kotlin 함수로 구성해 단위 테스트가 가능하도록 유지한다.
 */
object ContextCompaction {
    const val CHAR_THRESHOLD = 24_000
    const val MIN_MESSAGES_FOR_DONE = 6
    const val COMPACT_ID_PREFIX = "cmp_"

    private val DONE_PATTERNS = listOf(
        "구현을 완료",
        "구현을 마쳤",
        "구현 완료",
        "적용을 완료",
        "작업이 완료",
        "작업을 마쳤",
        "수정 완료",
        "테스트 통과",
        "모두 통과",
        "빌드 성공",
        "커밋 완료"
    )

    /**
     * 현재 세션 메시지가 컨텍스트 압축을 제안할 기준에 도달했는지 판정한다.
     * - 비복사본(실제 대화) 총 글자 수가 [CHAR_THRESHOLD] 이상이거나
     * - 최소 [MIN_MESSAGES_FOR_DONE]개 이상 쌓인 상태에서 마지막 AI 응답이 기능 구현 완료 패턴을 포함할 때 제안한다.
     */
    fun shouldSuggest(messages: List<ChatMessage>): CompactionReason? {
        val active = messages.filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
        if (active.size < 4) return null
        val last = active.lastOrNull() ?: return null
        // 이미 방금 압축한 직후라면 다시 제안하지 않음 (압축 요약 메시지는 맨 앞에 위치하고 최근 2개를 유지)
        val lastCompactIdx = active.indexOfLast { it.id.startsWith(COMPACT_ID_PREFIX) }
        if (lastCompactIdx >= 0 && active.size - 1 - lastCompactIdx < 4) return null

        val totalChars = active.sumOf { it.content.length }
        if (totalChars >= CHAR_THRESHOLD) {
            return CompactionReason.Length(totalChars)
        }
        if (active.size >= MIN_MESSAGES_FOR_DONE && last.role == MessageRole.ASSISTANT) {
            val tail = last.content.takeLast(1200)
            if (DONE_PATTERNS.any { tail.contains(it) }) {
                return CompactionReason.FeatureDone
            }
        }
        return null
    }

    /**
     * 이미 앞 대화를 기억하고 있는 기존 CLI 세션(--resume)에 보내는 짧은 요약 프롬프트.
     * 전체 대화 원문을 다시 넣지 않아 Anthropic 1시간 프롬프트 캐시(cache_read)를 그대로 재사용한다.
     */
    fun buildCachedSummarizePrompt(): String = """
지금까지 이 세션에서 진행한 대화를 다음 턴에서도 맥락 손실 없이 이어갈 수 있도록 핵심만 간결하게 요약해 주세요.
도구 실행·파일 수정·명령 실행은 하지 말고, 아래 4개 항목만 한국어 마크다운으로 정리하세요.

1. **목표 및 현재 상태**
2. **변경된 파일·코드 핵심**
3. **확정된 결정 사항·규칙**
4. **남은 작업 / 미검증 항목**
    """.trimIndent()

    private val pastedMark = Regex("""</?pasted_content[^>]*>""")

    /** CLI 기록의 글이 [buildCachedSummarizePrompt] 로 보낸 요청인지. 앞뒤에 CLI 의 붙여넣기 표시가 붙을 수 있음. 이 요청을 인용한 글은 아님 */
    fun isCachedSummarizePrompt(content: String): Boolean {
        fun plain(text: String) = text.filterNot { it.isWhitespace() }
        return plain(content.replace(pastedMark, "")) == plain(buildCachedSummarizePrompt())
    }

    /** K 토큰 설정값을 토큰 수로 변환 (0 이하이면 0 = 크기 제한 없음) */
    fun minTokensFromK(minTokensK: Int): Long = minTokensK.coerceAtLeast(0).toLong() * 1_000L

    /** 세션 상단 배지(`대화 XXK`)와 동일한 공식으로 활성 대화 컨텍스트 토큰 추정치를 계산 */
    fun estimateTokens(messages: List<ChatMessage>): Long =
        messages.asSequence()
            .filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
            .sumOf { (it.content.length / 3L).coerceAtLeast(0L) }

    /**
     * 유휴 자동 컴팩트 대상 후보인지 판정 (시간 조건 제외). [minTokens] > 0 이면 컨텍스트가 그 이상일 때만 대상.
     * 크기는 [measured](세션 ID → CLI 가 실제로 쓴 토큰)를 쓰고, 없을 때만 화면의 글자 수로 추정함.
     * 화면의 글에는 AI 가 읽은 파일·명령 결과가 없어 CLI 세션에서는 추정이 실제보다 훨씬 작음
     */
    fun isIdleCompactCandidate(
        sess: AgentSession,
        busyIds: Set<String>,
        minTokens: Long = 0L,
        measured: Map<String, Long> = emptyMap()
    ): Boolean {
        if (sess.archived || sess.id in busyIds || sess.pendingRequestId.isNotBlank()) return false
        val active = sess.messages.filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
        if (active.size <= 3) return false
        val lastCompactIdx = active.indexOfLast { it.id.startsWith(COMPACT_ID_PREFIX) }
        if (lastCompactIdx >= 0 && active.size - 1 - lastCompactIdx < 4) return false
        if (minTokens > 0L && (measured[sess.id] ?: estimateTokens(active)) < minTokens) return false
        return sess.lastActivityTimestamp() > 0L
    }

    /** 마지막 활동 이후 [idleMs] 이상 지난 유휴 컴팩트 대상 세션 목록 */
    fun findIdleCompactTargets(
        sessions: List<AgentSession>,
        nowMs: Long,
        idleMs: Long,
        busyIds: Set<String>,
        minTokens: Long = 0L,
        measured: Map<String, Long> = emptyMap()
    ): List<AgentSession> {
        if (idleMs <= 0L) return emptyList()
        return sessions.filter { sess ->
            isIdleCompactCandidate(sess, busyIds, minTokens, measured) && (nowMs - sess.lastActivityTimestamp()) >= idleMs
        }
    }

    /** 다음 유휴 자동 컴팩트가 실행돼야 할 가장 빠른 시각(epoch ms). 후보가 없으면 null */
    fun nextIdleCompactAtMs(
        sessions: List<AgentSession>,
        nowMs: Long,
        idleMs: Long,
        busyIds: Set<String>,
        minTokens: Long = 0L,
        measured: Map<String, Long> = emptyMap()
    ): Long? {
        if (idleMs <= 0L) return null
        return sessions
            .filter { isIdleCompactCandidate(it, busyIds, minTokens, measured) }
            .minOfOrNull { sess -> (sess.lastActivityTimestamp() + idleMs).coerceAtLeast(nowMs) }
    }

    /**
     * AI 모델에게 전달할 의미 기반 컨텍스트 압축(Semantic Compaction) 요약 프롬프트를 만든다.
     */
    fun buildSummarizePrompt(messages: List<ChatMessage>, maxInputChars: Int = 18_000): String {
        val active = messages.filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
        val older = if (active.size > 2) active.dropLast(2) else active
        val transcript = buildString {
            for (m in older) {
                val tag = if (m.role == MessageRole.USER) "User" else (m.agentName.ifBlank { "Assistant" })
                val chunk = "[$tag]: ${WebMedia.forPrompt(m.content.trim())}\n\n"
                if (length + chunk.length > maxInputChars) {
                    append("...(이하 생략)\n")
                    break
                }
                append(chunk)
            }
        }
        return """
아래 대화를 다음 턴에서도 맥락 손실 없이 이어갈 수 있도록 핵심만 간결하게 요약해 주세요.
불필요한 인사·반복·오타는 제외하고 아래 4개 항목만 한국어 마크다운으로 정리하세요.

1. **목표 및 현재 상태**
2. **변경된 파일·코드 핵심**
3. **확정된 결정 사항·규칙**
4. **남은 작업 / 미검증 항목**

---
$transcript
        """.trimIndent()
    }

    /**
     * AI가 생성한 요약문으로 이전 대화를 압축(요약 1건 + 최근 2건)한다.
     * 요약문이 비어 있으면 로컬 문자열 압축([compactMessages])으로 폴백한다.
     */
    fun applySummary(messages: List<ChatMessage>, aiSummary: String?): List<ChatMessage> {
        val cleaned = aiSummary?.trim().orEmpty()
        if (cleaned.isBlank()) return compactMessages(messages)
        val active = messages.filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
        if (active.size <= 3) return messages
        val olderCount = active.size - 2
        val recent = active.takeLast(2)
        val summaryMsg = ChatMessage(
            id = "${COMPACT_ID_PREFIX}${System.currentTimeMillis()}",
            role = MessageRole.ASSISTANT,
            content = "[컨텍스트 압축 요약 (AI) — 이전 메시지 ${olderCount}건 정리]\n\n$cleaned",
            agentName = "컨텍스트 압축"
        )
        return listOf(summaryMsg) + recent
    }

    /**
     * [snapshot](요약을 시작할 때의 대화)으로 만든 압축을 지금 대화 [latest] 에 적용한다.
     * 요약에 들어간 글만 빼고, 요약하는 사이 더해진 글은 모두 남긴다 (예전에는 '지금 목록의 마지막 2건'만 남겨 그 사이 글이 사라졌음).
     * 압축할 것이 없으면 [latest] 를 그대로 돌려준다.
     */
    fun applySummaryTo(snapshot: List<ChatMessage>, latest: List<ChatMessage>, aiSummary: String?): List<ChatMessage> {
        val compacted = applySummary(snapshot, aiSummary)
        if (compacted === snapshot) return latest
        val kept = compacted.drop(1).map { it.id }.toSet()
        val summarized = snapshot.filter { !it.id.startsWith(IMPORTED_ID_PREFIX) && it.id !in kept }.map { it.id }.toSet()
        return listOf(compacted.first()) + latest.filterNot { it.id in summarized || it.id.startsWith(IMPORTED_ID_PREFIX) }
    }

    /**
     * 압축 뒤 새 대화로 시작하는 웹·브리지 전송 앞에 붙이는 앞 대화(마지막 압축 요약과 그 뒤 글).
     * 웹·브리지는 history 를 읽지 않으므로 이것이 없으면 압축 전 맥락을 모두 잃는다. 압축 요약이 없으면 빈 글
     */
    fun carryBlock(messages: List<ChatMessage>): String {
        val from = messages.indexOfLast { it.id.startsWith(COMPACT_ID_PREFIX) }
        if (from < 0) return ""
        val text = HandoffText.transcript(
            messages.drop(from).filter { it.role != MessageRole.SYSTEM && !it.id.startsWith(IMPORTED_ID_PREFIX) }
        )
        if (text.isBlank()) return ""
        return "[이전 대화 요약 — 앞 대화를 압축한 것입니다. 아래를 참고해 이어서 마지막 요청에 답하세요]\n$text\n\n[이번 요청]\n"
    }

    /** 압축 요약 말풍선 끝에 압축 전 원문 파일 경로를 남긴다. */
    fun withBackupPath(compacted: List<ChatMessage>, path: String): List<ChatMessage> =
        compacted.mapIndexed { i, m ->
            if (i == 0 && m.id.startsWith(COMPACT_ID_PREFIX)) {
                m.copy(content = "${m.content}\n\n압축 전 대화 원문 (필요할 때만 읽기): $path")
            } else m
        }

    /**
     * 이전 대화를 압축 요약 메시지 1건 + 최근 2건으로 줄여 돌려준다 (로컬 폴백용).
     */
    fun compactMessages(messages: List<ChatMessage>, maxSummaryChars: Int = 3200): List<ChatMessage> {
        val active = messages.filterNot { it.id.startsWith(IMPORTED_ID_PREFIX) }
        if (active.size <= 3) return messages

        val older = active.dropLast(2)
        val recent = active.takeLast(2)
        val sb = StringBuilder()
        sb.append("[컨텍스트 압축 요약 — 이전 메시지 ${older.size}건 정리]\n")
        for (m in older) {
            val tag = if (m.role == MessageRole.USER) "사용자" else (m.agentName.ifBlank { "AI" })
            val body = m.content.replace(Regex("\\s+"), " ").trim()
            val snippet = if (body.length > 260) body.take(260) + "…" else body
            val line = "- [$tag] $snippet\n"
            if (sb.length + line.length > maxSummaryChars) {
                sb.append("…(이하 이전 대화 생략)\n")
                break
            }
            sb.append(line)
        }
        val summaryMsg = ChatMessage(
            id = "${COMPACT_ID_PREFIX}${System.currentTimeMillis()}",
            role = MessageRole.ASSISTANT,
            content = sb.toString().trim(),
            agentName = "컨텍스트 압축"
        )
        return listOf(summaryMsg) + recent
    }
}
