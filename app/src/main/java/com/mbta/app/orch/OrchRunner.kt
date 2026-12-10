package com.mbta.app.orch

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.internalErrorText
import com.mbta.app.chat.WikiLookup
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.model.SubAgentConfig
import com.mbta.app.model.SubagentRun
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.UUID

/** 서브에이전트용 Git 워크트리 생성 결과 */
data class OrchWorktree(
    val worktreePath: String,
    val branch: String,
    val baseCwd: String
)

/** 오케스트레이션 러너가 화면 값·기기 기능·브리지 워크트리를 쓰는 통로 */
interface OrchEnv {
    fun connectionList(): List<AiConnection>
    fun enabledConnections(): List<AiConnection>
    fun projectFor(session: AgentSession): Project
    fun projectContextOn(): Boolean
    fun wikiRagOn(): Boolean
    fun currentActiveSessionId(): String
    fun toast(message: String, long: Boolean)
    fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>)
    fun recordReplyUsage(conn: AiConnection, reply: AgentReply)
    fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String)
    suspend fun createWorktree(baseDir: String, name: String): OrchWorktree? = null
    suspend fun mergeWorktree(baseDir: String, wtPath: String, branch: String): Pair<Boolean, String> = false to "미지원"
    suspend fun removeWorktree(baseDir: String, wtPath: String, branch: String): Pair<Boolean, String> = false to "미지원"
    suspend fun fetchGlobalRules(): String = ""
    /** 폴더 오케가 새로 만들 서브들의 AI·모델을 사용자에게 고르게 함(순서대로). 기본은 메인 연결·모델 */
    suspend fun pickNewWorkerModels(
        mainSessionId: String, specs: List<NewWorkerSpec>, mainConn: AiConnection, mainModel: String
    ): List<Pair<AiConnection, String>> = specs.map { mainConn to mainModel }
}

/**
 * 오케스트레이션(지휘 메인 + 서브에이전트 실행·중지·재시도·워크트리 관리).
 * 화면이 다시 그려질 때마다 새로 만들어지므로 실행 중 상태는 ChatRunState 에 둔다.
 */
