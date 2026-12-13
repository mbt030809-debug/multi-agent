package com.mbta.app.model

/** 인수인계 요약 중 표시의 시작. 중단 처리(model)와 화면·전송(chat)이 함께 씀 */
const val HANDOFF_PROGRESS_PREFIX = "⏳ 인수인계 요약 중"

/** 중지하거나 앱이 다시 시작돼 끝나지 못한 작업의 진행 표시를 정리 */
object InterruptedMessages {
    const val CANCELLED = "⛔ 작업이 취소되었습니다."
    /** 대기열 글을 바로 보내려고 실행 중이던 작업을 끊은 경우. 사용자가 중지를 누른 것이 아니므로 취소와 구분 */
    const val REPLACED = "↪️ 새 메시지로 대체되었습니다."
    const val RESTARTED = "⚠️ 앱이 다시 시작되어 작업이 중단되었습니다."
    /** 사용자가 멈췄거나 앱 사정으로 답이 끝나지 못한 것을 뜻하는 안내 문구 (재전송·이어받기 판정이 같이 씀) */
    val stoppedNotices: List<String> = listOf(CANCELLED, REPLACED, RESTARTED)
    fun isStoppedNotice(text: String): Boolean = stoppedNotices.any { text.contains(it) }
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

    private val folderPlan = Regex("<<FOLDER_PLAN>>[\\s\\S]*?<</FOLDER_PLAN>>")
    private val unfinishedPlan = Regex("\"state\":\"(countdown|running)\"")
    private val unfinishedItem = Regex("\"status\":\"(pending|running)\"")

    /** 폴더 배분 카드와 진행 문구를 중단 상태로 바꿈. 바꿀 것이 없으면 null */
    fun closeFolder(content: String, notice: String): String? {
        var stopped = false
        val cards = folderPlan.replace(content) { m ->
            if (!unfinishedPlan.containsMatchIn(m.value)) m.value else {
                stopped = true
                m.value.replace(unfinishedPlan, "\"state\":\"cancelled\"").replace(unfinishedItem, "\"status\":\"cancelled\"")
            }
        }
        val closed = close(cards, notice)
        return closed ?: if (stopped) "$cards\n\n$notice" else null
    }

    /**
     * 앱을 다시 켤 때 이어받는 서브(답 이어받는 중)는 브리지·웹에서 아직 돌고 있을 수 있으므로,
     * 메인 흐름도의 그 서브 '진행' 기록을 중단으로 바꾸지 않고 그대로 둠 (끝나면 [FolderOrchestrator.reconcileRunning] 이 결과로 맞춤)
     */
    fun keepRereadableRunning(original: List<AgentSession>, interrupted: List<AgentSession>): List<AgentSession> {
        val rereading = interrupted.filter { s -> s.messages.lastOrNull()?.let { isChecking(it) } == true }.map { it.id }.toSet()
        if (rereading.isEmpty()) return interrupted
        val before = original.associateBy { it.id }
        return interrupted.map { s ->
            val oldChart = before[s.id]?.flowChart
            val chart = s.flowChart
            if (oldChart == null || chart == null) s else {
                val fixed = chart.copy(steps = chart.steps.map { st ->
                    val oldStep = oldChart.step(st.id)
                    st.copy(tasks = st.tasks.map { t ->
                        val was = oldStep?.tasks?.find { it.sessionId == t.sessionId && it.runId == t.runId }
                        if (t.status == FLOW_STOPPED && was?.status == FLOW_RUNNING && t.sessionId in rereading) t.copy(status = FLOW_RUNNING) else t
                    })
                })
                if (fixed == chart) s else s.copy(flowChart = fixed)
            }
        }
    }

    fun isChecking(message: ChatMessage) = message.role == MessageRole.ASSISTANT && message.content.endsWith(CHECKING)

    /** 마지막 사용자 메시지 뒤의 진행 중 답변과 실행 중 서브를 중단 상태로 바꿈. 바꿀 것이 없으면 같은 객체 */
    fun interrupt(session: AgentSession, notice: String, runNote: String): AgentSession {
        val lastUser = session.messages.indexOfLast { it.role == MessageRole.USER }
        var changed = false
        // 오케스트레이션과 API 대화는 앱이 돌리던 것이라 실제로 중단됨.
        // 요청 ID 가 남은 브리지 작업은 대화 ID 가 아직 없어도(첫 전송) 그 ID 로 다시 붙어 답을 받으므로 이어받는 중으로 둠
        val rereadable = notice == RESTARTED && !session.isOrchestration && !session.isFolderMain &&
            (session.webConversationUrl.isNotBlank() || session.cliSessionId.isNotBlank() || session.pendingRequestId.isNotBlank())
        val messages = session.messages.mapIndexed { i, m ->
            val closed = if (i > lastUser && m.role == MessageRole.ASSISTANT) closeFolder(m.content, if (rereadable) CHECKING else notice) else null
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
        val runs = session.subagentRuns.map { r ->
            if (r.status != "running") r else {
                changed = true
                r.copy(status = "cancelled", output = runNote, finishedAt = System.currentTimeMillis())
            }
        }
        val chart = session.flowChart?.stopRunning()
        if (chart !== session.flowChart) changed = true
        return if (changed) session.copy(messages = messages, subagentRuns = runs, flowChart = chart) else session
    }
}
