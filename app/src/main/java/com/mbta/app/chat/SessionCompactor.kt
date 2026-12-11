package com.mbta.app.chat

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentRequest
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.IMPORTED_ID_PREFIX
import com.mbta.app.model.MessageRole
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.modelWithEffort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 컨텍스트 압축: 원문을 브리지에 저장 → AI 요약 → 새 대화로 이어감.
 * 세션 하나(수동 '압축')와 폴더 팀 전체(오케 종료 뒤 자동, '팀 압축' 버튼)에 같이 씀.
 * 압축 중에는 sendingMap 을 켜서 새 글은 대기열에 보관하고, 끝나면 [onFinished] 로 대기열을 이어 보냄.
 */
class SessionCompactor(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val connectionFor: (AgentSession) -> AiConnection?,
    private val workDirFor: (AgentSession) -> String,
    private val toast: (String, Boolean) -> Unit,
    private val onFinished: (String) -> Unit = {}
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
        state.sendingMap[sessionId] = true
        state.compactingSince[sessionId] = System.currentTimeMillis()
        return scope.launch {
            try {
                run(sess)
            } finally {
                state.sendingMap[sessionId] = false
                state.compactingSince.remove(sessionId)
                onFinished(sessionId)
            }
        }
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
            state.sendingMap[s.id] = true
            state.compactingSince[s.id] = System.currentTimeMillis()
            scope.launch {
                try {
                    gate.withPermit {
                        val latest = repo.sessions.find { it.id == s.id }
                        if (latest != null && latest.messages.count { !it.id.startsWith(IMPORTED_ID_PREFIX) } > 3) run(latest)
                    }
                } finally {
                    state.sendingMap[s.id] = false
                    state.compactingSince.remove(s.id)
                    onFinished(s.id)
                }
            }
        }
        return targets.size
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
        val conn = connectionFor(sess)
        if (conn == null) {
            val local = ContextCompaction.withBackupPath(ContextCompaction.compactMessages(sess.messages), backupPath)
            repo.update { list ->
                list.map { s -> if (s.id != sessionId) s else s.copy(messages = local, webConversationUrl = "", cliSessionId = "") }
            }
            return
        }
        val prompt = ContextCompaction.buildSummarizePrompt(sess.messages)
        val modelFinal = modelWithEffort(sess.selectedModel, sess.selectedEffort, availableModelsFor(conn))
        val effectiveConn = if (modelFinal.isNotBlank()) conn.copy(model = modelFinal) else conn
        val reply = runCatching {
            gateway.ask(
                AgentRequest(
                    connection = effectiveConn,
                    prompt = prompt,
                    webKey = "${effectiveConn.id}#compact_$sessionId",
                    conversationUrl = "",
                    webModel = modelFinal,
                    webEffort = sess.selectedEffort,
                    history = emptyList(),
                    sessionId = "compact_${sessionId}_${System.currentTimeMillis()}",
                    cwd = workDirFor(sess),
                    effort = sess.selectedEffort,
                    skipPermissions = true
                ),
                object : AgentListener {
                    override fun onNotice(message: String, long: Boolean) = toast(message, long)
                }
            )
        }.getOrNull()
        val aiText = if (reply != null && reply.error == null && reply.text.isNotBlank()) reply.text.trim() else null
        val latest = repo.sessions.find { it.id == sessionId } ?: sess
        val compacted = ContextCompaction.withBackupPath(ContextCompaction.applySummary(latest.messages, aiText), backupPath)
        repo.update { list ->
            list.map { s ->
                if (s.id != sessionId) s else s.copy(messages = compacted, webConversationUrl = "", cliSessionId = "")
            }
        }
        // 완료 팝업은 띄우지 않음(알림 줄이 닫히는 것으로 충분). 실패는 알려야 하므로 유지
        if (aiText == null) toast("${sess.title}: AI 요약 실패 — 로컬 압축으로 대체했습니다", true)
    }
}
