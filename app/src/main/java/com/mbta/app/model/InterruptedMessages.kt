package com.mbta.app.model

/** 인수인계 요약 중 표시의 시작. 중단 처리(model)와 화면·전송(chat)이 함께 씀 */
const val HANDOFF_PROGRESS_PREFIX = "⏳ 인수인계 요약 중"

/** 중지하거나 앱이 다시 시작돼 끝나지 못한 작업의 진행 표시를 정리 */
object InterruptedMessages {
    const val CANCELLED = "⛔ 작업이 취소되었습니다."
    /** 대기열 글을 바로 보내려고 실행 중이던 작업을 끊은 경우. 사용자가 중지를 누른 것이 아니므로 취소와 구분 */
    const val REPLACED = "↪️ 새 메시지로 대체되었습니다."
    const val RESTARTED = "⚠️ 앱이 다시 시작되어 작업이 중단되었습니다."
    /** CLI 가 죽어 답이 끊긴 오류 글의 시작. 뒤에 쓰던 답과 마지막 작업이 그대로 붙으므로 낱말로 원인을 가리지 말 것 */
    const val CLI_DIED = "⚠️ CLI 가 답을 끝내기 전에 종료되었습니다"
    /** 사용자가 멈췄거나 앱 사정으로 답이 끝나지 못한 것을 뜻하는 안내 문구 (재전송·이어받기 판정이 같이 씀) */
    val stoppedNotices: List<String> = listOf(CANCELLED, REPLACED, RESTARTED)
    /** 앱이 다시 켜져도 웹·CLI 의 작업은 계속되므로 중단으로 보지 않고, 답이 읽힐 때까지 두는 상태 */
    const val CHECKING = "⏳ 답 이어받는 중"

    /** 앱이 만드는 진행 문구의 시작 (AI 답에 우연히 들어간 ⏳ 는 건드리지 않도록 구체적으로) */
    private val progressStarts = listOf("⏳ 메인", "⏳ 서브", "⏳ 지침", "⏳ 작업", "⏳ 폴더", "⏳ 1초", "⏳ 배분", "⏳ 새 서브", "⏳ 팀원", "🔄 팀", "Orch ·", "응답 대기 중...")

    /** 진행 문구(항상 글의 끝부분)를 안내 문구로 바꿈. 진행 문구가 없으면 null */
    fun close(content: String, notice: String): String? {
        val paragraphs = content.split("\n\n")
        val first = paragraphs.indexOfFirst { p -> progressStarts.any { p.trimStart().startsWith(it) } }
        if (first < 0) return null
        return (paragraphs.take(first) + notice).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    fun isChecking(message: ChatMessage) = message.role == MessageRole.ASSISTANT && message.content.endsWith(CHECKING)

    /**
     * 토큰 수는 답을 다 받았을 때만 적힘. 끝난 답에도 '⏳ 작업 진행 로그' 가 붙으므로
     * 글 모양만으로는 진행 중인지 가를 수 없음
     */
    private fun answered(message: ChatMessage) = message.inputTokens > 0 || message.outputTokens > 0

    /** 끝난 답에 잘못 붙였던 재시작 안내를 지움. 바꿀 것이 없으면 같은 객체 */
    fun unflag(session: AgentSession): AgentSession {
        val messages = session.messages.map { m ->
            if (m.role == MessageRole.ASSISTANT && answered(m) && m.content.endsWith(RESTARTED)) {
                m.copy(content = m.content.removeSuffix(RESTARTED).trimEnd(), isError = false)
            } else m
        }
        return if (messages != session.messages) session.copy(messages = messages) else session
    }

    /** 마지막 사용자 메시지 뒤의 진행 중 답변을 중단 상태로 바꿈. 바꿀 것이 없으면 같은 객체 */
    fun interrupt(session: AgentSession, notice: String, runNote: String = ""): AgentSession {
        val lastUser = session.messages.indexOfLast { it.role == MessageRole.USER }
        var changed = false
        // API 대화는 앱이 돌리던 것이라 실제로 중단됨.
        // 요청 ID 가 남은 브리지 작업은 대화 ID 가 아직 없어도(첫 전송) 그 ID 로 다시 붙어 답을 받으므로 이어받는 중으로 둠
        val rereadable = notice == RESTARTED && !session.isFolderMain &&
            (session.webConversationUrl.isNotBlank() || session.cliSessionId.isNotBlank() || session.pendingRequestId.isNotBlank())
        val messages = session.messages.mapIndexed { i, m ->
            val closed = if (i > lastUser && m.role == MessageRole.ASSISTANT && !answered(m)) close(m.content, if (rereadable) CHECKING else notice) else null
            when {
                closed != null -> {
                    changed = true
                    m.copy(content = closed, isError = !rereadable && notice != CANCELLED && notice != REPLACED)
                }
                m.role == MessageRole.SYSTEM && m.content.startsWith(HANDOFF_PROGRESS_PREFIX) -> {
                    changed = true
                    m.copy(content = "$notice (인수인계 요약 중단 — 기존 대화는 그대로입니다)")
                }
                else -> m
            }
        }
        return if (changed) session.copy(messages = messages) else session
    }
}
