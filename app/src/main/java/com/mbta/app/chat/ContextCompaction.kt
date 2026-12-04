package com.mbta.app.chat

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
        // 이미 방금 압축한 직후라면 다시 제안하지 않음
        if (last.id.startsWith(COMPACT_ID_PREFIX)) return null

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
     * 이전 대화를 압축 요약 메시지 1건 + 최근 2건으로 줄여 돌려준다.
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
