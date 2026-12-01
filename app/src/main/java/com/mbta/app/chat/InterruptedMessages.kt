package com.mbta.app.chat

import com.mbta.app.model.AgentSession
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole

/** 중지하거나 앱이 다시 시작돼 끝나지 못한 작업의 진행 표시를 정리 */
object InterruptedMessages {
    const val CANCELLED = "⛔ 작업이 취소되었습니다."
    const val RESTARTED = "⚠️ 앱이 다시 시작되어 작업이 중단되었습니다."
    /** 앱은 다시 켜졌지만 웹·CLI 에서는 답이 이어졌을 수 있어, 다시 읽기 전의 상태 */
    const val CHECKING = "⏳ 이전 답 확인 중"

    /** 앱이 만드는 진행 문구의 시작 (AI 답에 우연히 들어간 ⏳ 는 건드리지 않도록 구체적으로) */
    private val progressStarts = listOf("⏳ 메인", "⏳ 서브", "⏳ 지침", "⏳ 작업", "Orch ·", "응답 대기 중...")

    /** 진행 문구(항상 글의 끝부분)를 안내 문구로 바꿈. 진행 문구가 없으면 null */
    fun close(content: String, notice: String): String? {
        val paragraphs = content.split("\n\n")
        val first = paragraphs.indexOfFirst { p -> progressStarts.any { p.trimStart().startsWith(it) } }
        if (first < 0) return null
        return (paragraphs.take(first) + notice).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** 원본을 다시 읽었는데도 답이 채워지지 않은 '확인 중' 을 중단으로 확정. 바꿀 것이 없으면 같은 객체 */
    fun confirm(session: AgentSession): AgentSession {
        if (session.messages.none { isChecking(it) }) return session
        return session.copy(messages = session.messages.map {
            if (isChecking(it)) it.copy(content = it.content.removeSuffix(CHECKING) + RESTARTED, isError = true) else it
        })
    }

    fun isChecking(message: ChatMessage) = message.role == MessageRole.ASSISTANT && message.content.endsWith(CHECKING)

    /** 마지막 사용자 메시지 뒤의 진행 중 답변과 실행 중 서브를 중단 상태로 바꿈. 바꿀 것이 없으면 같은 객체 */
    fun interrupt(session: AgentSession, notice: String, runNote: String): AgentSession {
        val lastUser = session.messages.indexOfLast { it.role == MessageRole.USER }
        var changed = false
        // 원본을 다시 읽을 수 있는 대화는 읽기 전에 실패로 단정하지 않음 (오케스트레이션은 다시 읽어 맞추지 않음)
        val rereadable = notice == RESTARTED && !session.isOrchestration &&
            (session.webConversationUrl.isNotBlank() || session.cliSessionId.isNotBlank())
        val messages = session.messages.mapIndexed { i, m ->
            val closed = if (i > lastUser && m.role == MessageRole.ASSISTANT) close(m.content, if (rereadable) CHECKING else notice) else null
            when {
                closed != null -> {
                    changed = true
                    m.copy(content = closed, isError = !rereadable)
                }
                m.role == MessageRole.SYSTEM && m.content.startsWith(HandoffText.PROGRESS_PREFIX) -> {
                    changed = true
                    m.copy(content = "$notice (인수인계 요약 중단 — 기존 대화는 그대로입니다)")
                }
                else -> m
            }
        }
        val runs = session.subagentRuns.map { r ->
            if (r.status != "running") r else {
                changed = true
                r.copy(status = "cancelled", output = runNote, finishedAt = System.currentTimeMillis())
            }
        }
        return if (changed) session.copy(messages = messages, subagentRuns = runs) else session
    }
}
