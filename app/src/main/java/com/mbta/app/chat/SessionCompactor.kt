package com.mbta.app.chat

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentRequest
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.MessageRole
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 컨텍스트 압축: 원문을 브리지에 저장 → AI 요약 → 새 대화로 이어감.
 * 세션 하나(수동 '압축')와 폴더 팀 전체(오케 종료 뒤 자동, '팀 압축' 버튼)에 같이 씀.
 * 압축 중에는 sendingMap 을 켜서 새 글은 대기열에 보관하고, 끝나면 [onFinished] 로 대기열을 이어 보냄.
 * 압축한 세션은 freshConversation 을 켜서 다음 전송이 웹 창·브리지의 예전 대화를 이어가지 않고 새로 시작하게 함.
 */
class SessionCompactor(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val connectionFor: (AgentSession) -> AiConnection?,
    private val workDirFor: (AgentSession) -> String,
    private val toast: (String, Boolean) -> Unit,
    private val onFinished: (String) -> Unit = {},
    /** 웹 창을 닫음 (키 = webSessionKey). 압축한 세션의 창과 요약용 임시 창에 씀 */
    private val releaseWeb: (String) -> Unit = {}
) {
    /** 세션 하나를 압축. quiet 이면 '대화 부족' 안내를 띄우지 않음 */
    fun compact(sessionId: String, quiet: Boolean = false): Job? {
        if (state.sendingMap[sessionId] == true) return null
        val sess = repo.sessions.find { it.id == sessionId } ?: return null
        val activeCount = sess.messages.count { !it.id.startsWith(IMPORTED_ID_PREFIX) }
        if (activeCount <= 3) {
            if (!quiet) toast("압축할 이전 대화가 부족합니다", false)
            return null
        }
        return launchCompaction(sessionId) { run(sess) }
    }

    /**
     * 폴더 팀(메인창 + 같은 폴더 하위 세션)을 압축. onlyLong 이면 압축 제안 기준(길이)을 넘은 세션만.
     * 동시에 2개까지만 요약을 돌려 브리지·웹 부담을 줄임. 압축을 시작한 세션 수를 돌려줌
     */
    fun compactFolder(mainSession: AgentSession, onlyLong: Boolean): Int {
        val key = mainSession.groupFolderKey()
        if (key.isBlank()) return 0
        val targets = repo.sessions.filter { s ->
            (s.id == mainSession.id || s.groupFolderKey() == key) &&
                state.sendingMap[s.id] != true &&
                (!onlyLong || ContextCompaction.shouldSuggest(s.messages) is CompactionReason.Length)
        }
        if (targets.isEmpty()) return 0
        val gate = Semaphore(2)
        targets.forEach { s ->
            // 표시는 바로 켜 두고(대기 중인 세션에 새 글이 오면 보관됨), 실제 요약은 2개씩
            launchCompaction(s.id) {
                gate.withPermit {
                    val latest = repo.sessions.find { it.id == s.id }
                    if (latest != null && latest.messages.count { !it.id.startsWith(IMPORTED_ID_PREFIX) } > 3) run(latest)
                }
            }
        }
        return targets.size
    }

    /**
     * 마지막 활동 이후 [idleMs] 이상 지난 유휴 세션들을 자동 압축 ([minTokens] > 0 이면 컨텍스트가 그 이상인 세션만. 크기는 [measured], 없으면 추정).
     * [waitingIds] 는 답은 끝났지만 백그라운드 작업이 남은 세션: 압축하면 그 결과를 받을 대화가 끊기므로 건너뜀.
     * 동시에 2개까지만 요약을 돌리며, 시작된 압축 Job 목록을 반환(호출측에서 완료 대기 후 서비스 종료 가능).
     */
    fun compactIdle(
        nowMs: Long,
        idleMs: Long,
        minTokens: Long = 0L,
        measured: Map<String, Long> = emptyMap(),
        waitingIds: Set<String> = emptySet()
    ): List<Job> {
        val busyIds = state.sendingMap.filterValues { it }.keys + waitingIds
        val targets = ContextCompaction.findIdleCompactTargets(repo.sessions, nowMs, idleMs, busyIds, minTokens, measured)
        if (targets.isEmpty()) return emptyList()
        val gate = Semaphore(2)
        return targets.map { s ->
            launchCompaction(s.id) {
                gate.withPermit {
                    val latest = repo.sessions.find { it.id == s.id }
                    if (latest != null && ContextCompaction.isIdleCompactCandidate(latest, emptySet(), minTokens, measured)) {
                        run(latest)
                    }
                }
            }
        }
    }

    /**
     * 압축을 세션의 실행 작업(activeJobs)으로 등록해 정지 버튼이 실제로 멈추게 함.
     * 정지·바로 보내기로 빠진 작업(activeJobs 에서 이미 내려감)은 끝날 때 전송 중 표시·대기열을 건드리지 않음 (그 사이 시작된 다른 전송을 '쉬는 중'으로 만들지 않도록)
     */
    private fun launchCompaction(sessionId: String, block: suspend () -> Unit): Job {
        val startedAt = System.currentTimeMillis()
        state.sendingMap[sessionId] = true
        state.compactingSince[sessionId] = startedAt
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val me = coroutineContext[Job]
            try {
                block()
            } finally {
                if (state.compactingSince[sessionId] == startedAt) state.compactingSince.remove(sessionId)
                if (state.activeJobs[sessionId] === me) {
                    state.activeJobs.remove(sessionId)
                    state.sendingMap[sessionId] = false
                    onFinished(sessionId)
                }
            }
        }
        state.activeJobs[sessionId] = job
        job.start()
        return job
    }

    private suspend fun run(sess: AgentSession) {
        val sessionId = sess.id
        // 압축은 말풍선을 지우므로 원문부터 저장. 저장하지 못하면 압축하지 않음
        val original = HandoffText.transcript(sess.messages.filter { it.role != MessageRole.SYSTEM })
        val backupPath = gateway.uploadBridgeFile(
            HandoffText.txtFilename(sess.title).replaceFirst("handoff_", "compact_"),
            original.toByteArray(Charsets.UTF_8)
        )
        if (backupPath.isNullOrBlank()) {
            toast("원문을 저장하지 못해 압축하지 않았습니다. Termux 브리지를 확인해 주세요", true)
            return
        }
        // Termux 연결은 보낸 글을 셸 명령으로 실행하므로 요약을 맡기지 않음 (대화 원문이 명령으로 실행되고 그 오류 출력이 요약이 됨). 없으면 로컬 압축
        val conn = connectionFor(sess)?.takeIf { it.kind != ConnectionKind.TERMUX_CLI }
        val aiText = if (conn != null) summarize(sess, conn) else null
        val latest = repo.sessions.find { it.id == sessionId } ?: return
        // 요약한 것은 시작할 때의 대화. 요약하는 사이 더해진 글은 모두 남김
        val applied = ContextCompaction.applySummaryTo(sess.messages, latest.messages, aiText)
        if (applied === latest.messages) return
        val compacted = ContextCompaction.withBackupPath(applied, backupPath)
        repo.update { list ->
            list.map { s ->
                if (s.id != sessionId) s
                else s.copy(messages = compacted, webConversationUrl = "", cliSessionId = "", freshConversation = true)
            }
        }
        // 이 세션의 웹 창은 앞 대화를 그대로 이어 쓰므로 닫음. 다음 전송은 새 대화로 시작하고 요약을 붙여 보냄 (ChatRunner)
        releaseWeb(webSessionKey(sess.connectionId.orEmpty(), sessionId))
        // 완료 팝업은 띄우지 않음(알림 줄이 닫히는 것으로 충분). 실패는 알려야 하므로 유지
        if (conn != null && aiText == null) toast("${sess.title}: AI 요약 실패 — 로컬 압축으로 대체했습니다", true)
    }

    /** AI 에 요약을 맡김. 실패하면 null (취소는 그대로 넘겨 압축을 적용하지 않음) */
    private suspend fun summarize(sess: AgentSession, conn: AiConnection): String? {
        val sessionId = sess.id
        // 세션의 모델·effort 는 세션의 AI 로 요약할 때만 맞춤 (다른 AI 면 그 AI 의 설정 그대로)
        val ownConn = conn.id == sess.connectionId
        val baseModel = sess.selectedModel.ifBlank { conn.model }
        val modelFinal = if (ownConn && baseModel.isNotBlank()) modelWithEffort(baseModel, sess.selectedEffort, availableModelsFor(conn)) else ""
        val effort = if (ownConn) sess.selectedEffort else ""
        val effectiveConn = if (modelFinal.isNotBlank()) conn.copy(model = modelFinal) else conn

        // 브리지 CLI 세션(Claude Code·Antigravity)이 살아있으면 기존 cliSessionId(--resume)로 요약해 1시간 프롬프트 캐시 재사용
        val reuseCliCache = ownConn &&
            effectiveConn.kind == ConnectionKind.REMOTE_CONTROL &&
            !sess.freshConversation &&
            sess.cliSessionId.isNotBlank()
        if (reuseCliCache) {
            val cachedReply = suspendRunCatching {
                gateway.ask(
                    AgentRequest(
                        connection = effectiveConn,
                        prompt = ContextCompaction.buildCachedSummarizePrompt(),
                        webKey = "",
                        conversationUrl = "",
                        webModel = modelFinal,
                        webEffort = effort,
                        history = emptyList(),
                        sessionId = sessionId,
                        cwd = workDirFor(sess),
                        cliSessionId = sess.cliSessionId,
                        effort = effort,
                        skipPermissions = true,
                        newConversation = false
                    ),
                    object : AgentListener {
                        override fun onNotice(message: String, long: Boolean) = toast(message, long)
                    }
                )
            }.getOrNull()
            val cachedText = cachedReply?.takeIf { it.error == null && it.text.isNotBlank() }?.text?.trim()
            if (!cachedText.isNullOrBlank()) return cachedText
        }

        val prompt = ContextCompaction.buildSummarizePrompt(sess.messages)
        val webKey = webSessionKey(effectiveConn.id, "compact_$sessionId")
        val reply = try {
            suspendRunCatching {
                gateway.ask(
                    AgentRequest(
                        connection = effectiveConn,
                        prompt = prompt,
                        webKey = webKey,
                        conversationUrl = "",
                        webModel = modelFinal,
                        webEffort = effort,
                        history = emptyList(),
                        sessionId = "compact_${sessionId}_${System.currentTimeMillis()}",
                        cwd = workDirFor(sess),
                        effort = effort,
                        skipPermissions = true
                    ),
                    object : AgentListener {
                        override fun onNotice(message: String, long: Boolean) = toast(message, long)
                    }
                )
            }.getOrNull()
        } finally {
            // 요약용 임시 창은 닫음. 남겨 두면 다음 압축이 이 요약 대화를 이어 써서 요약이 섞임
            if (conn.usesHiddenWebBridge()) releaseWeb(webKey)
        }
        return reply?.takeIf { it.error == null && it.text.isNotBlank() }?.text?.trim()
    }
}