class OrchRunner(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val env: OrchEnv,
    private val subTimeoutMs: Long = 20 * 60_000L,
    private val subRetries: Int = 1,
    private val totalBudgetMs: Long = 90 * 60_000L
) {
    fun subWebKey(sessionId: String, cfg: SubAgentConfig): String =
        webSessionKey(cfg.connectionId, "$sessionId~${cfg.uid}")

    private fun updateSubagentRun(sessionId: String, runId: String, transform: (SubagentRun) -> SubagentRun) {
        repo.update { list ->
            list.map { s ->
                if (s.id == sessionId) {
                    s.copy(subagentRuns = s.subagentRuns.map { r -> if (r.id == runId) transform(r) else r })
                } else s
            }
        }
    }

    private fun updateSubConfig(sessionId: String, uid: String, transform: (SubAgentConfig) -> SubAgentConfig) {
        repo.update { list ->
            list.map { s ->
                if (s.id == sessionId) s.copy(subAgents = s.subAgents.map { c -> if (c.uid == uid) transform(c) else c }) else s
            }
        }
    }

    /** 서브의 이어지는 대화에 작업 하나를 보냄 */
    suspend fun runSingleSubagent(
        session: AgentSession,
        subId: String,
        effectiveDir: String,
        run: SubagentRun
    ): SubagentRun {
        fun finish(status: String, output: String): SubagentRun {
            val finished = run.copy(status = status, output = output, finishedAt = System.currentTimeMillis())
            updateSubagentRun(session.id, run.id) { finished }
            return finished
        }
        return try {
            val latest = repo.sessions.find { it.id == session.id } ?: session
            val cfg = latest.subAgents.find { it.id == subId } ?: return finish("error", "서브 설정을 찾을 수 없습니다: $subId")
            val subConn = env.enabledConnections().find { it.id == cfg.connectionId }
                ?: return finish("error", "서브 $subId 의 AI 연결이 없거나 꺼져 있습니다. 서브 설정을 확인해 주세요.")
            // effort가 모델 이름 변형으로 표현되는 연결(Antigravity 등)은 effort를 모델에 반영
            val modelFinal = modelWithEffort(cfg.model, cfg.effort, availableModelsFor(subConn))
            val effectiveSubConn = if (modelFinal.isNotBlank()) subConn.copy(model = modelFinal) else subConn
            // 오케스트레이션 CLI 서브에이전트만 Git 워크트리로 자동 격리 (순수 API 연결 제외)
            val isLocalCliSub = effectiveSubConn.kind == ConnectionKind.REMOTE_CONTROL ||
                effectiveSubConn.kind == ConnectionKind.TERMUX_CLI
            var subCwd = effectiveDir
            var subWtPath = cfg.worktreePath
            var subWtBranch = cfg.worktreeBranch
            var subWtBase = cfg.worktreeBaseDir.ifBlank { effectiveDir }
            if (isLocalCliSub && effectiveDir.isNotBlank()) {
                if (subWtPath.isBlank()) {
                    val created = env.createWorktree(effectiveDir, "${session.id.take(6)}-${cfg.id}")
                    if (created != null) {
                        subWtPath = created.worktreePath
                        subWtBranch = created.branch
                        subWtBase = created.baseCwd.ifBlank { effectiveDir }
                        updateSubConfig(session.id, cfg.uid) { c ->
                            c.copy(worktreePath = subWtPath, worktreeBranch = subWtBranch, worktreeBaseDir = subWtBase)
                        }
                    }
                }
                if (subWtPath.isNotBlank()) {
                    subCwd = subWtPath
                    updateSubagentRun(session.id, run.id) {
                        it.copy(worktreePath = subWtPath, worktreeBranch = subWtBranch, worktreeBaseDir = subWtBase)
                    }
                }
            }
            val isSubApi = !effectiveSubConn.usesHiddenWebBridge() &&
                effectiveSubConn.kind != ConnectionKind.REMOTE_CONTROL &&
                effectiveSubConn.kind != ConnectionKind.TERMUX_CLI
            val subGlobalRules = if (isSubApi) runCatching { env.fetchGlobalRules() }.getOrDefault("").trim() else ""
            val reply = gateway.ask(
                AgentRequest(
                    connection = effectiveSubConn,
                    prompt = run.prompt,
                    webKey = subWebKey(session.id, cfg),
                    conversationUrl = cfg.conversationUrl,
                    webModel = modelFinal,
                    webEffort = cfg.effort,
                    history = cfg.history,
                    sessionId = "${session.id}_sub_${cfg.uid}",
                    cwd = subCwd,
                    effort = cfg.effort,
                    skipPermissions = session.skipPermissions,
                    systemPrompt = subGlobalRules
                ),
                object : AgentListener {
                    override fun onNotice(message: String, long: Boolean) = env.toast(message, long)
                }
            )
            env.recordReplyUsage(effectiveSubConn, reply)
            val errText = reply.error?.let { reply.withWarnings(it) }
            val outText = reply.withWarnings(reply.text.ifBlank { "(응답 없음)" })
            val newUrl = reply.conversationUrl ?: cfg.conversationUrl
            if (errText == null) {
                val turn = listOf(
                    ChatMessage(id = "sh_u_${run.id}", role = MessageRole.USER, content = run.prompt),
                    ChatMessage(id = "sh_a_${run.id}", role = MessageRole.ASSISTANT, content = outText)
                )
                updateSubConfig(session.id, cfg.uid) { c ->
                    c.copy(
                        started = true,
                        conversationUrl = newUrl,
                        history = if (effectiveSubConn.usesHiddenWebBridge()) emptyList() else (c.history + turn).takeLast(12)
                    )
                }
                finish("done", outText)
            } else {
                finish("error", errText)
            }
        } catch (_: CancellationException) {
            finish("cancelled", "중단했습니다(사용자 중단 또는 시간 초과).")
        } catch (e: Exception) {
            finish("error", e.message ?: "서브에이전트 오류")
        } finally {
            state.subagentJobsMap.remove(run.id)
        }
    }

    fun stopSubagentRun(sessionId: String, runId: String) {
        state.subagentJobsMap.remove(runId)?.cancel()
        updateSubagentRun(sessionId, runId) {
            if (it.status == "running") {
                it.copy(status = "cancelled", output = it.output.ifBlank { "사용자가 중단했습니다." }, finishedAt = System.currentTimeMillis())
            } else it
        }
    }

    fun retrySubagentRun(sessionId: String, runId: String) {
        val sess = repo.sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (state.sendingMap[sessionId] == true || run.subId.isBlank()) return
        val effectiveDir = sess.worktreePath.ifBlank { env.projectFor(sess).workDir }
        val restarted = run.copy(status = "running", output = "", startedAt = System.currentTimeMillis(), finishedAt = 0L)
        updateSubagentRun(sessionId, runId) { restarted }
        val job = scope.launch {
            runSingleSubagent(sess, run.subId, effectiveDir, restarted)
        }
        state.subagentJobsMap[runId] = job
    }

    fun mergeSubagentWorktree(sessionId: String, runId: String) {
        val sess = repo.sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (run.worktreePath.isBlank() || run.worktreeBranch.isBlank()) return
        val baseDir = run.worktreeBaseDir.ifBlank { sess.worktreePath.ifBlank { env.projectFor(sess).workDir } }
        scope.launch {
            val (ok, msg) = env.mergeWorktree(baseDir, run.worktreePath, run.worktreeBranch)
            env.toast(if (ok) "워크트리 병합 완료: ${run.worktreeBranch}" else "병합 실패: $msg", !ok)
            if (ok) clearWorktreeRefs(sessionId, run.worktreePath)
        }
    }

    fun removeSubagentWorktree(sessionId: String, runId: String) {
        val sess = repo.sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (run.worktreePath.isBlank()) return
        val baseDir = run.worktreeBaseDir.ifBlank { sess.worktreePath.ifBlank { env.projectFor(sess).workDir } }
        scope.launch {
            val (ok, msg) = env.removeWorktree(baseDir, run.worktreePath, run.worktreeBranch)
            env.toast(if (ok) "워크트리 삭제 완료" else "삭제 실패: $msg", !ok)
            if (ok) clearWorktreeRefs(sessionId, run.worktreePath)
        }
    }

    private fun clearWorktreeRefs(sessionId: String, targetPath: String) {
        repo.update { list ->
            list.map { s ->
                if (s.id != sessionId) s else s.copy(
                    subAgents = s.subAgents.map { c ->
                        if (c.worktreePath == targetPath) c.copy(worktreePath = "", worktreeBranch = "", worktreeBaseDir = "") else c
                    },
                    subagentRuns = s.subagentRuns.map { r ->
                        if (r.worktreePath == targetPath) r.copy(worktreePath = "", worktreeBranch = "", worktreeBaseDir = "") else r
                    }
                )
            }
        }
    }

    /** 오케스트레이션(지휘 메인 + 서브) 실행 */
    fun run(session: AgentSession, conn: AiConnection, textRaw: String, text: String) {
        val connections = env.connectionList()
        val sessionProject = env.projectFor(session)
        val mainModelFinal = modelWithEffort(session.selectedModel, session.selectedEffort, availableModelsFor(conn))
        val effectiveMainConn = if (mainModelFinal.isNotBlank()) conn.copy(model = mainModelFinal) else conn
        val effectiveDir = session.worktreePath.ifBlank { sessionProject.workDir }
        val maxRounds = session.maxDelegationRounds.coerceIn(1, 6)
        val subConfigs = session.effectiveSubAgents()

        val userMsg = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.USER,
            content = textRaw
        )
        val placeholderId = "msg_${UUID.randomUUID()}"
        val agentLabel = "${conn.labelIn(connections)} (지휘)"
        val placeholder = ChatMessage(
            id = placeholderId,
            role = MessageRole.ASSISTANT,
            content = "⏳ 메인이 작업을 판단하는 중...",
            agentName = agentLabel
        )
        val baseHistory = session.messages
        repo.update { list ->
            list.map {
                if (it.id == session.id) {
                    it.copy(
                        messages = it.messages + userMsg + placeholder,
                        subAgents = subConfigs,
                        subagentRuns = it.subagentRuns.filter { r -> r.status == "running" }
                    )
                } else it
            }
        }
        state.sendingMap[session.id] = true

        fun setPlaceholder(msg: String) {
            repo.updateUnsaved { list ->
                list.map { s ->
                    if (s.id == session.id) {
                        s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) m.copy(content = msg) else m })
                    } else s
                }
            }
        }

        val orchJob = scope.launch {
            var modelWarning = ""
            var totalInTok = 0L
            var totalOutTok = 0L
            val orchSwitchWarns = mutableListOf<String>()
            try {
                val subDefs = subConfigs.map { c ->
                    val sc = env.enabledConnections().find { it.id == c.connectionId }
                    val ai = sc?.labelIn(connections) ?: "연결 없음"
                    SubDef(c.id, if (c.model.isBlank()) ai else "$ai (${c.model})", c.role)
                }
                val instructions = ConductorProtocol.conductorInstructions(subDefs, session.subagentSensitivity)
                val projectContext = if (env.projectContextOn() && (effectiveDir.isNotBlank() || sessionProject.memoryText.isNotBlank())) {
                    buildString {
                        append("[프로젝트 컨텍스트]\n")
                        if (effectiveDir.isNotBlank()) append("- 작업 경로: $effectiveDir\n")
                        if (sessionProject.memoryText.isNotBlank()) append("- 공용 지침: ${sessionProject.memoryText}\n")
                    }
                } else ""
                val firstPrompt = ConductorProtocol.userPrompt(instructions, projectContext.trim(), text)
                val mainHistory = baseHistory.toMutableList()
                var mainTurns = 0

                suspend fun askMainConn(currentPrompt: String, shownSoFar: String): Pair<String, String?> {
                    val turn = ++mainTurns
                    val isWebMain = effectiveMainConn.usesHiddenWebBridge()
                    fun live(extra: String): String = listOf(shownSoFar, extra).filter { it.isNotBlank() }.joinToString("\n\n")
                    val liveMainSession = repo.sessions.find { it.id == session.id }
                    val mainUrl = liveMainSession?.webConversationUrl.orEmpty()
                    val mainCliSid = liveMainSession?.cliSessionId?.ifBlank { session.cliSessionId } ?: session.cliSessionId
                    val mainRequestId = if (!isWebMain && effectiveMainConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else ""
                    if (mainRequestId.isNotBlank()) repo.updateSession(session.id) { it.copy(pendingRequestId = mainRequestId) }
                    val isMainApi = !isWebMain &&
                        effectiveMainConn.kind != ConnectionKind.REMOTE_CONTROL &&
                        effectiveMainConn.kind != ConnectionKind.TERMUX_CLI
                    val mainGlobalRules = if (isMainApi) runCatching { env.fetchGlobalRules() }.getOrDefault("").trim() else ""
                    val reply = gateway.ask(
                        AgentRequest(
                            connection = effectiveMainConn,
                            requestId = mainRequestId,
                            prompt = currentPrompt,
                            webKey = webSessionKey(effectiveMainConn.id, session.id),
                            conversationUrl = mainUrl,
                            webModel = session.selectedModel,
                            webEffort = session.selectedEffort,
                            applyWebSettings = turn == 1,
                            history = mainHistory.toList(),
                            sessionId = session.id,
                            cwd = effectiveDir,
                            cliSessionId = mainCliSid,
                            effort = session.selectedEffort,
                            skipPermissions = session.skipPermissions,
                            systemPrompt = mainGlobalRules,
                            wikiTools = !isWebMain && env.wikiRagOn() && WikiLookup.hasNativeTools(effectiveMainConn),
                        ),
                        object : AgentListener {
                            override fun onPartial(text: String) {
                                val shown = live(ConductorProtocol.hideBlock(text)).ifBlank { "⏳ 메인이 작업을 판단하는 중..." }
                                setPlaceholder(shown)
                            }

                            override fun onQuestion(json: String?) {
                                if (json == null) state.webQuestionMap.remove(session.id) else state.webQuestionMap[session.id] = json
                            }

                            override fun onProgress(lines: List<String>) {
                                if (lines.isNotEmpty()) setPlaceholder(live("⏳ 작업 진행 로그:\n" + lines.joinToString("\n")))
                            }

                            override fun onNotice(message: String, long: Boolean) = env.toast(message, long)
                        }
                    )
                    if (mainRequestId.isNotBlank()) repo.updateSession(session.id) { it.copy(pendingRequestId = "") }
                    env.recordReplyUsage(effectiveMainConn, reply)
                    totalInTok += reply.inputTokens
                    totalOutTok += reply.outputTokens
                    orchSwitchWarns.addAll(reply.warnings)
                    if (isWebMain) {
                        reply.conversationUrl?.let { url ->
                            repo.update { list -> list.map { sx -> if (sx.id == session.id) sx.copy(webConversationUrl = url) else sx } }
                        }
                    } else {
                        if (reply.cliSessionId.isNotBlank()) {
                            repo.updateSession(session.id) { it.copy(cliSessionId = reply.cliSessionId) }
                        }
                        if (ConductorProtocol.modelMismatch(effectiveMainConn.model, reply.servedModel)) {
                            modelWarning = "\n\n⚠️ 모델 불일치: 선택 ${effectiveMainConn.model} → 실제 ${reply.servedModel}"
                        }
                        mainHistory.add(ChatMessage(id = "rh_u_$turn", role = MessageRole.USER, content = currentPrompt))
                        mainHistory.add(ChatMessage(id = "rh_a_$turn", role = MessageRole.ASSISTANT, content = reply.text))
                    }
                    return reply.text to reply.error
                }

                val port = object : ConductorPort {
                    override suspend fun askMain(prompt: String, shownSoFar: String) = askMainConn(prompt, shownSoFar)

                    override fun canRunConcurrently(subId: String): Boolean {
                        val cfg = subConfigs.find { it.id == subId } ?: return false
                        return env.enabledConnections().find { it.id == cfg.connectionId }?.usesHiddenWebBridge() == false
                    }

                    override fun showProgress(text: String) = setPlaceholder(text)

                    override suspend fun runSub(
                        task: SubTask,
                        dependencies: List<SubResult>,
                        round: Int
                    ): SubResult {
                        val now = repo.sessions.find { it.id == session.id } ?: session
                        val cfg = now.subAgents.find { it.id == task.id }
                            ?: return SubResult(task.id, false, "서브 설정이 없습니다.")
                        val def = subDefs.first { it.id == task.id }
                        val subConn = env.enabledConnections().find { it.id == cfg.connectionId }
                        val prompt = ConductorProtocol.subPrompt(def, task, dependencies, !cfg.started, projectContext)
                        val aiName = subConn?.labelIn(connections) ?: "연결 없음"
                        val run = SubagentRun(
                            id = "sub_${UUID.randomUUID().toString().take(8)}",
                            label = "${task.id} ${cfg.role.ifBlank { aiName }} #$round",
                            prompt = prompt,
                            model = cfg.model.ifBlank { aiName },
                            status = "running",
                            startedAt = System.currentTimeMillis(),
                            subId = task.id
                        )
                        repo.update { list ->
                            list.map { s ->
                                if (s.id == session.id) s.copy(subagentRuns = s.subagentRuns + run) else s
                            }
                        }
                        val finished = coroutineScope {
                            val d = async { runSingleSubagent(now, task.id, effectiveDir, run) }
                            state.subagentJobsMap[run.id] = d
                            try {
                                d.await()
                            } catch (_: CancellationException) {
                                kotlin.coroutines.coroutineContext.ensureActive()
                                run.copy(status = "cancelled", output = "중단했습니다(사용자 중단 또는 시간 초과).")
                            }
                        }
                        return SubResult(task.id, finished.status == "done", finished.output)
                    }
                }

                val outcome = Conductor(
                    subConfigs.map { it.id }.toSet(),
                    maxRounds,
                    port,
                    subTimeoutMs = subTimeoutMs,
                    subRetries = subRetries,
                    totalBudgetMs = totalBudgetMs
                ).run(firstPrompt)

                state.activeJobs.remove(session.id)
                val footer = if (outcome.subRunCount == 0) "— 메인 직접 처리 (앱 서브 실행 0개)" else "— 앱 서브 실행 ${outcome.subRunCount}개"
                val body = if (outcome.error != null) {
                    listOf(outcome.transcript, "❌ ${outcome.error}").filter { it.isNotBlank() }.joinToString("\n\n")
                } else outcome.transcript + modelWarning + "\n\n" + footer
                val finalMsg = ChatMessage(
                    id = placeholderId,
                    role = MessageRole.ASSISTANT,
                    content = (if (orchSwitchWarns.isEmpty()) "" else orchSwitchWarns.joinToString("\n") + "\n\n") + body,
                    inputTokens = totalInTok,
                    outputTokens = totalOutTok,
                    agentName = agentLabel,
                    isError = outcome.error != null
                )
                repo.update { list ->
                    list.map { s ->
                        if (s.id == session.id) {
                            s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) finalMsg else m })
                        } else s
                    }
                }
                state.sendingMap[session.id] = false
                if (env.currentActiveSessionId() != session.id) state.unreadDoneSessions[session.id] = true
                val outcomeError = outcome.error
                if (outcomeError == null) {
                    env.notifyEvent(session.id, "✅ ${conn.labelIn(connections)} 오케스트레이션 완료", finalMsg.content.take(140), false, emptyList())
                } else {
                    env.notifyEvent(session.id, "❌ ${conn.labelIn(connections)} 오케스트레이션 오류", outcomeError.take(140), true, listOf("Keep going"))
                }
                val q = state.queuedPromptsMap[session.id] ?: repo.sessions.find { it.id == session.id }?.queuedPrompts.orEmpty()
                if (q.isNotEmpty()) {
                    val nextPrompt = q.first()
                    val rest = q.drop(1)
                    if (rest.isEmpty()) state.queuedPromptsMap.remove(session.id) else state.queuedPromptsMap[session.id] = rest
                    repo.updateSession(session.id) { it.copy(queuedPrompts = rest) }
                    val latest = repo.sessions.find { it.id == session.id }
                    if (latest != null) env.sendNextQueued(latest, conn, nextPrompt)
                }
            } catch (_: CancellationException) {
                state.activeJobs.remove(session.id)
                state.sendingMap[session.id] = false
            } catch (e: Exception) {
                // 그 밖의 예외: '작업 중'으로 멈추지 않게 풀고 자리 말풍선에 오류를 남김
                val err = internalErrorText(e)
                state.activeJobs.remove(session.id)
                state.sendingMap[session.id] = false
                repo.updateSession(session.id) { s ->
                    s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) m.copy(content = "❌ $err", isError = true) else m })
                }
                env.notifyEvent(session.id, "❌ ${conn.labelIn(connections)} 오케스트레이션 오류", err, true, emptyList())
            }
        }
        state.activeJobs[session.id] = orchJob
    }
}
