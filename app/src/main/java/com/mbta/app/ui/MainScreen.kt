package com.mbta.app.ui

import com.mbta.app.model.ExternalSessionItem
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.repeatOnLifecycle
import com.mbta.app.chat.RemoteMerge
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.DisposableEffect
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mbta.app.util.TermuxRemote
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.AppDirectPort
import com.mbta.app.agent.HiddenWebPort
import com.mbta.app.agent.isSavableConversationUrl
import com.mbta.app.chat.ChatEnv
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.ChatRunner
import com.mbta.app.chat.HandoffEnv
import com.mbta.app.chat.HandoffRequest
import com.mbta.app.chat.HandoffRunner
import com.mbta.app.chat.HandoffText
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.moved
import com.mbta.app.data.WorkspaceStore
import com.mbta.app.service.AgentKeepAliveService
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AgentTokenUsage
import com.mbta.app.model.AiConnection
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.model.SplitMode
import com.mbta.app.model.SubAgentConfig
import com.mbta.app.model.SubagentRun
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.groupedByBrand
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.formatTokens
import com.mbta.app.model.kindBadge
import com.mbta.app.model.labelIn
import com.mbta.app.model.shortLabel
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.network.AiApiClient
import com.mbta.app.network.GitBridgeClient
import com.mbta.app.util.AppUpdater
import com.mbta.app.util.UpdateInfo
import com.mbta.app.agent.WebDiagnostics
import com.mbta.app.model.WebQueries
import com.mbta.app.webview.HeadlessWebBridge
import com.mbta.app.webview.WebHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    store: WorkspaceStore,
    headlessWebBridge: HeadlessWebBridge,
    themeMode: AppThemeMode,
    tokenUsageMap: MutableMap<String, AgentTokenUsage>,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    onRecordTokens: (connectionId: String, kind: ConnectionKind, inTok: Long, outTok: Long) -> Unit,
    onResetAgentTokens: (String) -> Unit,
    onResetAllTokens: () -> Unit,
    onNotifyIfBackground: (String, String) -> Unit = { _, _ -> },
    onNotifyEvent: (sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) -> Unit = { _, _, _, _, _ -> },
    pendingNotifSessionId: String? = null,
    pendingNotifReply: Pair<String, String>? = null,
    onConsumeNotifAction: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var connections by remember { mutableStateOf(store.loadConnections()) }
    var customSkills by remember { mutableStateOf(store.loadCustomSkills()) }
    var projects by remember { mutableStateOf(store.loadProjects()) }
    var useProjectContext by remember { mutableStateOf(true) }
    // 세션 상태와 저장은 SessionRepository 가 맡음 (화면을 새로 만든 시점의 중단 표시 복구 포함)
    val sessionRepo = remember { SessionRepository(store) }
    val sessions by sessionRepo.state
    var activeProjectId by remember { mutableStateOf(store.loadActiveProjectId()) }
    var activeSessionId by remember { mutableStateOf(store.loadActiveSessionId()) }
    var secondarySessionId by remember { mutableStateOf(store.loadSecondarySessionId()) }
    var splitMode by remember { mutableStateOf(store.loadSplitMode()) }
    var focusedPane by remember { mutableIntStateOf(0) }

    var showSettings by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler {
        if (showSettings) {
            showSettings = false
        } else {
            (context as? android.app.Activity)?.moveTaskToBack(true)
        }
    }
    var loginConnection by remember { mutableStateOf<AiConnection?>(null) }
    // 눈알로 열면 그 세션의 웹 창을 보여줌. null 이면 로그인용 창
    var viewWebSession by remember { mutableStateOf<AgentSession?>(null) }
    var showTokenDashboard by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }
    // 세션 전달의 요약이 실패하면 (요청, 실패한 AI, 이유) → 다른 AI 선택 창
    var handoffFailure by remember { mutableStateOf<Triple<HandoffRequest, AiConnection?, String>?>(null) }
    // 일반 대화 실행 상태 (ChatRunner 와 화면이 같은 인스턴스를 씀)
    val chatState = remember { ChatRunState() }
    var showGitDialog by remember { mutableStateOf(false) }
    var showFanOutDialog by remember { mutableStateOf(false) }
    var showProjectMenu by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableStateOf(0f) }
    var updateStatusMsg by remember { mutableStateOf<String?>(null) }
    var showNewProjectDialog by remember { mutableStateOf(false) }
    var editingProject by remember { mutableStateOf<Project?>(null) }
    var showNewSessionDialog by remember { mutableStateOf(false) }
    var showExistingSessionDialog by remember { mutableStateOf(false) }
    var existingPickerConnId by remember { mutableStateOf<String?>(null) }
    var sessionPendingDelete by remember { mutableStateOf<AgentSession?>(null) }

    val sendingMap = chatState.sendingMap
    // AI 컨텍스트 압축이 진행 중인 세션 → 시작 시각(ms). 알림 줄 표시에 씀
    val compactingMap = remember { androidx.compose.runtime.mutableStateMapOf<String, Long>() }
    val webQuestionMap = chatState.webQuestionMap
    val webActivityMap = chatState.webActivityMap
    val sessionDrafts = remember { SessionDraftStore() }
    // 모든 AI 요청이 지나는 통로
    val gateway = remember { AgentGateway(HiddenWebPort(headlessWebBridge), AppDirectPort()) }
    val webQueries: WebQueries = headlessWebBridge.queries
    val webHost: WebHost = headlessWebBridge
    val webDiagnostics: WebDiagnostics = gateway.diagnostics()
    // WebView 해제·대화 이동/초기화 시 적용 캐시를 비워, 다음 전송 때 실제 화면 상태 기준으로 다시 맞추게 함
    fun forgetWebApplied(key: String) = gateway.forgetWebSettings(key)

    val activeSendingCount = sendingMap.values.count { it }
    LaunchedEffect(activeSendingCount) {
        if (activeSendingCount > 0) {
            AgentKeepAliveService.start(context, "AI 작업 진행 중 (${activeSendingCount}개 세션)")
        } else {
            AgentKeepAliveService.stop(context)
        }
    }
    val activeJobs = chatState.activeJobs
    val subagentJobsMap = chatState.subagentJobsMap
    val queuedPromptsMap = chatState.queuedPromptsMap
    val unreadDoneSessions = chatState.unreadDoneSessions
    val loginStatusMap = remember {
        mutableStateMapOf<String, Boolean>().apply {
            store.loadConfirmedLogins().forEach { id -> put(id, true) }
        }
    }

    fun persistConfirmedLogins() {
        val confirmed = loginStatusMap.filterValues { it }.keys.toSet()
        store.saveConfirmedLogins(confirmed)
    }

    fun refreshLoginStatuses() {
        connections.filter { it.usesHiddenWebBridge() }.forEach { conn ->
            headlessWebBridge.queries.checkLoginStatus(conn.id, conn.kind, conn.endpointUrl) { ok ->
                if (ok) {
                    loginStatusMap[conn.id] = true
                    persistConfirmedLogins()
                    if (conn.accountName.isBlank()) {
                        headlessWebBridge.queries.fetchWebAccountName(conn.id, conn.kind, conn.endpointUrl) { acct ->
                            if (acct.isNotBlank()) {
                                connections = connections.map {
                                    if (it.id == conn.id && it.accountName.isBlank()) it.copy(accountName = acct) else it
                                }
                                store.saveConnections(connections)
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(connections, showSettings, loginConnection) {
        refreshLoginStatuses()
    }

    LaunchedEffect(Unit) {
        availableUpdate = AppUpdater.checkLatestRelease(context)
    }

    val enabledConnections = connections.filter { it.enabled }
    val activeProject = projects.find { it.id == activeProjectId } ?: projects.first()
    val validProjectSessions = sessions.filter { sess ->
        sess.projectId == activeProject.id &&
            sess.connectionId != null &&
            enabledConnections.any { c -> c.id == sess.connectionId }
    }
    val primarySession: AgentSession? =
        validProjectSessions.find { it.id == activeSessionId } ?: validProjectSessions.firstOrNull()

    val secondarySession: AgentSession? =
        validProjectSessions.find { it.id == secondarySessionId }
            ?: validProjectSessions.firstOrNull { it.id != primarySession?.id }
            ?: primarySession

    val totalTokensAll = tokenUsageMap.values.sumOf { it.totalTokens }

    fun applyQuotaUpdate(connId: String, pct: Int, lbl: String, reset5: Long = 0L, reset7: Long = 0L) {
        val cur = tokenUsageMap[connId] ?: AgentTokenUsage(panelId = connId)
        tokenUsageMap[connId] = cur.copy(
            quotaPercent = pct,
            quotaLabel = lbl,
            quotaResetFiveHourMs = if (reset5 > 0L) reset5 else cur.quotaResetFiveHourMs,
            quotaResetWeekMs = if (reset7 > 0L) reset7 else cur.quotaResetWeekMs,
            updatedAt = System.currentTimeMillis()
        )
        store.saveTokenUsage(tokenUsageMap)
    }

    fun refreshQuotaForConnection(conn: AiConnection, force: Boolean = false) {
        when (conn.kind) {
            ConnectionKind.REMOTE_CONTROL -> {
                val bridgeKind = conn.bridgeKind()
                scope.launch {
                    val q = GitBridgeClient.fetchQuota(bridgeKind, force)
                    if (q.pct != null) applyQuotaUpdate(conn.id, q.pct, q.label, q.fiveHourResetMs, q.weekResetMs)
                }
            }
            ConnectionKind.CLAUDE_WEB, ConnectionKind.REMOTE_WEB -> {
                headlessWebBridge.queries.fetchClaudeWebUsagePercent(conn.id) { pct, lbl, r5, r7 ->
                    if (pct != null) applyQuotaUpdate(conn.id, pct, lbl, r5, r7)
                }
                // 웹 조회가 응답 없으면(로그인 전/엔드포인트 차이) 로컬 브리지의 실제 한도 조회로 대체
                scope.launch {
                    kotlinx.coroutines.delay(8000L)
                    if (tokenUsageMap[conn.id]?.quotaPercent == null) {
                        val q = GitBridgeClient.fetchQuota("claude", force)
                        if (q.pct != null) applyQuotaUpdate(conn.id, q.pct, q.label, q.fiveHourResetMs, q.weekResetMs)
                    }
                }
            }
            ConnectionKind.CHATGPT_WEB -> {
                headlessWebBridge.queries.fetchChatGptWebUsagePercent(conn.id) { pct, lbl ->
                    if (pct != null) applyQuotaUpdate(conn.id, pct, lbl)
                }
            }
            ConnectionKind.GEMINI_WEB -> {
                headlessWebBridge.queries.fetchGeminiWebUsagePercent(conn.id) { pct, lbl, r5, r7 ->
                    if (pct != null) applyQuotaUpdate(conn.id, pct, lbl, r5, r7)
                }
            }
            else -> Unit
        }
    }

    fun refreshAllQuotas(force: Boolean = false) {
        enabledConnections.forEach { conn -> refreshQuotaForConnection(conn, force) }
    }

    LaunchedEffect(enabledConnections.size) {
        refreshAllQuotas(force = false)
    }

    // 웹 WebView 가 죽어 풀에서 사라지거나, 웹 자동화가 로그인 만료를 보고했을 때 상태를 맞춤
    LaunchedEffect(Unit) {
        webHost.onWebViewDropped = { key -> forgetWebApplied(key) }
        webHost.onNeedLogin = { key ->
            val connId = key.substringBefore('#')
            loginStatusMap[connId] = false
            persistConfirmedLogins()
        }
    }

    LaunchedEffect(activeSessionId) {
        val sess = sessions.find { it.id == activeSessionId } ?: return@LaunchedEffect
        val conn = connections.find { it.id == sess.connectionId } ?: return@LaunchedEffect
        if (conn.usesHiddenWebBridge() && sess.webConversationUrl.isNotBlank()) {
            val wk = com.mbta.app.model.webSessionKey(conn.id, sess.id)
            // 실제로 다른 대화 URL 로 이동한 경우에만 적용 캐시를 비움
            if (webHost.navigateIfNeeded(wk, sess.webConversationUrl)) forgetWebApplied(wk)
        }
        refreshQuotaForConnection(conn, force = false)
    }

    /** 답 하나의 토큰 사용량과 한도 표시를 반영 */
    fun recordUsage(conn: AiConnection, reply: AgentReply) {
        if (reply.inputTokens > 0L || reply.outputTokens > 0L) {
            onRecordTokens(conn.id, conn.kind, reply.inputTokens, reply.outputTokens)
        }
        if (reply.quotaPercent != null) {
            val cur = tokenUsageMap[conn.id] ?: AgentTokenUsage(panelId = conn.id)
            tokenUsageMap[conn.id] = cur.copy(
                quotaPercent = reply.quotaPercent,
                quotaLabel = reply.quotaLabel,
                updatedAt = System.currentTimeMillis()
            )
            store.saveTokenUsage(tokenUsageMap)
        }
    }

    fun showToast(message: String, long: Boolean) {
        android.widget.Toast.makeText(context, message, if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show()
    }

    fun updateSubagentRun(sessionId: String, runId: String, transform: (SubagentRun) -> SubagentRun) {
        sessionRepo.update { list ->
            list.map { s ->
                if (s.id == sessionId) {
                    s.copy(subagentRuns = s.subagentRuns.map { r -> if (r.id == runId) transform(r) else r })
                } else s
            }
        }
    }

    fun updateSubConfig(sessionId: String, uid: String, transform: (SubAgentConfig) -> SubAgentConfig) {
        sessionRepo.update { list ->
            list.map { s ->
                if (s.id == sessionId) s.copy(subAgents = s.subAgents.map { c -> if (c.uid == uid) transform(c) else c }) else s
            }
        }
    }

    fun subWebKey(sessionId: String, cfg: SubAgentConfig): String =
        com.mbta.app.model.webSessionKey(cfg.connectionId, "$sessionId~${cfg.uid}")

    fun releaseSubViews(session: AgentSession) {
        session.effectiveSubAgents().forEach { cfg ->
            val key = subWebKey(session.id, cfg)
            webHost.releaseWebView(key)
            forgetWebApplied(key)
        }
    }

    /** 서브 대화를 처음부터 다시 시작 */
    fun resetSubConversations(sessionId: String) {
        val sess = sessions.find { it.id == sessionId } ?: return
        releaseSubViews(sess)
        sessionRepo.update { list ->
            list.map { s ->
                if (s.id == sessionId) {
                    s.copy(
                        subAgents = s.effectiveSubAgents().map { it.resetConversation(UUID.randomUUID().toString().take(8)) },
                        subagentRuns = s.subagentRuns.filter { it.status == "running" }
                    )
                } else s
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
            val latest = sessions.find { it.id == session.id } ?: session
            val cfg = latest.subAgents.find { it.id == subId } ?: return finish("error", "서브 설정을 찾을 수 없습니다: $subId")
            val subConn = enabledConnections.find { it.id == cfg.connectionId }
                ?: return finish("error", "서브 $subId 의 AI 연결이 없거나 꺼져 있습니다. 서브 설정을 확인해 주세요.")
            // effort가 모델 이름 변형으로 표현되는 연결(Antigravity 등)은 effort를 모델에 반영
            val modelFinal = com.mbta.app.model.modelWithEffort(cfg.model, cfg.effort, availableModelsFor(subConn))
            val effectiveSubConn = if (modelFinal.isNotBlank()) subConn.copy(model = modelFinal) else subConn
            // 오케스트레이션 CLI 서브에이전트는 Git 워크트리로 자동 격리
            var subCwd = effectiveDir
            var subWtPath = cfg.worktreePath
            var subWtBranch = cfg.worktreeBranch
            var subWtBase = cfg.worktreeBaseDir.ifBlank { effectiveDir }
            if (!effectiveSubConn.usesHiddenWebBridge() && effectiveDir.isNotBlank()) {
                if (subWtPath.isBlank()) {
                    val created = GitBridgeClient.createWorktreeInfo(effectiveDir, "${session.id.take(6)}-${cfg.id}")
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
                    skipPermissions = session.skipPermissions
                ),
                object : AgentListener {
                    override fun onNotice(message: String, long: Boolean) = showToast(message, long)
                }
            )
            recordUsage(effectiveSubConn, reply)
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
        } catch (ce: CancellationException) {
            finish("cancelled", "중단했습니다(사용자 중단 또는 시간 초과).")
        } catch (e: Exception) {
            finish("error", e.message ?: "서브에이전트 오류")
        } finally {
            subagentJobsMap.remove(run.id)
        }
    }

    fun stopSubagentRun(sessionId: String, runId: String) {
        subagentJobsMap.remove(runId)?.cancel()
        updateSubagentRun(sessionId, runId) {
            if (it.status == "running") {
                it.copy(status = "cancelled", output = it.output.ifBlank { "사용자가 중단했습니다." }, finishedAt = System.currentTimeMillis())
            } else it
        }
    }

    fun retrySubagentRun(sessionId: String, runId: String) {
        val sess = sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (sendingMap[sessionId] == true || run.subId.isBlank()) return
        val effectiveDir = sess.worktreePath.ifBlank { activeProject.workDir }
        val restarted = run.copy(status = "running", output = "", startedAt = System.currentTimeMillis(), finishedAt = 0L)
        updateSubagentRun(sessionId, runId) { restarted }
        val job = scope.launch {
            runSingleSubagent(sess, run.subId, effectiveDir, restarted)
        }
        subagentJobsMap[runId] = job
    }

    fun mergeSubagentWorktree(sessionId: String, runId: String) {
        val sess = sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (run.worktreePath.isBlank() || run.worktreeBranch.isBlank()) return
        val baseDir = run.worktreeBaseDir.ifBlank { sess.worktreePath.ifBlank { (projects.find { it.id == sess.projectId } ?: activeProject).workDir } }
        scope.launch {
            val (ok, msg) = GitBridgeClient.mergeWorktree(baseDir, run.worktreePath, run.worktreeBranch, removeAfter = true)
            showToast(if (ok) "워크트리 병합 완료: ${run.worktreeBranch}" else "병합 실패: $msg", long = !ok)
            if (ok) {
                val targetPath = run.worktreePath
                sessionRepo.update { list ->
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
        }
    }

    fun removeSubagentWorktree(sessionId: String, runId: String) {
        val sess = sessions.find { it.id == sessionId } ?: return
        val run = sess.subagentRuns.find { it.id == runId } ?: return
        if (run.worktreePath.isBlank()) return
        val baseDir = run.worktreeBaseDir.ifBlank { sess.worktreePath.ifBlank { (projects.find { it.id == sess.projectId } ?: activeProject).workDir } }
        scope.launch {
            val (ok, msg) = GitBridgeClient.removeWorktree(baseDir, run.worktreePath, run.worktreeBranch)
            showToast(if (ok) "워크트리 삭제 완료" else "삭제 실패: $msg", long = !ok)
            if (ok) {
                val targetPath = run.worktreePath
                sessionRepo.update { list ->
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
        }
    }

    /** 세션이 속한 프로젝트 (없으면 선택된 프로젝트). 대기열·재시도 전송도 원래 프로젝트 기준 */
    fun projectOf(session: AgentSession): Project =
        projects.find { it.id == session.projectId } ?: projects.find { it.id == activeProjectId } ?: projects.first()

    // 오케스트레이션과 일반 대화 러너는 서로를 부르므로, 러너는 아래 chatEnv 뒤에 대입
    lateinit var chatRunner: ChatRunner

    /** 오케스트레이션(지휘 메인 + 서브) 실행. 일반 대화는 chatRunner 가 맡음 */
    fun runOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String) {
        val sessionProject = projectOf(session)
        val mainModelFinal = com.mbta.app.model.modelWithEffort(session.selectedModel, session.selectedEffort, availableModelsFor(conn))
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
        sessionRepo.update { list ->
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
        sendingMap[session.id] = true

        fun setPlaceholder(msg: String) {
            sessionRepo.updateUnsaved { list ->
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
            // 웹 메인의 모델/effort 전환 실패 경고 (첫 전송에서만 전환하므로 최종 응답 앞에 한 번 붙음)
            val orchSwitchWarns = mutableListOf<String>()
            try {
                val subDefs = subConfigs.map { c ->
                    val sc = enabledConnections.find { it.id == c.connectionId }
                    val ai = sc?.labelIn(connections) ?: "연결 없음"
                    com.mbta.app.orch.SubDef(c.id, if (c.model.isBlank()) ai else "$ai (${c.model})", c.role)
                }
                val instructions = com.mbta.app.orch.ConductorProtocol.conductorInstructions(subDefs, session.subagentSensitivity)
                val projectContext = if (useProjectContext && (effectiveDir.isNotBlank() || sessionProject.memoryText.isNotBlank())) {
                    buildString {
                        append("[프로젝트 컨텍스트]\n")
                        if (effectiveDir.isNotBlank()) append("- 작업 경로: $effectiveDir\n")
                        if (sessionProject.memoryText.isNotBlank()) append("- 공용 지침: ${sessionProject.memoryText}\n")
                    }
                } else ""
                // 지휘 지시문은 매번 사용자 명령 앞에 붙임. Claude CLI 는 시스템 프롬프트를 세션을 만들 때 한 번만 적용해서,
                // 오케스트레이션을 중간에 켠 세션이나 서브·기준을 바꾼 뒤에는 시스템 프롬프트로 보내도 메인이 받지 못함
                // 위키는 요청에 자동으로 붙이지 않음(짧은 명령·다른 프로젝트 노트가 섞였음). 도구를 지원하는 메인은 필요할 때 직접 조회
                val firstPrompt = com.mbta.app.orch.ConductorProtocol.userPrompt(instructions, projectContext.trim(), text)
                val mainHistory = baseHistory.toMutableList()
                var mainTurns = 0

                suspend fun askMainConn(currentPrompt: String, shownSoFar: String): Pair<String, String?> {
                    val turn = ++mainTurns
                    val isWebMain = effectiveMainConn.usesHiddenWebBridge()
                    fun live(extra: String): String = listOf(shownSoFar, extra).filter { it.isNotBlank() }.joinToString("\n\n")
                    val mainUrl = sessions.find { it.id == session.id }?.webConversationUrl.orEmpty()
                    // 메신저처럼: 번호를 붙여 보내 두면 앱이 닫혀도 브릿지가 작업을 이어 가고, 다시 열 때 그 답을 받아 옴(사용자가 누른 중지만 작업을 멈춤)
                    val mainRequestId = if (!isWebMain && effectiveMainConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else ""
                    if (mainRequestId.isNotBlank()) sessionRepo.updateSession(session.id) { it.copy(pendingRequestId = mainRequestId) }
                    val reply = gateway.ask(
                        AgentRequest(
                            connection = effectiveMainConn,
                            requestId = mainRequestId,
                            prompt = currentPrompt,
                            webKey = com.mbta.app.model.webSessionKey(effectiveMainConn.id, session.id),
                            conversationUrl = mainUrl,
                            webModel = session.selectedModel,
                            webEffort = session.selectedEffort,
                            // 모델 전환은 한 명령의 첫 전송에서만
                            applyWebSettings = turn == 1,
                            history = mainHistory.toList(),
                            sessionId = session.id,
                            cwd = effectiveDir,
                            cliSessionId = session.cliSessionId,
                            effort = session.selectedEffort,
                            skipPermissions = session.skipPermissions,
                            wikiTools = !isWebMain && com.mbta.app.data.AppPrefs.isWikiRagEnabled(context) &&
                                com.mbta.app.chat.WikiLookup.hasNativeTools(effectiveMainConn),
                        ),
                        object : AgentListener {
                            override fun onPartial(text: String) {
                                // 메인이 쓰는 중인 답변을 실시간으로 대답창에 표시 (지침 블록은 숨김)
                                val shown = live(com.mbta.app.orch.ConductorProtocol.hideBlock(text)).ifBlank { "⏳ 메인이 작업을 판단하는 중..." }
                                setPlaceholder(shown)
                            }

                            override fun onQuestion(json: String?) {
                                if (json == null) webQuestionMap.remove(session.id) else webQuestionMap[session.id] = json
                            }

                            override fun onProgress(lines: List<String>) {
                                if (lines.isNotEmpty()) setPlaceholder(live("⏳ 작업 진행 로그:\n" + lines.joinToString("\n")))
                            }

                            override fun onNotice(message: String, long: Boolean) = showToast(message, long)
                        }
                    )
                    // 답이 정상적으로 돌아왔으면 되받을 번호는 비움 (취소·앱 종료로 여기까지 못 오면 남아서 다시 열 때 이어받음)
                    if (mainRequestId.isNotBlank()) sessionRepo.updateSession(session.id) { it.copy(pendingRequestId = "") }
                    recordUsage(effectiveMainConn, reply)
                    totalInTok += reply.inputTokens
                    totalOutTok += reply.outputTokens
                    orchSwitchWarns.addAll(reply.warnings)
                    if (isWebMain) {
                        // 앱을 다시 켜도 메인 대화를 이어가도록 대화 주소 저장
                        reply.conversationUrl?.let { url ->
                            sessionRepo.update { list -> list.map { sx -> if (sx.id == session.id) sx.copy(webConversationUrl = url) else sx } }
                        }
                    } else {
                        if (com.mbta.app.orch.ConductorProtocol.modelMismatch(effectiveMainConn.model, reply.servedModel)) {
                            modelWarning = "\n\n⚠️ 모델 불일치: 선택 ${effectiveMainConn.model} → 실제 ${reply.servedModel}"
                        }
                        mainHistory.add(ChatMessage(id = "rh_u_$turn", role = MessageRole.USER, content = currentPrompt))
                        mainHistory.add(ChatMessage(id = "rh_a_$turn", role = MessageRole.ASSISTANT, content = reply.text))
                    }
                    return reply.text to reply.error
                }

                val port = object : com.mbta.app.orch.ConductorPort {
                    override suspend fun askMain(prompt: String, shownSoFar: String) = askMainConn(prompt, shownSoFar)

                    override fun canRunConcurrently(subId: String): Boolean {
                        val cfg = subConfigs.find { it.id == subId } ?: return false
                        // 웹 서브는 안정성 확인 전까지 하나씩 실행
                        return enabledConnections.find { it.id == cfg.connectionId }?.usesHiddenWebBridge() == false
                    }

                    override fun showProgress(text: String) = setPlaceholder(text)

                    override suspend fun runSub(
                        task: com.mbta.app.orch.SubTask,
                        dependencies: List<com.mbta.app.orch.SubResult>,
                        round: Int
                    ): com.mbta.app.orch.SubResult {
                        val now = sessions.find { it.id == session.id } ?: session
                        val cfg = now.subAgents.find { it.id == task.id }
                            ?: return com.mbta.app.orch.SubResult(task.id, false, "서브 설정이 없습니다.")
                        val def = subDefs.first { it.id == task.id }
                        val subConn = enabledConnections.find { it.id == cfg.connectionId }
                        val prompt = com.mbta.app.orch.ConductorProtocol.subPrompt(def, task, dependencies, !cfg.started, projectContext)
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
                        sessionRepo.update { list ->
                            list.map { s ->
                                if (s.id == session.id) s.copy(subagentRuns = s.subagentRuns + run) else s
                            }
                        }
                        val finished = coroutineScope {
                            // 상단 표시에서 이 서브만 중단할 수 있게 개별 작업으로 실행
                            val d = async { runSingleSubagent(now, task.id, effectiveDir, run) }
                            subagentJobsMap[run.id] = d
                            try {
                                d.await()
                            } catch (ce: CancellationException) {
                                kotlin.coroutines.coroutineContext.ensureActive()
                                run.copy(status = "cancelled", output = "중단했습니다(사용자 중단 또는 시간 초과).")
                            }
                        }
                        return com.mbta.app.orch.SubResult(task.id, finished.status == "done", finished.output)
                    }
                }

                val outcome = com.mbta.app.orch.Conductor(subConfigs.map { it.id }.toSet(), maxRounds, port, subTimeoutMs = 20 * 60_000L, subRetries = 1, totalBudgetMs = 90 * 60_000L).run(firstPrompt)

                activeJobs.remove(session.id)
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
                sessionRepo.update { list ->
                    list.map { s ->
                        if (s.id == session.id) {
                            s.copy(messages = s.messages.map { m -> if (m.id == placeholderId) finalMsg else m })
                        } else s
                    }
                }
                sendingMap[session.id] = false
                if (activeSessionId != session.id) unreadDoneSessions[session.id] = true
                val outcomeError = outcome.error
                if (outcomeError == null) {
                    onNotifyEvent(session.id, "✅ ${conn.labelIn(connections)} 오케스트레이션 완료", finalMsg.content.take(140), false, emptyList())
                } else {
                    onNotifyEvent(session.id, "❌ ${conn.labelIn(connections)} 오케스트레이션 오류", outcomeError.take(140), true, listOf("Keep going"))
                }
                val q = queuedPromptsMap[session.id].orEmpty()
                if (q.isNotEmpty()) {
                    val nextPrompt = q.first()
                    queuedPromptsMap[session.id] = q.drop(1)
                    val latest = sessions.find { it.id == session.id }
                    if (latest != null) chatRunner.send(latest, conn, nextPrompt)
                }
            } catch (_: CancellationException) {
                activeJobs.remove(session.id)
                sendingMap[session.id] = false
            }
        }
        activeJobs[session.id] = orchJob
    }

    var isAppForegroundState by remember { mutableStateOf(true) }

    // 일반 대화 러너가 화면 값·안드로이드 기능을 읽는 통로 (값은 호출 시점의 최신 값)
    val chatEnv = object : ChatEnv {
        override fun connectionList(): List<AiConnection> = connections
        override fun enabledConnections(): List<AiConnection> = connections.filter { it.enabled }
        override fun projectFor(session: AgentSession): Project = projectOf(session)
        override fun projectContextOn(): Boolean = useProjectContext
        override fun currentActiveSessionId(): String = activeSessionId
        override fun isAppForeground(): Boolean = isAppForegroundState
        override fun toast(message: String, long: Boolean) = showToast(message, long)
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) =
            onNotifyEvent(sessionId, title, body, isUrgent, actions)
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) = recordUsage(conn, reply)
        override fun cancelWebRequest(key: String) = gateway.cancelWebRequest(key)
        override suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean =
            gateway.insertWhileAnswering(key, kind, text)
        override suspend fun cancelBridgeSession(sessionId: String) {
            GitBridgeClient.cancelSession(sessionId)
        }
        override fun startOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String) =
            runOrchestration(session, conn, textRaw, text)
        override suspend fun fetchProjectRules(cwd: String): String =
            GitBridgeClient.fetchProjectRules(cwd)
        override fun wikiRagOn(): Boolean = com.mbta.app.data.AppPrefs.isWikiRagEnabled(context)
        override suspend fun wikiContext(query: String, workDir: String, sessionId: String, explicit: Boolean): String =
            if (wikiRagOn()) GitBridgeClient.fetchWikiContext(query, workDir.trimEnd('/').substringAfterLast('/'), sessionId, explicit) else ""
    }
    chatRunner = ChatRunner(sessionRepo, chatState, gateway, scope, chatEnv)

    fun compactSession(sessionId: String) {
        if (sendingMap[sessionId] == true) return
        val sess = sessions.find { it.id == sessionId } ?: return
        val activeCount = sess.messages.count { !it.id.startsWith(com.mbta.app.model.IMPORTED_ID_PREFIX) }
        if (activeCount <= 3) {
            showToast("압축할 이전 대화가 부족합니다", false)
            return
        }
        val conn = enabledConnections.find { it.id == sess.connectionId } ?: enabledConnections.firstOrNull()
        if (conn == null) {
            val compacted = com.mbta.app.chat.ContextCompaction.compactMessages(sess.messages)
            sessionRepo.update { list ->
                list.map { s -> if (s.id != sessionId) s else s.copy(messages = compacted, webConversationUrl = "", cliSessionId = "") }
            }
            return
        }
        sendingMap[sessionId] = true
        compactingMap[sessionId] = System.currentTimeMillis()
        scope.launch {
            try {
                val prompt = com.mbta.app.chat.ContextCompaction.buildSummarizePrompt(sess.messages)
                val modelFinal = com.mbta.app.model.modelWithEffort(sess.selectedModel, sess.selectedEffort, availableModelsFor(conn))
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
                            cwd = sess.worktreePath.ifBlank { projectOf(sess).workDir },
                            effort = sess.selectedEffort,
                            skipPermissions = true
                        ),
                        object : AgentListener {
                            override fun onNotice(message: String, long: Boolean) = showToast(message, long)
                        }
                    )
                }.getOrNull()
                val aiText = if (reply != null && reply.error == null && reply.text.isNotBlank()) reply.text.trim() else null
                val latest = sessions.find { it.id == sessionId } ?: sess
                val compacted = com.mbta.app.chat.ContextCompaction.applySummary(latest.messages, aiText)
                sessionRepo.update { list ->
                    list.map { s ->
                        if (s.id != sessionId) s else s.copy(
                            messages = compacted,
                            webConversationUrl = "",
                            cliSessionId = ""
                        )
                    }
                }
                // 완료 팝업은 띄우지 않음(알림 줄이 닫히는 것으로 충분). 실패는 알려야 하므로 유지
                if (aiText == null) showToast("AI 요약 실패 — 로컬 압축으로 대체했습니다", true)
            } finally {
                sendingMap[sessionId] = false
                compactingMap.remove(sessionId)
            }
        }
    }

    val handoffEnv = object : HandoffEnv {
        override suspend fun gitSnapshot(dir: String): String {
            val st = GitBridgeClient.fetchStatus(dir)
            if (!st.isGit) return ""
            return buildString {
                append("[현재 Git 상태]\n")
                if (st.branch.isNotBlank()) append("- 브랜치: ${st.branch}\n")
                if (st.files.isNotEmpty()) append("- 변경 파일:\n").append(st.files.take(20).joinToString("\n")).append("\n")
                if (st.diff.isNotBlank()) append("- 최근 Diff 요약:\n").append(st.diff.take(1500)).append("\n")
            }
        }
        override fun releaseWeb(key: String) {
            webHost.releaseWebView(key)
            forgetWebApplied(key)
        }
        override fun onDelivering(sourceId: String, targetId: String) {
            // 기다리는 동안 다른 세션으로 옮겼으면 화면은 그대로 둠
            if (activeSessionId == sourceId) {
                activeSessionId = targetId
                store.saveActiveSessionId(targetId)
            }
        }
        override fun onSummaryFailed(request: HandoffRequest, failed: AiConnection?, reason: String) {
            handoffFailure = Triple(request, failed, reason)
            chatEnv.notifyEvent(request.sessionId, "❌ 인수인계 요약 실패", reason.take(140), true, emptyList())
        }
    }
    val handoffRunner = HandoffRunner(sessionRepo, chatState, gateway, scope, chatRunner, chatEnv, handoffEnv)

    // 앱을 다시 켰을 때 브릿지에서 돌고 있던(또는 끝난) 작업에 다시 붙음. 새로 보내지 않으므로 같은 글이 두 번 실행되지 않음
    // 앱을 켜거나 백그라운드에서 돌아올 때마다 올라가는 횟수 (아래 되받기·새로고침이 이 값으로 다시 돎)
    var returnCount by remember { mutableIntStateOf(0) }
    // 연결 목록이 늦게 준비되는 경우가 있어 처음 한 번만이 아니라 연결이 준비될 때와 앱이 앞으로 돌아올 때마다 다시 시도함
    // (이미 붙었거나 전송 중인 세션은 reattach 가 알아서 건너뜀). 예전에는 세션을 눌러야 붙었음
    LaunchedEffect(returnCount, connections.size) {
        val pending = sessions.filter { it.pendingRequestId.isNotBlank() }
        var attached = 0
        for (sess in pending) {
            val conn = connections.find { it.id == sess.connectionId && it.enabled }
            if (conn != null) { chatRunner.reattach(sess, conn); attached++ }
        }
        android.util.Log.i("MbtARefresh", "되받기: 대기 ${pending.size}개 중 ${attached}개 시도 (연결 ${connections.size}개, 복귀 $returnCount)")
    }

    // 재접속이 일시 실패해 요청 ID 가 남은 세션은 열 때마다 다시 붙음 (이미 붙는 중이면 무시)
    LaunchedEffect(activeSessionId) {
        val sess = sessions.find { it.id == activeSessionId && it.pendingRequestId.isNotBlank() } ?: return@LaunchedEffect
        val conn = connections.find { it.id == sess.connectionId && it.enabled } ?: return@LaunchedEffect
        chatRunner.reattach(sess, conn)
    }

    /** 세션 전달 중이면 새 세션 창이 받을 세션을 고르는 창이 됨 */
    var pendingTransfer by remember { mutableStateOf<PendingTransfer?>(null) }

    fun openTransfer(source: AgentSession) {
        pendingTransfer = PendingTransfer(source.id, includeGit = source.worktreePath.ifBlank { projectOf(source).workDir }.isNotBlank())
        showNewSessionDialog = true
    }

    fun deliverHandoff(transfer: PendingTransfer, targetId: String) {
        handoffRunner.start(
            HandoffRequest(transfer.sourceId, targetId, transfer.smartSummary, transfer.includeGit, transfer.autoSend)
        )
    }

    /** 새로 만든 세션을 보여줌. 세션 전달이면 원래 화면에서 요약을 진행하고 전달할 때 옮겨 감 */
    fun openCreated(session: AgentSession, transfer: PendingTransfer?) {
        if (transfer == null) {
            activeSessionId = session.id
            store.saveActiveSessionId(session.id)
        } else deliverHandoff(transfer, session.id)
    }

    fun deleteSession(session: AgentSession) {
        val releasedKey = com.mbta.app.model.webSessionKey(session.connectionId.orEmpty(), session.id)
        webHost.releaseWebView(releasedKey)
        forgetWebApplied(releasedKey)
        releaseSubViews(session)
        val remainingInProject = validProjectSessions.filterNot { it.id == session.id }
        sessionRepo.updateUnsaved { list -> list.filterNot { it.id == session.id } }
        if (activeSessionId == session.id) {
            activeSessionId = remainingInProject.firstOrNull()?.id ?: ""
            store.saveActiveSessionId(activeSessionId)
        }
        sessionRepo.save()
    }

    fun clearSessionMessages(session: AgentSession) {
        forgetWebApplied(com.mbta.app.model.webSessionKey(session.connectionId.orEmpty(), session.id))
        sessionRepo.update { list -> list.map { if (it.id == session.id) it.copy(webConversationUrl = "", messages = emptyList()) else it } }
    }

    // 모델·effort 는 여기서 저장만 하고, 웹 화면에는 다음 명령을 보내기 직전에 적용 (AgentGateway)
    fun selectModelForSession(session: AgentSession, conn: AiConnection, model: String) {
        sessionRepo.update { list -> list.map { if (it.id == session.id) it.copy(selectedModel = model) else it } }
    }

    fun selectEffortForSession(session: AgentSession, conn: AiConnection, effort: String) {
        val curModel = session.selectedModel.ifBlank { conn.model.ifBlank { com.mbta.app.model.defaultModelFor(conn) } }
        val hasParen = com.mbta.app.model.extractParenEffort(curModel).isNotBlank()
        val updatedModel = if (hasParen) {
            "${com.mbta.app.model.stripParenEffort(curModel)} ($effort)"
        } else {
            session.selectedModel
        }
        sessionRepo.update { list ->
            list.map {
                if (it.id == session.id) it.copy(selectedModel = updatedModel, selectedEffort = effort) else it
            }
        }
    }

    fun renameSession(session: AgentSession, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        sessionRepo.update { list -> list.map { if (it.id == session.id) it.copy(title = trimmed) else it } }
    }

    fun toggleSkipPermissions(session: AgentSession) {
        sessionRepo.update { list ->
            list.map { s ->
                if (s.id == session.id) s.copy(skipPermissions = !s.skipPermissions) else s
            }
        }
    }

    fun attachOrchestrationToSession(
        session: AgentSession,
        enabled: Boolean,
        subs: List<SubAgentConfig>,
        maxRounds: Int,
        sensitivity: String = "medium"
    ) {
        val current = sessions.find { it.id == session.id } ?: return
        val existing = current.effectiveSubAgents()
        // 설정 창을 열어둔 사이에 이어진 대화 정보는 지금 저장된 값을 유지
        val merged = subs.map { n ->
            val old = existing.find { it.uid == n.uid }
            if (old == null) n else old.copy(model = n.model, effort = n.effort, role = n.role)
        }
        existing.filter { old -> !enabled || merged.none { it.uid == old.uid } }.forEach { old ->
            val key = subWebKey(session.id, old)
            webHost.releaseWebView(key)
            forgetWebApplied(key)
        }
        sessionRepo.update { list ->
            list.map { s ->
                if (s.id == session.id) {
                    s.copy(
                        isOrchestration = enabled,
                        subAgents = if (enabled) merged else emptyList(),
                        subConnectionId = if (enabled) merged.firstOrNull()?.connectionId else null,
                        subModel = "",
                        subEffort = "",
                        maxDelegationRounds = maxRounds.coerceIn(1, 6),
                        subagentSensitivity = sensitivity.ifBlank { "medium" }
                    )
                } else s
            }
        }
    }

    /** 알림을 눌렀을 때: 그 세션을 열고, 알림 버튼 답이 있으면 바로 보냄 */
    fun applyNotificationAction(targetSid: String, replyText: String?) {
        val targetSess = sessions.find { it.id == targetSid } ?: return
        if (targetSess.projectId != activeProjectId) {
            activeProjectId = targetSess.projectId
            store.saveActiveProjectId(targetSess.projectId)
        }
        activeSessionId = targetSess.id
        store.saveActiveSessionId(targetSess.id)
        unreadDoneSessions.remove(targetSess.id)
        if (replyText.isNullOrBlank()) return
        val targetConn = connections.find { it.id == targetSess.connectionId } ?: return
        val isPermChoice = replyText in setOf("허용", "허용 안 함", "항상 허용", "거부")
        if (isPermChoice && targetConn.usesHiddenWebBridge()) {
            gateway.clickWebActionButton(com.mbta.app.model.webSessionKey(targetConn.id, targetSess.id), replyText) { clicked ->
                if (!clicked) chatRunner.send(targetSess, targetConn, replyText)
            }
        } else {
            chatRunner.send(targetSess, targetConn, replyText)
        }
    }

    // 앱이 이미 떠 있을 때는 화면이 앞으로 오기를 기다리지 않고 알림 버튼 답을 바로 처리 (화면이 멈춰 있으면 화면을 열 때까지 안 보내지던 문제)
    DisposableEffect(Unit) {
        NotificationActionBridge.handler = ::applyNotificationAction
        onDispose { NotificationActionBridge.handler = null }
    }

    // 앱이 꺼져 있다가 알림으로 시작된 경우: 시작 인텐트에 담긴 값을 처리
    LaunchedEffect(pendingNotifSessionId, pendingNotifReply) {
        val targetSid = pendingNotifSessionId ?: return@LaunchedEffect
        val replyPair = pendingNotifReply
        applyNotificationAction(targetSid, replyPair?.takeIf { it.first == targetSid }?.second)
        onConsumeNotifAction()
    }

    /** 웹·CLI 에서 읽은 대화를 앱의 세션에 반영 */
    fun applyFetched(sessionId: String, raw: List<ChatMessage>) {
        // 중지·실패한 인수인계 요약의 요청과 답은 앱 대화에 가져오지 않음
        val fetched = HandoffText.withoutSummaryExchange(raw)
        if (sendingMap[sessionId] == true) return
        val latest = sessions.find { it.id == sessionId } ?: return
        val merged = RemoteMerge.merge(latest.messages, fetched) ?: return
        sessionRepo.update { list -> list.map { if (it.id == sessionId) it.copy(messages = merged) else it } }
    }

    val lastRefreshAtMap = remember { mutableStateMapOf<String, Long>() }
    fun refreshSessionFromRemote(sess: AgentSession) {
        fun skip(why: String) { android.util.Log.i("MbtARefresh", "건너뜀 ${sess.title.take(12)}(${sess.id.takeLast(6)}): $why") }
        if (sendingMap[sess.id] == true) return skip("전송 중")
        val now = System.currentTimeMillis()
        val prev = lastRefreshAtMap[sess.id] ?: 0L
        if (now - prev < 3000L) return skip("3초 안에 이미 함")
        lastRefreshAtMap[sess.id] = now

        val conn = connections.find { it.id == sess.connectionId } ?: return skip("연결 없음")
        android.util.Log.i("MbtARefresh", "새로고침 ${sess.title.take(12)}(${sess.id.takeLast(6)}) ${if (conn.usesHiddenWebBridge()) "웹" else "브릿지"} cli=${sess.cliSessionId.isNotBlank()} url=${sess.webConversationUrl.isNotBlank()}")
        val mergeFetched: (List<ChatMessage>) -> Unit = { applyFetched(sess.id, it) }
        if (conn.usesHiddenWebBridge()) {
            val liveUrl = headlessWebBridge.queries.currentUrl(com.mbta.app.model.webSessionKey(conn.id, sess.id)).orEmpty()
            val targetUrl = sess.webConversationUrl.ifBlank {
                if (isSavableConversationUrl(liveUrl, conn.endpointUrl)) liveUrl else ""
            }
            if (targetUrl.isNotBlank()) {
                if (sess.webConversationUrl.isBlank()) {
                    sessionRepo.update { list -> list.map { if (it.id == sess.id) it.copy(webConversationUrl = targetUrl) else it } }
                }
                headlessWebBridge.queries.fetchWebSessionMessages(
                    key = com.mbta.app.model.webSessionKey(conn.id, sess.id),
                    kind = conn.kind,
                    url = targetUrl,
                    agentName = conn.labelIn(connections),
                    forceReload = true,
                    onResult = mergeFetched
                )
            }
        } else if (!conn.usesHiddenWebBridge() && sess.cliSessionId.isNotBlank()) {
            val bridgeKind = conn.bridgeKind()
            scope.launch {
                mergeFetched(GitBridgeClient.fetchSessionMessages(bridgeKind, sess.cliSessionId, conn.name))
            }
        }
    }

    // 앱을 켜거나 백그라운드에서 돌아오면 종료되지 않은 모든 열려 있는 세션을 바로 리프레시
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var stoppedAt = 0L
        var first = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                isAppForegroundState = false
                stoppedAt = System.currentTimeMillis()
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                isAppForegroundState = true
                webHost.restartStallClocks()
                if (first || stoppedAt > 0L) returnCount++
                first = false
                stoppedAt = 0L
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(returnCount) {
        if (returnCount == 0) return@LaunchedEffect
        // 화면과 숨은 웹 창을 붙인 뒤에, 보고 있는 세션 우선 + 종료되지 않은 다른 모든 세션 바로 리프레시
        kotlinx.coroutines.delay(500L)
        val priority = listOfNotNull(primarySession, secondarySession.takeIf { splitMode != SplitMode.SINGLE })
        val allOpen = (priority + sessions).distinctBy { it.id }
            .filter { sendingMap[it.id] != true }
        android.util.Log.i("MbtARefresh", "앱 켬/복귀: 세션 ${sessions.size}개 중 ${allOpen.size}개 새로고침 시작")
        // 웹 세션은 새로고침마다 숨은 창을 만들므로 한꺼번에 열지 않고 하나씩 간격을 두고 함 (보고 있는 세션이 먼저)
        allOpen.forEach {
            refreshSessionFromRemote(it)
            kotlinx.coroutines.delay(400L)
        }
    }

    // 알림 등으로 세션에 들어왔을 때 답이 아직 안 와 있으면(답 이어받는 중이거나 내 글이 마지막) 기다리지 않고 바로 다시 읽음
    LaunchedEffect(activeSessionId) {
        val sess = sessions.find { it.id == activeSessionId } ?: return@LaunchedEffect
        if (sendingMap[sess.id] == true) return@LaunchedEffect
        val last = sess.messages.lastOrNull() ?: return@LaunchedEffect
        val unanswered = last.role == com.mbta.app.model.MessageRole.USER || com.mbta.app.model.InterruptedMessages.isChecking(last)
        if (unanswered) refreshSessionFromRemote(sess)
    }

    /** 보고 있는 세션의 대화를 새로고침 없이 한 번 확인 */
    suspend fun pollSession(sess: AgentSession) {
        // 웹의 작업 상태는 앱이 보낸 요청이 아니어도(앱 재시작, 다른 곳에서 시작) 보여줌
        connections.find { it.id == sess.connectionId }?.takeIf { it.enabled && it.usesHiddenWebBridge() }?.let { webConn ->
            val activity = kotlinx.coroutines.withTimeoutOrNull(2000L) {
                kotlinx.coroutines.suspendCancellableCoroutine<String?> { done ->
                    headlessWebBridge.queries.readWebActivity(com.mbta.app.model.webSessionKey(webConn.id, sess.id)) { if (done.isActive) done.resumeWith(Result.success(it)) }
                }
            }
            if (activity == null) webActivityMap.remove(sess.id) else webActivityMap[sess.id] = activity
        }
        if (sendingMap[sess.id] == true) return // 보내는 동안의 질문·답은 전송 쪽이 읽음
        val conn = connections.find { it.id == sess.connectionId }?.takeIf { it.enabled } ?: return
        // 질문 카드는 앱을 다시 켰거나 다른 곳에서 시작한 답에서도 떠 있을 수 있어 보는 동안 계속 읽음
        if (conn.kind == ConnectionKind.REMOTE_WEB) {
            val webKey = com.mbta.app.model.webSessionKey(conn.id, sess.id)
            if (headlessWebBridge.queries.currentUrl(webKey) != null) {
                val card = gateway.pendingQuestion(webKey)
                if (sendingMap[sess.id] != true) chatRunner.onWebQuestion(sess.id, card)
            }
        }
        // 오케스트레이션은 웹의 글(서브에 보낸 지시 등)이 앱 대화와 달라 가져오지 않음
        if (sess.isOrchestration || sess.subagentRuns.isNotEmpty()) return
        if (conn.usesHiddenWebBridge()) {
            if (sess.webConversationUrl.isBlank()) return
            val key = com.mbta.app.model.webSessionKey(conn.id, sess.id)
            // 창이 아직 없으면 한 번 열어서 읽고, 다음부터는 열린 화면을 확인
            if (headlessWebBridge.queries.currentUrl(key) == null) {
                refreshSessionFromRemote(sess)
                return
            }
            // 답 이어받는 중이면 열린 화면만 읽어서는 멈춘 화면을 벗어나지 못하므로 10초마다 새로고침해서 읽음
            val checking = sessions.find { it.id == sess.id }?.messages?.lastOrNull()
                ?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } == true
            if (checking && System.currentTimeMillis() - (lastRefreshAtMap[sess.id] ?: 0L) >= 10_000L) {
                refreshSessionFromRemote(sess)
                return
            }
            val fetched = kotlinx.coroutines.withTimeoutOrNull(5000L) {
                kotlinx.coroutines.suspendCancellableCoroutine<List<ChatMessage>> { done ->
                    headlessWebBridge.queries.fetchWebSessionMessages(
                        key = key,
                        kind = conn.kind,
                        url = sess.webConversationUrl,
                        agentName = conn.labelIn(connections),
                        passive = true,
                        onResult = { if (done.isActive) done.resumeWith(Result.success(it)) }
                    )
                }
            }
            if (!fetched.isNullOrEmpty()) applyFetched(sess.id, fetched)
            // 화면에서 확인했는데도 답을 못 받았고 웹 작업도 끝났다면 그때 오류(!)로 확정
            val afterWeb = sessions.find { it.id == sess.id }
            val lastWeb = afterWeb?.messages?.lastOrNull()
            if (lastWeb != null && com.mbta.app.model.InterruptedMessages.isChecking(lastWeb) && webActivityMap[sess.id] == null) {
                sessionRepo.update { list ->
                    list.map { s ->
                        if (s.id != sess.id) s else s.copy(
                            messages = s.messages.map { m ->
                                if (m.id == lastWeb.id) m.copy(content = "⚠️ 응답을 받지 못했습니다. 다시 시도해 주세요.", isError = true) else m
                            }
                        )
                    }
                }
            }
        } else if (sess.cliSessionId.isNotBlank()) {
            val bridgeKind = conn.bridgeKind()
            applyFetched(sess.id, GitBridgeClient.fetchSessionMessages(bridgeKind, sess.cliSessionId, conn.name))
            val afterCli = sessions.find { it.id == sess.id }
            val lastCli = afterCli?.messages?.lastOrNull()
            if (lastCli != null && com.mbta.app.model.InterruptedMessages.isChecking(lastCli)) {
                val stillRunning = gateway.isBridgeRunning(sess.id)
                if (!stillRunning) {
                    sessionRepo.update { list ->
                        list.map { s ->
                            if (s.id != sess.id) s else s.copy(
                                messages = s.messages.map { m ->
                                    if (m.id == lastCli.id) m.copy(content = "⚠️ 응답을 받지 못했습니다. 다시 시도해 주세요.", isError = true) else m
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // 대기열이 있는 웹 세션은 앱이 화면에 없어도 답이 끝나는 것을 빨리 알아야 바로 다음 글을 보냄
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow {
            sessions.mapNotNull { s ->
                val conn = connections.find { it.id == s.connectionId }
                if (conn != null && conn.usesHiddenWebBridge() && queuedPromptsMap[s.id].orEmpty().isNotEmpty())
                    com.mbta.app.model.webSessionKey(conn.id, s.id) else null
            }.toSet()
        }.collect { fastKeys ->
            sessions.forEach { s ->
                val conn = connections.find { it.id == s.connectionId } ?: return@forEach
                if (conn.usesHiddenWebBridge()) {
                    val key = com.mbta.app.model.webSessionKey(conn.id, s.id)
                    webHost.setFastCheck(key, key in fastKeys)
                }
            }
        }
    }

    // 로컬 브릿지 연결의 한도는 시작할 때 한 번만 읽으면 그때 브릿지가 꺼져 있었을 때 영영 비므로, 보는 동안 주기적으로 읽음
    LaunchedEffect(lifecycleOwner, enabledConnections.size) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                enabledConnections.filter { it.kind == ConnectionKind.REMOTE_CONTROL }
                    .forEach { refreshQuotaForConnection(it, force = false) }
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }

    // 앱이 화면에 있고 세션이 보이는 동안 확인 (작업 중이면 1.5초, 유휴 시 4초로 배터리 절감)
    val pollViewed by rememberUpdatedState<suspend () -> Long> {
        val visible = if (!showSettings && loginConnection == null) {
            listOfNotNull(primarySession, secondarySession.takeIf { splitMode != SplitMode.SINGLE })
                .distinctBy { it.id }
        } else emptyList()
        visible.forEach { pollSession(it) }
        val active = visible.any { sendingMap[it.id] == true || webActivityMap.containsKey(it.id) }
        if (active) 1500L else 4000L
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var nextDelay = 1500L
            while (true) {
                kotlinx.coroutines.delay(nextDelay)
                nextDelay = pollViewed()
            }
        }
    }

    fun retryLastInSession(session: AgentSession, conn: AiConnection) {
        val lastUserIdx = session.messages.indexOfLast { it.role == MessageRole.USER }
        if (lastUserIdx == -1) return
        val lastPrompt = session.messages[lastUserIdx].content
        val trimmed = session.messages.take(lastUserIdx)
        val cleaned = session.copy(messages = trimmed)
        sessionRepo.update { list -> list.map { if (it.id == session.id) cleaned else it } }
        chatRunner.send(cleaned, conn, lastPrompt)
    }

    /** 멈춘 요청을 중지한 뒤 마지막 사용자 메시지를 다시 보냄 */
    fun retryStalledSession(session: AgentSession, conn: AiConnection) {
        val job = activeJobs[session.id]
        chatRunner.cancelSessionTask(session, conn, drainQueue = false)
        scope.launch {
            job?.join()
            // 웹의 중지 처리가 끝나기 전에 입력이 섞이지 않도록 잠시 대기
            kotlinx.coroutines.delay(1200L)
            if (sendingMap[session.id] == true) return@launch
            val latest = sessions.find { it.id == session.id } ?: return@launch
            retryLastInSession(latest, conn)
        }
    }

    fun cycleSplitMode() {
        val next = when (splitMode) {
            SplitMode.SINGLE -> SplitMode.SPLIT_VERTICAL
            SplitMode.SPLIT_VERTICAL -> SplitMode.SPLIT_HORIZONTAL
            SplitMode.SPLIT_HORIZONTAL -> SplitMode.SINGLE
        }
        splitMode = next
        store.saveSplitMode(next)
        if (next == SplitMode.SINGLE) focusedPane = 0
    }

    val isLandscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // 지금 보고 있는 세션 (설정·웹 화면이 덮고 있으면 없음) — 답변 확인 간격을 정함
    val viewedWebKeys: Set<String> = if (showSettings || loginConnection != null) emptySet() else {
        listOfNotNull(primarySession, secondarySession.takeIf { splitMode != SplitMode.SINGLE }).mapNotNull { s ->
            val c = connections.find { it.id == s.connectionId }
            if (c != null && c.enabled && c.usesHiddenWebBridge()) com.mbta.app.model.webSessionKey(c.id, s.id) else null
        }.toSet()
    }
    SideEffect {
        webHost.setViewState(viewedWebKeys, setOfNotNull(loginConnection?.let { c ->
            viewWebSession?.let { com.mbta.app.model.webSessionKey(c.id, it.id) } ?: c.id
        }))
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Layer 0: Hidden full-viewport host for active WebView bridges
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { host ->
                // 여기서는 창을 만들지 않음 (팬딩으로 닫은 창이 화면을 다시 그릴 때마다 되살아나지 않게)
                if (loginConnection == null) webHost.bindHiddenHost(host)
            }
        )

        // Layer 1: Opaque MbtA Native UI
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
            if (showSettings) {
                SettingsScreen(
                    themeMode = themeMode,
                    connections = connections,
                    customSkills = customSkills,
                    loginStatusMap = loginStatusMap,
                    onThemeModeChanged = onThemeModeChanged,
                    onSaveConnection = { saved ->
                        val exists = connections.any { it.id == saved.id }
                        connections = if (exists) {
                            connections.map { if (it.id == saved.id) saved else it }
                        } else {
                            connections + saved
                        }
                        store.saveConnections(connections)
                        if (saved.usesHiddenWebBridge() && saved.endpointUrl.isNotBlank()) {
                            webHost.navigateIfNeeded(saved.id, saved.endpointUrl)
                        }
                    },
                    onDeleteConnection = { connId ->
                        connections = connections.filterNot { it.id == connId }
                        sessionRepo.updateUnsaved { list -> list.filterNot { it.connectionId == connId } }
                        store.saveConnections(connections)
                        sessionRepo.save()
                    },
                    onSaveSkill = { saved ->
                        val exists = customSkills.any { it.id == saved.id }
                        customSkills = if (exists) {
                            customSkills.map { if (it.id == saved.id) saved else it }
                        } else {
                            customSkills + saved
                        }
                        store.saveCustomSkills(customSkills)
                    },
                    onDeleteSkill = { skillId ->
                        customSkills = customSkills.filterNot { it.id == skillId }
                        store.saveCustomSkills(customSkills)
                    },
                    onLoginConnection = { conn -> loginConnection = conn },
                    totalTokens = totalTokensAll,
                    onOpenTokenDashboard = { showTokenDashboard = true },
                    onCopyDiagnostics = {
                        val baseLogs = webDiagnostics.getLogsText()
                        val activeWebKey = primarySession?.takeIf { ps ->
                            connections.find { it.id == ps.connectionId }?.usesHiddenWebBridge() == true
                        }?.let { ps -> com.mbta.app.model.webSessionKey(ps.connectionId.orEmpty(), ps.id) }
                        val copyToClip: (String) -> Unit = { fullText ->
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("MbtA Diagnostics", fullText))
                            android.widget.Toast.makeText(context, "진단 로그가 클립보드에 복사되었습니다.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        if (activeWebKey != null) {
                            webDiagnostics.dumpDom(activeWebKey) { domDump ->
                                copyToClip("$baseLogs\n\nDOM Dump ($activeWebKey):\n$domDump")
                            }
                        } else {
                            copyToClip(baseLogs)
                        }
                    },
                    onCheckUpdate = {
                        scope.launch {
                            val info = AppUpdater.checkLatestRelease(context)
                            if (info != null) {
                                availableUpdate = info
                            } else {
                                updateStatusMsg = "최신 버전입니다."
                            }
                        }
                    },
                    onBack = { showSettings = false }
                )
            } else {
                Scaffold(
        topBar = {
            if (!isLandscape) Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(34.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clickable { showProjectMenu = true }
                                .padding(vertical = 2.dp)
                        ) {
                            Text(
                                text = activeProject.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = "프로젝트 선택",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showProjectMenu,
                            onDismissRequest = { showProjectMenu = false }
                        ) {
                            projects.forEach { proj ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            proj.name,
                                            fontWeight = if (proj.id == activeProject.id) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        activeProjectId = proj.id
                                        store.saveActiveProjectId(proj.id)
                                        val firstSess = sessions.firstOrNull { it.projectId == proj.id }
                                        if (firstSess != null) {
                                            activeSessionId = firstSess.id
                                            store.saveActiveSessionId(firstSess.id)
                                        }
                                        showProjectMenu = false
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("+ 새 프로젝트") },
                                onClick = {
                                    showProjectMenu = false
                                    showNewProjectDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("현재 프로젝트 편집") },
                                onClick = {
                                    showProjectMenu = false
                                    editingProject = activeProject
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = { showGlobalSearch = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Search, contentDescription = "통합 검색", modifier = Modifier.size(18.dp))
                    }
                    if (activeProject.workDir.isNotBlank()) {
                        IconButton(onClick = { showGitDialog = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Code, contentDescription = "Git · Diff · CI", modifier = Modifier.size(18.dp))
                        }
                    }
                    if (enabledConnections.size >= 2) {
                        IconButton(onClick = { showFanOutDialog = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.CompareArrows, contentDescription = "동시 비교", modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(onClick = { cycleSplitMode() }, modifier = Modifier.size(32.dp)) {
                        val icon = when (splitMode) {
                            SplitMode.SINGLE -> Icons.Default.ViewAgenda
                            SplitMode.SPLIT_VERTICAL -> Icons.Default.ViewStream
                            SplitMode.SPLIT_HORIZONTAL -> Icons.Default.ViewColumn
                        }
                        Icon(icon, contentDescription = "화면 분할", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { showSettings = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Settings, contentDescription = "설정", modifier = Modifier.size(18.dp))
                    }
                }

                val tabListState = rememberLazyListState()
                val tabReorder = rememberDragReorderState(
                    listState = tabListState,
                    canMove = { key -> validProjectSessions.any { it.id == key } },
                    onMove = { from, to -> sessionRepo.updateUnsaved { list -> list.moved(from, to) } }
                )
                LazyRow(
                    state = tabListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 0.dp, bottom = 2.dp)
                        .reorderContainer(tabReorder, Orientation.Horizontal) { sessionRepo.save() },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(validProjectSessions, key = { it.id }) { sess ->
                        val conn = enabledConnections.find { it.id == sess.connectionId }
                        val isSelected = if (splitMode == SplitMode.SINGLE) {
                            sess.id == primarySession?.id
                        } else {
                            sess.id == primarySession?.id || sess.id == secondarySession?.id
                        }
                        Surface(
                            modifier = Modifier.reorderItem(tabReorder, sess.id, Orientation.Horizontal),
                            onClick = {
                                unreadDoneSessions.remove(sess.id)
                                if (splitMode == SplitMode.SINGLE || focusedPane == 0) {
                                    activeSessionId = sess.id
                                    store.saveActiveSessionId(sess.id)
                                } else {
                                    secondarySessionId = sess.id
                                    store.saveSecondarySessionId(sess.id)
                                }
                                refreshSessionFromRemote(sess)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                SessionStatusBadge(sess, conn, sendingMap[sess.id] == true, unreadDoneSessions[sess.id] == true, sess.id in webQuestionMap)
                                ProviderMarkIcon(connection = conn, size = 19.dp)
                                // 이름은 만들 때(또는 바꿀 때) 한 번 정해지면 탭 순서가 바뀌어도 그대로 보여줌
                                Text(
                                    text = sess.title.trim().ifBlank { "세션" },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 100.dp)
                                )
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "세션 삭제",
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clickable { sessionPendingDelete = sess },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }
                    item {
                        IconButton(
                            onClick = { showNewSessionDialog = true },
                            modifier = Modifier.size(31.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "새 하위 세션", modifier = Modifier.size(19.dp))
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            }
        }
    ) { innerPadding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .then(if (isLandscape) Modifier.statusBarsPadding().displayCutoutPadding() else Modifier)
        ) {
        if (isLandscape) {
            LandscapeSidebar(
                projects = projects,
                activeProject = activeProject,
                sessions = validProjectSessions,
                onMoveSession = { from, to -> sessionRepo.updateUnsaved { list -> list.moved(from, to) } },
                onMoveSessionEnd = { sessionRepo.save() },
                enabledConnections = enabledConnections,
                primarySession = primarySession,
                secondarySession = secondarySession,
                splitMode = splitMode,
                sendingMap = sendingMap,
                unreadDoneSessions = unreadDoneSessions,
                webQuestionMap = webQuestionMap,
                onSelectProject = { proj ->
                    activeProjectId = proj.id
                    store.saveActiveProjectId(proj.id)
                    val firstSess = sessions.firstOrNull { it.projectId == proj.id }
                    if (firstSess != null) {
                        activeSessionId = firstSess.id
                        store.saveActiveSessionId(firstSess.id)
                    }
                },
                onNewProject = { showNewProjectDialog = true },
                onEditProject = { editingProject = activeProject },
                onSearch = { showGlobalSearch = true },
                onGit = { showGitDialog = true },
                onFanOut = { showFanOutDialog = true },
                onCycleSplit = { cycleSplitMode() },
                onSettings = { showSettings = true },
                onSelectSession = { sess ->
                    unreadDoneSessions.remove(sess.id)
                    if (splitMode == SplitMode.SINGLE || focusedPane == 0) {
                        activeSessionId = sess.id
                        store.saveActiveSessionId(sess.id)
                    } else {
                        secondarySessionId = sess.id
                        store.saveSecondarySessionId(sess.id)
                    }
                    refreshSessionFromRemote(sess)
                },
                onDeleteSession = { sessionPendingDelete = it },
                onNewSession = { showNewSessionDialog = true },
                onSelectModel = { sess, conn, m -> selectModelForSession(sess, conn, m) },
                onSelectEffort = { sess, conn, ef -> selectEffortForSession(sess, conn, ef) }
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            if (primarySession == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (enabledConnections.isEmpty()) {
                                Text("등록된 AI 연결이 없습니다", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    text = "설정에서 AI를 연결해 주세요.",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = { showSettings = true }) {
                                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text("연결 설정 열기")
                                }
                            } else {
                                Text("열려 있는 세션이 없습니다", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    text = "AI를 골라 새 세션 만들기",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = { showNewSessionDialog = true }) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text("새 세션 만들기")
                                }
                            }
                        }
                    }
                }
            } else {
            val primaryConn = enabledConnections.find { it.id == primarySession.connectionId }
            val secondaryConn = secondarySession?.let { s -> enabledConnections.find { it.id == s.connectionId } }

            when (splitMode) {
                SplitMode.SINGLE -> {
                    SessionPane(
                        drafts = sessionDrafts,
                        showModelControls = !isLandscape,
                        project = activeProject,
                        session = primarySession,
                        connection = primaryConn,
                        enabledConnections = enabledConnections,
                        customSkills = customSkills,
                        useProjectContext = useProjectContext,
                        tokenUsage = primaryConn?.let { tokenUsageMap[it.id] },
                        isLoggedIn = primaryConn?.let { loginStatusMap[it.id] == true } ?: false,
                        isSending = sendingMap[primarySession.id] == true,
                        isFocused = true,
                        showFocusBorder = false,
                        onFocus = { focusedPane = 0 },
                        onToggleProjectContext = { useProjectContext = !useProjectContext },
                        onSendMessage = { text ->
                            if (primaryConn != null) chatRunner.send(primarySession, primaryConn, text)
                        },
                        onSendNow = { text ->
                            if (primaryConn != null) chatRunner.sendNow(primarySession, primaryConn, text)
                        },
                        onRetryLast = {
                            if (primaryConn != null) retryLastInSession(primarySession, primaryConn)
                        },
                        onClearSession = { clearSessionMessages(primarySession) },
                        onShareMarkdown = { shareSessionAsMarkdown(context, activeProject, primarySession) },
                        onSelectModel = { model ->
                            if (primaryConn != null) selectModelForSession(primarySession, primaryConn, model)
                        },
                        onSelectEffort = { ef ->
                            if (primaryConn != null) selectEffortForSession(primarySession, primaryConn, ef)
                        },
                        onHandoff = { openTransfer(primarySession) },
                        onDeleteSession = { deleteSession(primarySession) },
                        onOpenTokenDashboard = { showTokenDashboard = true },
                        onOpenSettings = { showSettings = true },
                        onLoginConnection = { conn -> loginConnection = conn },
                        onViewWeb = { conn -> viewWebSession = primarySession; loginConnection = conn },
                        webQueries = webQueries,
                        webHost = webHost,
                        gateway = gateway,
                        queuedMessages = queuedPromptsMap[primarySession.id].orEmpty(),
                        webQuestion = webQuestionMap[primarySession.id],
                        webActivity = webActivityMap[primarySession.id],
                        onWebQuestionClosed = { chatRunner.onWebQuestion(primarySession.id, null) },
                        onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == primarySession.id) it.copy(webConversationUrl = url) else it } } },
                        onCancelSending = { if (primaryConn != null) chatRunner.cancelSessionTask(primarySession, primaryConn) },
                        onRetryStalled = { if (primaryConn != null) retryStalledSession(primarySession, primaryConn) },
                        onRemoveQueued = { idx ->
                            val cur = queuedPromptsMap[primarySession.id].orEmpty()
                            queuedPromptsMap[primarySession.id] = cur.filterIndexed { i, _ -> i != idx }
                        },
                        onSendQueuedNow = { idx ->
                            if (primaryConn != null) chatRunner.sendQueuedNow(primarySession, primaryConn, idx)
                        },
                        onRenameSession = { newTitle -> renameSession(primarySession, newTitle) },
                        onStopSubagent = { runId -> stopSubagentRun(primarySession.id, runId) },
                        onResetSubagents = { resetSubConversations((primarySession).id) },
                        onRetrySubagent = { runId -> retrySubagentRun(primarySession.id, runId) },
                        onMergeSubagentWorktree = { runId -> mergeSubagentWorktree(primarySession.id, runId) },
                        onRemoveSubagentWorktree = { runId -> removeSubagentWorktree(primarySession.id, runId) },
                        onCompactSession = { compactSession(primarySession.id) },
                        compactingSince = compactingMap[primarySession.id] ?: 0L,
                        onAttachOrchestration = { en, subs, maxR, sens ->
                            attachOrchestrationToSession(primarySession, en, subs, maxR, sens)
                        },
                        onToggleSkipPermissions = { toggleSkipPermissions(primarySession) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                SplitMode.SPLIT_VERTICAL -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        SessionPane(
                            drafts = sessionDrafts,
                        showModelControls = !isLandscape,
                            project = activeProject,
                            session = primarySession,
                            connection = primaryConn,
                            enabledConnections = enabledConnections,
                            customSkills = customSkills,
                            useProjectContext = useProjectContext,
                            tokenUsage = primaryConn?.let { tokenUsageMap[it.id] },
                            isLoggedIn = primaryConn?.let { loginStatusMap[it.id] == true } ?: false,
                            isSending = sendingMap[primarySession.id] == true,
                            isFocused = focusedPane == 0,
                            showFocusBorder = true,
                            onFocus = { focusedPane = 0 },
                            onToggleProjectContext = { useProjectContext = !useProjectContext },
                            onSendMessage = { text ->
                                if (primaryConn != null) chatRunner.send(primarySession, primaryConn, text)
                            },
                            onSendNow = { text ->
                                if (primaryConn != null) chatRunner.sendNow(primarySession, primaryConn, text)
                            },
                            onRetryLast = {
                                if (primaryConn != null) retryLastInSession(primarySession, primaryConn)
                            },
                            onClearSession = { clearSessionMessages(primarySession) },
                                onShareMarkdown = { shareSessionAsMarkdown(context, activeProject, primarySession) },
                            onSelectModel = { model ->
                                if (primaryConn != null) selectModelForSession(primarySession, primaryConn, model)
                            },
                            onSelectEffort = { ef ->
                                if (primaryConn != null) selectEffortForSession(primarySession, primaryConn, ef)
                            },
                            onHandoff = { openTransfer(primarySession) },
                            onDeleteSession = { deleteSession(primarySession) },
                            onOpenTokenDashboard = { showTokenDashboard = true },
                            onOpenSettings = { showSettings = true },
                            onLoginConnection = { conn -> loginConnection = conn },
                            onViewWeb = { conn -> viewWebSession = primarySession; loginConnection = conn },
                            webQueries = webQueries,
                            webHost = webHost,
                            gateway = gateway,
                            queuedMessages = queuedPromptsMap[primarySession.id].orEmpty(),
                            webQuestion = webQuestionMap[primarySession.id],
                            webActivity = webActivityMap[primarySession.id],
                            onWebQuestionClosed = { chatRunner.onWebQuestion(primarySession.id, null) },
                            onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == primarySession.id) it.copy(webConversationUrl = url) else it } } },
                            onCancelSending = { if (primaryConn != null) chatRunner.cancelSessionTask(primarySession, primaryConn) },
                            onRetryStalled = { if (primaryConn != null) retryStalledSession(primarySession, primaryConn) },
                            onRemoveQueued = { idx ->
                                val cur = queuedPromptsMap[primarySession.id].orEmpty()
                                queuedPromptsMap[primarySession.id] = cur.filterIndexed { i, _ -> i != idx }
                            },
                            onSendQueuedNow = { idx ->
                                if (primaryConn != null) chatRunner.sendQueuedNow(primarySession, primaryConn, idx)
                            },
                            onRenameSession = { newTitle -> renameSession(primarySession, newTitle) },
                            onStopSubagent = { runId -> stopSubagentRun(primarySession.id, runId) },
                            onResetSubagents = { resetSubConversations((primarySession).id) },
                            onRetrySubagent = { runId -> retrySubagentRun(primarySession.id, runId) },
                            onMergeSubagentWorktree = { runId -> mergeSubagentWorktree(primarySession.id, runId) },
                            onRemoveSubagentWorktree = { runId -> removeSubagentWorktree(primarySession.id, runId) },
                            onCompactSession = { compactSession(primarySession.id) },
                            compactingSince = compactingMap[primarySession.id] ?: 0L,
                            onAttachOrchestration = { en, subs, maxR, sens ->
                                attachOrchestrationToSession(primarySession, en, subs, maxR, sens)
                            },
                            onToggleSkipPermissions = { toggleSkipPermissions(primarySession) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outline)
                        SessionPane(
                            drafts = sessionDrafts,
                        showModelControls = !isLandscape,
                            project = activeProject,
                            session = secondarySession ?: primarySession,
                            connection = secondaryConn,
                            enabledConnections = enabledConnections,
                            customSkills = customSkills,
                            useProjectContext = useProjectContext,
                            tokenUsage = secondaryConn?.let { tokenUsageMap[it.id] },
                            isLoggedIn = secondaryConn?.let { loginStatusMap[it.id] == true } ?: false,
                            isSending = sendingMap[(secondarySession ?: primarySession).id] == true,
                            isFocused = focusedPane == 1,
                            showFocusBorder = true,
                            onFocus = { focusedPane = 1 },
                            onToggleProjectContext = { useProjectContext = !useProjectContext },
                            onSendMessage = { text ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) chatRunner.send(targetSess, secondaryConn, text)
                            },
                            onSendNow = { text ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) chatRunner.sendNow(targetSess, secondaryConn, text)
                            },
                            onRetryLast = {
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) retryLastInSession(targetSess, secondaryConn)
                            },
                            onClearSession = { clearSessionMessages(secondarySession ?: primarySession) },
                                onShareMarkdown = { shareSessionAsMarkdown(context, activeProject, secondarySession ?: primarySession) },
                            onSelectModel = { model ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) selectModelForSession(targetSess, secondaryConn, model)
                            },
                            onSelectEffort = { ef ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) selectEffortForSession(targetSess, secondaryConn, ef)
                            },
                            onHandoff = { openTransfer(secondarySession ?: primarySession) },
                            onDeleteSession = { deleteSession(secondarySession ?: primarySession) },
                            onOpenTokenDashboard = { showTokenDashboard = true },
                            onOpenSettings = { showSettings = true },
                            onLoginConnection = { conn -> loginConnection = conn },
                            onViewWeb = { conn -> viewWebSession = (secondarySession ?: primarySession); loginConnection = conn },
                            webQueries = webQueries,
                            webHost = webHost,
                            gateway = gateway,
                            queuedMessages = queuedPromptsMap[(secondarySession ?: primarySession).id].orEmpty(),
                            webQuestion = webQuestionMap[(secondarySession ?: primarySession).id],
                            webActivity = webActivityMap[(secondarySession ?: primarySession).id],
                            onWebQuestionClosed = { chatRunner.onWebQuestion((secondarySession ?: primarySession).id, null) },
                            onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == (secondarySession ?: primarySession).id) it.copy(webConversationUrl = url) else it } } },
                            onCancelSending = { if (secondaryConn != null) chatRunner.cancelSessionTask((secondarySession ?: primarySession), secondaryConn) },
                            onRetryStalled = { if (secondaryConn != null) retryStalledSession((secondarySession ?: primarySession), secondaryConn) },
                            onRemoveQueued = { idx ->
                                val cur = queuedPromptsMap[(secondarySession ?: primarySession).id].orEmpty()
                                queuedPromptsMap[(secondarySession ?: primarySession).id] = cur.filterIndexed { i, _ -> i != idx }
                            },
                            onSendQueuedNow = { idx ->
                                if (secondaryConn != null) chatRunner.sendQueuedNow((secondarySession ?: primarySession), secondaryConn, idx)
                            },
                            onRenameSession = { newTitle -> renameSession((secondarySession ?: primarySession), newTitle) },
                            onStopSubagent = { runId -> stopSubagentRun((secondarySession ?: primarySession).id, runId) },
                            onResetSubagents = { resetSubConversations((secondarySession ?: primarySession).id) },
                            onRetrySubagent = { runId -> retrySubagentRun((secondarySession ?: primarySession).id, runId) },
                            onMergeSubagentWorktree = { runId -> mergeSubagentWorktree((secondarySession ?: primarySession).id, runId) },
                            onRemoveSubagentWorktree = { runId -> removeSubagentWorktree((secondarySession ?: primarySession).id, runId) },
                            onCompactSession = { compactSession((secondarySession ?: primarySession).id) },
                            compactingSince = compactingMap[(secondarySession ?: primarySession).id] ?: 0L,
                            onAttachOrchestration = { en, subs, maxR, sens ->
                                attachOrchestrationToSession(secondarySession ?: primarySession, en, subs, maxR, sens)
                            },
                            onToggleSkipPermissions = { toggleSkipPermissions(secondarySession ?: primarySession) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
                SplitMode.SPLIT_HORIZONTAL -> {
                    Row(modifier = Modifier.fillMaxSize()) {
                        SessionPane(
                            drafts = sessionDrafts,
                        showModelControls = !isLandscape,
                            project = activeProject,
                            session = primarySession,
                            connection = primaryConn,
                            enabledConnections = enabledConnections,
                            customSkills = customSkills,
                            useProjectContext = useProjectContext,
                            tokenUsage = primaryConn?.let { tokenUsageMap[it.id] },
                            isLoggedIn = primaryConn?.let { loginStatusMap[it.id] == true } ?: false,
                            isSending = sendingMap[primarySession.id] == true,
                            isFocused = focusedPane == 0,
                            showFocusBorder = true,
                            onFocus = { focusedPane = 0 },
                            onToggleProjectContext = { useProjectContext = !useProjectContext },
                            onSendMessage = { text ->
                                if (primaryConn != null) chatRunner.send(primarySession, primaryConn, text)
                            },
                            onSendNow = { text ->
                                if (primaryConn != null) chatRunner.sendNow(primarySession, primaryConn, text)
                            },
                            onRetryLast = {
                                if (primaryConn != null) retryLastInSession(primarySession, primaryConn)
                            },
                            onClearSession = { clearSessionMessages(primarySession) },
                                onShareMarkdown = { shareSessionAsMarkdown(context, activeProject, primarySession) },
                            onSelectModel = { model ->
                                if (primaryConn != null) selectModelForSession(primarySession, primaryConn, model)
                            },
                            onSelectEffort = { ef ->
                                if (primaryConn != null) selectEffortForSession(primarySession, primaryConn, ef)
                            },
                            onHandoff = { openTransfer(primarySession) },
                            onDeleteSession = { deleteSession(primarySession) },
                            onOpenTokenDashboard = { showTokenDashboard = true },
                            onOpenSettings = { showSettings = true },
                            onLoginConnection = { conn -> loginConnection = conn },
                            onViewWeb = { conn -> viewWebSession = primarySession; loginConnection = conn },
                            webQueries = webQueries,
                            webHost = webHost,
                            gateway = gateway,
                            queuedMessages = queuedPromptsMap[primarySession.id].orEmpty(),
                            webQuestion = webQuestionMap[primarySession.id],
                            webActivity = webActivityMap[primarySession.id],
                            onWebQuestionClosed = { chatRunner.onWebQuestion(primarySession.id, null) },
                            onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == primarySession.id) it.copy(webConversationUrl = url) else it } } },
                            onCancelSending = { if (primaryConn != null) chatRunner.cancelSessionTask(primarySession, primaryConn) },
                            onRetryStalled = { if (primaryConn != null) retryStalledSession(primarySession, primaryConn) },
                            onRemoveQueued = { idx ->
                                val cur = queuedPromptsMap[primarySession.id].orEmpty()
                                queuedPromptsMap[primarySession.id] = cur.filterIndexed { i, _ -> i != idx }
                            },
                            onSendQueuedNow = { idx ->
                                if (primaryConn != null) chatRunner.sendQueuedNow(primarySession, primaryConn, idx)
                            },
                            onRenameSession = { newTitle -> renameSession(primarySession, newTitle) },
                            onStopSubagent = { runId -> stopSubagentRun(primarySession.id, runId) },
                            onResetSubagents = { resetSubConversations((primarySession).id) },
                            onRetrySubagent = { runId -> retrySubagentRun(primarySession.id, runId) },
                            onMergeSubagentWorktree = { runId -> mergeSubagentWorktree(primarySession.id, runId) },
                            onRemoveSubagentWorktree = { runId -> removeSubagentWorktree(primarySession.id, runId) },
                            onCompactSession = { compactSession(primarySession.id) },
                            compactingSince = compactingMap[primarySession.id] ?: 0L,
                            onAttachOrchestration = { en, subs, maxR, sens ->
                                attachOrchestrationToSession(primarySession, en, subs, maxR, sens)
                            },
                            onToggleSkipPermissions = { toggleSkipPermissions(primarySession) },
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f)
                        )
                        VerticalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outline)
                        SessionPane(
                            drafts = sessionDrafts,
                        showModelControls = !isLandscape,
                            project = activeProject,
                            session = secondarySession ?: primarySession,
                            connection = secondaryConn,
                            enabledConnections = enabledConnections,
                            customSkills = customSkills,
                            useProjectContext = useProjectContext,
                            tokenUsage = secondaryConn?.let { tokenUsageMap[it.id] },
                            isLoggedIn = secondaryConn?.let { loginStatusMap[it.id] == true } ?: false,
                            isSending = sendingMap[(secondarySession ?: primarySession).id] == true,
                            isFocused = focusedPane == 1,
                            showFocusBorder = true,
                            onFocus = { focusedPane = 1 },
                            onToggleProjectContext = { useProjectContext = !useProjectContext },
                            onSendMessage = { text ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) chatRunner.send(targetSess, secondaryConn, text)
                            },
                            onSendNow = { text ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) chatRunner.sendNow(targetSess, secondaryConn, text)
                            },
                            onRetryLast = {
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) retryLastInSession(targetSess, secondaryConn)
                            },
                            onClearSession = { clearSessionMessages(secondarySession ?: primarySession) },
                                onShareMarkdown = { shareSessionAsMarkdown(context, activeProject, secondarySession ?: primarySession) },
                            onSelectModel = { model ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) selectModelForSession(targetSess, secondaryConn, model)
                            },
                            onSelectEffort = { ef ->
                                val targetSess = secondarySession ?: primarySession
                                if (secondaryConn != null) selectEffortForSession(targetSess, secondaryConn, ef)
                            },
                            onHandoff = { openTransfer(secondarySession ?: primarySession) },
                            onDeleteSession = { deleteSession(secondarySession ?: primarySession) },
                            onOpenTokenDashboard = { showTokenDashboard = true },
                            onOpenSettings = { showSettings = true },
                            onLoginConnection = { conn -> loginConnection = conn },
                            onViewWeb = { conn -> viewWebSession = (secondarySession ?: primarySession); loginConnection = conn },
                            webQueries = webQueries,
                            webHost = webHost,
                            gateway = gateway,
                            queuedMessages = queuedPromptsMap[(secondarySession ?: primarySession).id].orEmpty(),
                            webQuestion = webQuestionMap[(secondarySession ?: primarySession).id],
                            webActivity = webActivityMap[(secondarySession ?: primarySession).id],
                            onWebQuestionClosed = { chatRunner.onWebQuestion((secondarySession ?: primarySession).id, null) },
                            onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == (secondarySession ?: primarySession).id) it.copy(webConversationUrl = url) else it } } },
                            onCancelSending = { if (secondaryConn != null) chatRunner.cancelSessionTask((secondarySession ?: primarySession), secondaryConn) },
                            onRetryStalled = { if (secondaryConn != null) retryStalledSession((secondarySession ?: primarySession), secondaryConn) },
                            onRemoveQueued = { idx ->
                                val cur = queuedPromptsMap[(secondarySession ?: primarySession).id].orEmpty()
                                queuedPromptsMap[(secondarySession ?: primarySession).id] = cur.filterIndexed { i, _ -> i != idx }
                            },
                            onSendQueuedNow = { idx ->
                                if (secondaryConn != null) chatRunner.sendQueuedNow((secondarySession ?: primarySession), secondaryConn, idx)
                            },
                            onRenameSession = { newTitle -> renameSession((secondarySession ?: primarySession), newTitle) },
                            onStopSubagent = { runId -> stopSubagentRun((secondarySession ?: primarySession).id, runId) },
                            onResetSubagents = { resetSubConversations((secondarySession ?: primarySession).id) },
                            onRetrySubagent = { runId -> retrySubagentRun((secondarySession ?: primarySession).id, runId) },
                            onMergeSubagentWorktree = { runId -> mergeSubagentWorktree((secondarySession ?: primarySession).id, runId) },
                            onRemoveSubagentWorktree = { runId -> removeSubagentWorktree((secondarySession ?: primarySession).id, runId) },
                            onCompactSession = { compactSession((secondarySession ?: primarySession).id) },
                            compactingSince = compactingMap[(secondarySession ?: primarySession).id] ?: 0L,
                            onAttachOrchestration = { en, subs, maxR, sens ->
                                attachOrchestrationToSession(secondarySession ?: primarySession, en, subs, maxR, sens)
                            },
                            onToggleSkipPermissions = { toggleSkipPermissions(secondarySession ?: primarySession) },
                            modifier = Modifier
                                .fillMaxSize()
                                .weight(1f)
                        )
                    }
                }
            }
            }
        }
        }
            }
        }
        }
        }

        // Layer 2: Full-screen Login Overlay when user taps "로그인"
        val activeLoginConn = loginConnection
        if (activeLoginConn != null) {
            val viewing = viewWebSession
            val loginKey = viewing?.let { com.mbta.app.model.webSessionKey(activeLoginConn.id, it.id) }
                ?: activeLoginConn.id
            val loginUrl = viewing?.webConversationUrl?.ifBlank { null } ?: activeLoginConn.endpointUrl
            Scaffold(
                modifier = Modifier.navigationBarsPadding().imePadding(),
                topBar = {
                    TopAppBar(
                        title = {
                            Text(viewing?.title ?: "${activeLoginConn.labelIn(connections)} 로그인", fontWeight = FontWeight.Bold)
                        },
                        actions = {
                            IconButton(onClick = { webHost.goBack(loginKey) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                            }
                            IconButton(onClick = { webHost.reload(loginKey) }) {
                                Icon(Icons.Default.Refresh, contentDescription = "새로고침")
                            }
                            TextButton(onClick = {
                                webHost.flushCookies()
                                val curUrl = headlessWebBridge.queries.currentUrl(loginKey).orEmpty().lowercase()
                                if (!curUrl.contains("accounts.google.com") &&
                                    !curUrl.contains("/login") &&
                                    !curUrl.contains("/signin")
                                ) {
                                    loginStatusMap[activeLoginConn.id] = true
                                    persistConfirmedLogins()
                                }
                                loginConnection = null
                                viewWebSession = null
                                refreshLoginStatuses()
                            }) {
                                Text("완료", fontWeight = FontWeight.Bold)
                            }
                        }
                    )
                }
            ) { pad ->
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(pad),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            webHost.attachToHiddenHost(this, loginKey, loginUrl)
                        }
                    }
                )
            }
        }
    }

    if (showTokenDashboard) {
        TokenDashboardDialog(
            connections = enabledConnections,
            tokenUsageMap = tokenUsageMap,
            onResetAgent = onResetAgentTokens,
            onResetAll = onResetAllTokens,
            onRefreshQuotas = { refreshAllQuotas(force = true) },
            onDismiss = { showTokenDashboard = false }
        )
    }

    handoffFailure?.let { (request, failed, reason) ->
        AlertDialog(
            onDismissRequest = { handoffFailure = null },
            title = { Text("요약하지 못했습니다", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(reason.take(400), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    Text(
                        "다른 AI로 요약 (앱에 저장된 대화만)",
                        fontSize = 12.sp
                    )
                    enabledConnections
                        .filter { it.id != failed?.id && it.kind != ConnectionKind.TERMUX_CLI }
                        .forEach { conn ->
                            TextButton(
                                onClick = {
                                    handoffFailure = null
                                    handoffRunner.start(request.copy(summarizer = conn))
                                }
                            ) { Text("${conn.labelIn(enabledConnections)}(으)로 요약", fontSize = 13.sp) }
                        }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { handoffFailure = null }) { Text("닫기") } }
        )
    }

    if (showGlobalSearch) {
        GlobalSearchDialog(
            projects = projects,
            activeProjectId = activeProject.id,
            sessions = sessions,
            onSelectHit = { projId, sessId ->
                if (projId != activeProjectId) {
                    activeProjectId = projId
                    store.saveActiveProjectId(projId)
                }
                activeSessionId = sessId
                store.saveActiveSessionId(sessId)
                unreadDoneSessions.remove(sessId)
            },
            onDismiss = { showGlobalSearch = false }
        )
    }

    if (showNewProjectDialog || editingProject != null) {
        ProjectEditorDialog(
            initial = editingProject,
            canDelete = editingProject != null && projects.size > 1,
            onDismiss = {
                showNewProjectDialog = false
                editingProject = null
            },
            onSave = { name, workDir, memoryText ->
                val target = editingProject
                if (target == null) {
                    val newProj = Project(
                        id = "proj_${UUID.randomUUID()}",
                        name = name,
                        workDir = workDir,
                        memoryText = memoryText
                    )
                    projects = projects + newProj
                    store.saveProjects(projects)
                    activeProjectId = newProj.id
                    store.saveActiveProjectId(newProj.id)
                } else {
                    projects = projects.map {
                        if (it.id == target.id) it.copy(name = name, workDir = workDir, memoryText = memoryText) else it
                    }
                    store.saveProjects(projects)
                }
                showNewProjectDialog = false
                editingProject = null
            },
            onDelete = { proj ->
                projects = projects.filterNot { it.id == proj.id }
                sessionRepo.updateUnsaved { list -> list.filterNot { it.projectId == proj.id } }
                store.saveProjects(projects)
                sessionRepo.save()
                activeProjectId = projects.first().id
                store.saveActiveProjectId(activeProjectId)
                editingProject = null
            }
        )
    }

    val upd = availableUpdate
    if (upd != null) {
        AlertDialog(
            onDismissRequest = { if (!updateDownloading) availableUpdate = null },
            title = { Text("새 업데이트 (${upd.tagName})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (upd.notes.isNotBlank()) {
                        Text(upd.notes, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (updateDownloading) {
                        LinearProgressIndicator(
                            progress = { updateProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("다운로드 중... ${(updateProgress * 100).toInt()}%", fontSize = 11.sp)
                    }
                    if (!updateStatusMsg.isNullOrBlank()) {
                        Text(updateStatusMsg.orEmpty(), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !updateDownloading,
                    onClick = {
                        updateDownloading = true
                        updateProgress = 0f
                        updateStatusMsg = null
                        scope.launch {
                            val file = AppUpdater.downloadApk(context, upd.apkUrl) { p ->
                                updateProgress = p
                            }
                            updateDownloading = false
                            if (file == null) {
                                updateStatusMsg = "APK 다운로드에 실패했습니다."
                            } else {
                                val started = AppUpdater.installApk(context, file)
                                if (!started) {
                                    updateStatusMsg = "앱 설치 권한을 허용한 뒤 다시 눌러 주세요."
                                } else {
                                    availableUpdate = null
                                }
                            }
                        }
                    }
                ) {
                    Text("지금 업데이트")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !updateDownloading,
                    onClick = { availableUpdate = null }
                ) {
                    Text("나중에")
                }
            }
        )
    }

    if (updateStatusMsg != null && availableUpdate == null) {
        AlertDialog(
            onDismissRequest = { updateStatusMsg = null },
            title = { Text("업데이트 확인") },
            text = { Text(updateStatusMsg.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { updateStatusMsg = null }) { Text("확인") }
            }
        )
    }

    if (showGitDialog && activeProject.workDir.isNotBlank()) {
        GitWorkspaceDialog(
            workDir = primarySession?.worktreePath?.ifBlank { activeProject.workDir } ?: activeProject.workDir,
            onDismiss = { showGitDialog = false },
            onSendDiffFeedback = { diffPrompt ->
                showGitDialog = false
                val sess = primarySession
                val conn = sess?.let { s -> enabledConnections.find { it.id == s.connectionId } }
                if (sess != null && conn != null) {
                    chatRunner.send(sess, conn, diffPrompt)
                }
            }
        )
    }

    if (showFanOutDialog) {
        FanOutDialog(
            enabledConnections = enabledConnections,
            gateway = gateway,
            onDismiss = { showFanOutDialog = false },
            onAdopt = { prompt, winner ->
                showFanOutDialog = false
                val newSess = AgentSession(
                    id = "sess_${UUID.randomUUID()}",
                    projectId = activeProject.id,
                    title = "${winner.connection.labelIn(connections)} 채택",
                    connectionId = winner.connection.id,
                    messages = listOf(
                        ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.USER, content = prompt),
                        ChatMessage(
                            id = "msg_${UUID.randomUUID()}",
                            role = MessageRole.ASSISTANT,
                            content = winner.text,
                            inputTokens = winner.inTok,
                            outputTokens = winner.outTok,
                            agentName = winner.connection.labelIn(connections)
                        )
                    )
                )
                sessionRepo.update { list -> list + newSess }
                activeSessionId = newSess.id
                store.saveActiveSessionId(newSess.id)
                if (winner.inTok > 0L || winner.outTok > 0L) {
                    onRecordTokens(winner.connection.id, winner.connection.kind, winner.inTok, winner.outTok)
                }
            }
        )
    }

    val handlePickExisting: (AiConnection, com.mbta.app.model.ExternalSessionItem) -> Unit = { conn, item ->
        val transfer = pendingTransfer
        pendingTransfer = null
        showNewSessionDialog = false
        showExistingSessionDialog = false
        existingPickerConnId = null
        val sessId = "sess_${UUID.randomUUID()}"
        val loadingMsg = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.SYSTEM,
            content = "이전 대화 기록 불러오는 중..."
        )
        val newSess = AgentSession(
            id = sessId,
            projectId = activeProject.id,
            title = item.title.take(30),
            connectionId = conn.id,
            webConversationUrl = item.url,
            cliSessionId = if (item.url.isBlank()) item.id else "",
            messages = listOf(loadingMsg)
        )
        sessionRepo.update { list -> list + newSess }
        if (transfer == null) {
            activeSessionId = newSess.id
            store.saveActiveSessionId(newSess.id)
        } else showToast("기존 세션의 대화를 불러온 뒤 전달합니다", false)

        val applyMessages: (List<ChatMessage>) -> Unit = { fetched ->
            val finalMsgs = if (fetched.isNotEmpty()) {
                fetched
            } else {
                listOf(
                    ChatMessage(
                        id = "msg_${UUID.randomUUID()}",
                        role = MessageRole.SYSTEM,
                        content = "연결됨"
                    )
                )
            }
            sessionRepo.update { list -> list.map { if (it.id == sessId) it.copy(messages = finalMsgs) else it } }
            // 불러온 대화가 덮어쓰지 않도록 다 읽은 뒤에 전달
            if (transfer != null) deliverHandoff(transfer, sessId)
        }

        if (conn.usesHiddenWebBridge() && item.url.isNotBlank()) {
            headlessWebBridge.queries.fetchWebSessionMessages(conn.id, conn.kind, item.url, conn.name, onResult = applyMessages)
        } else {
            val bridgeKind = conn.bridgeKind()
            scope.launch {
                applyMessages(GitBridgeClient.fetchSessionMessages(bridgeKind, item.id, conn.name))
            }
        }
    }

    var phoneServerJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var phoneServerStatus by remember { mutableStateOf<String?>(null) }
    /** 권한을 허용받으면 이어서 할 세션 생성 */
    var pendingPhoneStart by remember { mutableStateOf<(() -> Unit)?>(null) }
    val askTermuxPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingPhoneStart
        pendingPhoneStart = null
        when {
            !granted -> phoneServerStatus = TermuxRemote.PERMISSION_DENIED
            pending != null -> pending()
            else -> phoneServerStatus = "권한을 허용했습니다. '생성'을 다시 눌러 주세요."
        }
    }
    // 대화상자를 닫으면 서버 응답을 기다리던 일을 멈춤
    LaunchedEffect(showNewSessionDialog) {
        if (!showNewSessionDialog) {
            phoneServerJob?.cancel()
            phoneServerJob = null
            phoneServerStatus = null
            pendingPhoneStart = null
            pendingTransfer = null
        }
    }

    if (showNewSessionDialog) {
        NewSessionDialog(
            webQueries = webQueries,
            webDiagnostics = webDiagnostics,
            onPickExisting = handlePickExisting,
            enabledConnections = enabledConnections,
            hasWorkDir = activeProject.workDir.isNotBlank(),
            defaultWorkDir = pendingTransfer?.let { p ->
                sessions.find { it.id == p.sourceId }?.let { src -> src.worktreePath.ifBlank { projectOf(src).workDir } }
            } ?: activeProject.workDir,
            defaultIndex = validProjectSessions.size + 1,
            transfer = pendingTransfer?.let { pending ->
                TransferUi(
                    state = pending,
                    hasWorkDir = activeProject.workDir.isNotBlank(),
                    openTargets = validProjectSessions.mapNotNull { s ->
                        val conn = enabledConnections.find { it.id == s.connectionId }
                        if (s.id == pending.sourceId || conn == null) null
                        else OpenTarget(s.id, s.title, conn.labelIn(enabledConnections))
                    },
                    onChange = { pendingTransfer = it },
                    onSendToOpen = { targetId ->
                        showNewSessionDialog = false
                        deliverHandoff(pending, targetId)
                    }
                )
            },
            onDismiss = { showNewSessionDialog = false },
            onOpenSettings = {
                showNewSessionDialog = false
                showSettings = true
            },
            onOpenExisting = { conn ->
                showNewSessionDialog = false
                existingPickerConnId = conn.id
                showExistingSessionDialog = true
            },
            phoneBusy = phoneServerJob?.isActive == true,
            phoneStatus = phoneServerStatus,
            onCreate = { title, connId, useWorktree, phone, customWorkDir, geminiTask ->
                val conn = enabledConnections.find { it.id == connId } ?: return@NewSessionDialog
                val transfer = pendingTransfer
                if (phone != null) {
                    // 서버가 켜진 것을 확인한 뒤에만 세션을 만듦. 폰의 서버에 연결된 새 대화 화면에서 시작
                    val start: () -> Unit = {
                        phoneServerStatus = "Termux 에서 서버를 켜는 중입니다…"
                        phoneServerJob = scope.launch {
                            TermuxRemote.ensureServer(context, phone.dir.trim(), phone.mode, TermuxRemote.toolOf(conn.endpointUrl)).fold(
                                onSuccess = { url ->
                                    val newSess = AgentSession(
                                        id = "sess_${UUID.randomUUID()}",
                                        projectId = activeProject.id,
                                        title = title,
                                        connectionId = conn.id,
                                        webConversationUrl = url
                                    )
                                    sessionRepo.update { list -> list + newSess }
                                    // 서버를 기다리는 동안 바꾼 전달 방식을 따름
                                    openCreated(newSess, pendingTransfer)
                                    phoneServerJob = null
                                    showNewSessionDialog = false
                                },
                                onFailure = {
                                    phoneServerJob = null
                                    phoneServerStatus = it.message
                                }
                            )
                        }
                    }
                    if (TermuxRemote.hasPermission(context)) start()
                    else {
                        pendingPhoneStart = start
                        askTermuxPermission.launch(TermuxRemote.PERMISSION)
                    }
                    return@NewSessionDialog
                }
                showNewSessionDialog = false
                scope.launch {
                    val trimmedDir = customWorkDir.trim()
                    val baseDir = trimmedDir.ifBlank { activeProject.workDir }
                    val wtPath = if (useWorktree && baseDir.isNotBlank()) {
                        GitBridgeClient.createWorktree(baseDir, title) ?: trimmedDir
                    } else trimmedDir
                    val newSess = AgentSession(
                        id = "sess_${UUID.randomUUID()}",
                        projectId = activeProject.id,
                        title = title,
                        connectionId = conn.id,
                        worktreePath = wtPath
                    )
                    if (geminiTask) com.mbta.app.data.AppPrefs.setGeminiTaskSession(context, newSess.id, true)
                    if (conn.usesHiddenWebBridge()) {
                        webHost.getOrCreateWebView(conn.id, conn.endpointUrl)
                    }
                    sessionRepo.update { list -> list + newSess }
                    openCreated(newSess, transfer)
                }
            },
            onCreateOrchestration = { title, mainConnId, mainModel, mainEffort, subs, maxRounds, sensitivity, useWorktree ->
                val mainConn = enabledConnections.find { it.id == mainConnId } ?: return@NewSessionDialog
                val transfer = pendingTransfer
                showNewSessionDialog = false
                scope.launch {
                    val wtPath = if (useWorktree && activeProject.workDir.isNotBlank()) {
                        GitBridgeClient.createWorktree(activeProject.workDir, title) ?: ""
                    } else ""
                    val newSess = AgentSession(
                        id = "sess_${UUID.randomUUID()}",
                        projectId = activeProject.id,
                        title = title,
                        connectionId = mainConn.id,
                        selectedModel = mainModel,
                        selectedEffort = mainEffort,
                        worktreePath = wtPath,
                        isOrchestration = true,
                        subConnectionId = subs.firstOrNull()?.connectionId,
                        subAgents = subs,
                        maxDelegationRounds = maxRounds.coerceIn(1, 6),
                        subagentSensitivity = sensitivity.ifBlank { "medium" }
                    )
                    if (mainConn.usesHiddenWebBridge()) {
                        webHost.getOrCreateWebView(mainConn.id, mainConn.endpointUrl)
                    }
                    sessionRepo.update { list -> list + newSess }
                    openCreated(newSess, transfer)
                }
            }
        )
    }

    val delTarget = sessionPendingDelete
    if (delTarget != null) {
        AlertDialog(
            onDismissRequest = { sessionPendingDelete = null },
            title = { Text("세션 삭제") },
            text = { Text("'${delTarget.title}' 세션을 삭제하시겠습니까?\n대화 기록이 함께 삭제됩니다.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteSession(delTarget)
                    sessionPendingDelete = null
                }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionPendingDelete = null }) {
                    Text("취소")
                }
            }
        )
    }

    if (showExistingSessionDialog) {
        ExistingSessionPickerDialog(
            enabledConnections = enabledConnections.filter { existingPickerConnId == null || it.id == existingPickerConnId },
            webQueries = webQueries,
            webDiagnostics = webDiagnostics,
            onDismiss = { showExistingSessionDialog = false; existingPickerConnId = null },
            onPick = handlePickExisting
        )
    }
}

@Composable
private fun ProjectEditorDialog(
    initial: Project?,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, workDir: String, memoryText: String) -> Unit,
    onDelete: (Project) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var workDir by remember { mutableStateOf(initial?.workDir ?: "") }
    var memoryText by remember { mutableStateOf(initial?.memoryText ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "새 프로젝트" else "프로젝트 편집") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("프로젝트 이름") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                WorkDirField(
                    value = workDir,
                    onValueChange = { workDir = it },
                    placeholder = "비우면 홈(~) 사용"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { workDir = "~/multi-agent" }) { Text("~/multi-agent", fontSize = 11.sp) }
                    TextButton(onClick = { workDir = "~" }) { Text("~ (홈)", fontSize = 11.sp) }
                }
                OutlinedTextField(
                    value = memoryText,
                    onValueChange = { memoryText = it },
                    label = { Text("프로젝트 공용 메모리 / 지침 (선택)") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(name.trim().ifEmpty { "새 프로젝트" }, workDir.trim(), memoryText.trim())
            }) {
                Text("저장")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (canDelete && initial != null) {
                    TextButton(onClick = { onDelete(initial) }) {
                        Text("삭제", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("취소")
                }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewSessionDialog(
    enabledConnections: List<AiConnection>,
    hasWorkDir: Boolean,
    defaultWorkDir: String = "",
    defaultIndex: Int,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenExisting: (AiConnection) -> Unit = {},
    webQueries: WebQueries? = null,
    webDiagnostics: WebDiagnostics? = null,
    onPickExisting: (AiConnection, com.mbta.app.model.ExternalSessionItem) -> Unit = { _, _ -> },
    /** 세션 전달로 열면 열린 세션 / 새 세션 탭과 전달 방식이 붙음 */
    transfer: TransferUi? = null,
    onCreate: (title: String, connectionId: String, useWorktree: Boolean, phone: PhoneRemote?, customWorkDir: String, geminiTask: Boolean) -> Unit,
    /** 폰에서 서버를 켜는 중이면 true, status 는 진행·실패 안내 */
    phoneBusy: Boolean = false,
    phoneStatus: String? = null,
    onCreateOrchestration: (
        title: String,
        mainConnId: String,
        mainModel: String,
        mainEffort: String,
        subs: List<SubAgentConfig>,
        maxRounds: Int,
        sensitivity: String,
        useWorktree: Boolean
    ) -> Unit = { _, _, _, _, _, _, _, _ -> }
) {
    var isOrchMode by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("세션 $defaultIndex") }
    var selectedConnId by remember { mutableStateOf(enabledConnections.firstOrNull()?.id) }
    var subs by remember {
        mutableStateOf(enabledConnections.firstOrNull()?.let { listOf(newSubAgent(emptyList(), it)) }.orEmpty())
    }

    val mainConn = enabledConnections.find { it.id == selectedConnId }
    val mainModels = mainConn?.let { rememberModels(it) }.orEmpty()

    var mainModel by remember(mainConn?.id) {
        mutableStateOf(mainConn?.let { com.mbta.app.model.initialModelFor(it) } ?: "")
    }
    val mainEfforts = remember(mainConn?.id, mainModel) {
        if (mainConn != null) availableEffortsFor(mainConn, mainModel) else emptyList()
    }
    var mainEffort by remember(mainConn?.id, mainModel) { mutableStateOf("") }

    var maxRounds by remember { mutableIntStateOf(3) }
    var sensitivity by remember { mutableStateOf("medium") }
    var useWorktree by remember { mutableStateOf(false) }
    var pickerConn by remember { mutableStateOf<AiConnection?>(null) }
    var selectedExisting by remember { mutableStateOf<Pair<AiConnection, com.mbta.app.model.ExternalSessionItem>?>(null) }
    var openTab by remember { mutableStateOf(transfer?.openTargets?.isNotEmpty() == true) }
    var pickedOpenId by remember { mutableStateOf<String?>(null) }
    val dialogContext = LocalContext.current
    var phone by remember { mutableStateOf(PhoneRemote.load(dialogContext)) }
    val offersPhone = !isOrchMode && mainConn?.kind == ConnectionKind.REMOTE_WEB
    val offersBridgeDir = !isOrchMode && (mainConn?.kind == ConnectionKind.REMOTE_CONTROL || mainConn?.kind == ConnectionKind.TERMUX_CLI)
    val offersGeminiTask = !isOrchMode && mainConn?.kind == ConnectionKind.GEMINI_WEB
    var geminiTask by remember { mutableStateOf(false) }
    var bridgeWorkDir by remember(defaultWorkDir) { mutableStateOf(defaultWorkDir) }

    val titleC: @Composable () -> Unit = { Text(if (transfer != null) "세션 전달" else if (isOrchMode) "새 Orch 세션" else "새 하위 세션", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
    val newSessionC: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (enabledConnections.isEmpty()) {
                    Text(
                        "설정에서 연결을 추가해 주세요.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = !isOrchMode,
                            onClick = {
                                if (isOrchMode) {
                                    isOrchMode = false
                                    if (title == "오케스트레이션 $defaultIndex") title = "세션 $defaultIndex"
                                }
                            },
                            label = { Text("일반 세션", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = isOrchMode,
                            onClick = {
                                if (!isOrchMode) {
                                    isOrchMode = true
                                    if (title == "세션 $defaultIndex") title = "오케스트레이션 $defaultIndex"
                                }
                            },
                            label = { Text("Orch", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("세션 이름") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!isOrchMode) {
                        Text("사용할 AI 선택 (등록된 연결만 표시)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        val brandGroups = remember(enabledConnections) { enabledConnections.groupedByBrand() }
                        brandGroups.forEach { (brand, conns) ->
                            val selectedInBrand = conns.find { it.id == selectedConnId }
                            val canResumeSelected = selectedInBrand != null &&
                                (selectedInBrand.usesHiddenWebBridge() || selectedInBrand.kind == ConnectionKind.REMOTE_CONTROL)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selectedInBrand != null) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (selectedInBrand != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "$brand · ${conns.size}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (selectedInBrand != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                        if (canResumeSelected && selectedInBrand != null) {
                                            val isPickerOpen = pickerConn?.id == selectedInBrand.id
                                            TextButton(
                                                onClick = {
                                                    if (webQueries == null || webDiagnostics == null) onOpenExisting(selectedInBrand)
                                                    else {
                                                        val next = if (isPickerOpen) null else selectedInBrand
                                                        pickerConn = next
                                                        if (next == null || selectedExisting?.first?.id != next.id) {
                                                            selectedExisting = null
                                                        }
                                                    }
                                                },
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Refresh,
                                                    contentDescription = "이전 세션 불러오기",
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.size(3.dp))
                                                Text(if (isPickerOpen) "이전 세션 닫기" else "이전 세션", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        conns.forEach { conn ->
                                            val selected = conn.id == selectedConnId
                                            val label = conn.labelIn(enabledConnections)
                                            val badge = conn.kindBadge()
                                            val chipText = if (!conn.name.contains(conn.kind.shortLabel(), ignoreCase = true) && badge.isNotBlank()) {
                                                "$label · $badge"
                                            } else label
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                                ),
                                                modifier = Modifier.clickable {
                                                    selectedConnId = conn.id
                                                    if (pickerConn?.id != conn.id) {
                                                        pickerConn = null
                                                        selectedExisting = null
                                                    }
                                                }
                                            ) {
                                                Text(
                                                    text = chipText,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                )
                                            }
                                        }
                                    }
                                    if (webQueries != null && webDiagnostics != null && selectedInBrand != null) {
                                        androidx.compose.animation.AnimatedVisibility(
                                            visible = pickerConn?.id == selectedInBrand.id,
                                            enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(220)) +
                                                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)),
                                            exit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(180)) +
                                                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(140))
                                        ) {
                                            ExistingSessionList(
                                                conn = selectedInBrand,
                                                webQueries = webQueries,
                                                webDiagnostics = webDiagnostics,
                                                selectedItemId = selectedExisting?.takeIf { it.first.id == selectedInBrand.id }?.second?.id,
                                                onSelect = { c, item -> selectedExisting = item?.let { c to it } }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            "메인이 지휘 · 큰 작업은 서브에게",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Main AI selection
                        Text("메인 AI (지휘자 · 고성능 권장)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            enabledConnections.forEach { conn ->
                                FilterChip(
                                    selected = conn.id == selectedConnId,
                                    onClick = { selectedConnId = conn.id },
                                    label = { Text(conn.labelIn(enabledConnections), fontSize = 11.sp) }
                                )
                            }
                        }
                        if (mainModels.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (mainConn != null) {
                                    FilterChip(
                                        selected = mainModel.isBlank(),
                                        onClick = { mainModel = "" },
                                        label = { Text(com.mbta.app.model.unsetModelLabel(mainConn), fontSize = 10.sp) }
                                    )
                                }
                                mainModels.forEach { m ->
                                    FilterChip(
                                        selected = m == mainModel,
                                        onClick = { mainModel = m },
                                        label = { Text(m, fontSize = 10.sp) }
                                    )
                                }
                            }
                        }
                        if (mainEfforts.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Effort:", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                mainEfforts.forEach { ef ->
                                    FilterChip(
                                        selected = ef == mainEffort,
                                        onClick = { mainEffort = if (mainEffort == ef) "" else ef },
                                        label = { Text(ef, fontSize = 10.sp) }
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                        Text("서브 에이전트 (각자 별도 대화)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        SubAgentEditor(subs, enabledConnections) { subs = it }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        OrchLimits(maxRounds, { maxRounds = it }, sensitivity, { sensitivity = it })
                    }

                    if (offersGeminiTask) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(selected = !geminiTask, onClick = { geminiTask = false }, label = { Text("채팅", fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                            FilterChip(selected = geminiTask, onClick = { geminiTask = true }, label = { Text("태스크", fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                        }
                        if (geminiTask) Text("태스크 모드에서는 보내기·답 읽기가 안 맞을 수 있어요", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (offersPhone) PhoneRemoteOption(phone, phoneStatus) { phone = it }
                    if (offersBridgeDir) {
                        WorkDirField(
                            value = bridgeWorkDir,
                            onValueChange = { bridgeWorkDir = it }
                        )
                    }

                    if (hasWorkDir) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Git Worktree 분리", fontSize = 12.sp)
                            androidx.compose.material3.Switch(
                                checked = useWorktree,
                                onCheckedChange = { useWorktree = it }
                            )
                        }
                    }
                }
            }
    }
    val textC: @Composable () -> Unit = {
        if (transfer != null && openTab) OpenTargetList(transfer.openTargets, pickedOpenId) { pickedOpenId = it }
        else newSessionC()
    }
    var showEmptyDirWarning by remember { mutableStateOf(false) }
    var openPickerFromWarning by remember { mutableStateOf(false) }

    fun doCreate() {
        if (offersPhone) phone.save(dialogContext)
        selectedConnId?.let { id ->
            if (isOrchMode) {
                onCreateOrchestration(
                    title.trim().ifEmpty { "오케스트레이션 $defaultIndex" },
                    id,
                    mainModel,
                    mainEffort,
                    subs,
                    maxRounds,
                    sensitivity,
                    useWorktree
                )
            } else {
                onCreate(
                    title.trim().ifEmpty { "세션 $defaultIndex" }, id, useWorktree,
                    phone.takeIf { offersPhone && it.enabled },
                    if (offersBridgeDir) bridgeWorkDir else "",
                    offersGeminiTask && geminiTask
                )
            }
        }
    }

    val confirmC: @Composable () -> Unit = {
            if (transfer != null && openTab) {
                Button(
                    enabled = transfer.openTargets.any { it.sessionId == pickedOpenId },
                    onClick = { pickedOpenId?.let(transfer.onSendToOpen) }
                ) { Text("전달") }
            } else if (enabledConnections.isEmpty()) {
                Button(onClick = onOpenSettings) {
                    Text("설정으로 이동")
                }
            } else {
                Button(
                    enabled = selectedExisting != null || (selectedConnId != null && !phoneBusy && !(offersPhone && phone.enabled && phone.dir.isBlank())),
                    onClick = {
                        val picked = selectedExisting
                        if (!isOrchMode && picked != null) {
                            onPickExisting(picked.first, picked.second)
                        } else if (!isOrchMode && offersBridgeDir && bridgeWorkDir.isBlank()) {
                            showEmptyDirWarning = true
                        } else {
                            doCreate()
                        }
                    }
                ) {
                    Text(if (phoneBusy) "서버 켜는 중…" else if (transfer != null) "만들고 전달" else if (isOrchMode) "오케스트레이션 시작" else "생성")
                }
            }
    }
    val dismissC: @Composable () -> Unit = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(28.dp),
            color = androidx.compose.material3.AlertDialogDefaults.containerColor,
            tonalElevation = androidx.compose.material3.AlertDialogDefaults.TonalElevation,
            modifier = Modifier.padding(12.dp).fillMaxWidth().widthIn(max = 420.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                titleC()
                if (transfer != null) TransferTabs(openTab) { openTab = it }
                Spacer(modifier = Modifier.height(12.dp))
                // 화면이 낮아도 아래의 전달 방식과 버튼은 남도록 목록만 줄어듦
                androidx.compose.foundation.layout.Box(modifier = Modifier.weight(1f, fill = false)) { textC() }
                if (transfer != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TransferOptions(transfer)
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    dismissC()
                    Spacer(modifier = Modifier.size(8.dp))
                    confirmC()
                }
            }
        }
    }

    if (showEmptyDirWarning) {
        AlertDialog(
            onDismissRequest = { showEmptyDirWarning = false },
            title = { Text("작업 폴더가 비어 있습니다", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "작업 폴더를 선택하지 않으면 기본 경로(프로젝트 폴더 또는 홈 ~)에서 실행됩니다.\n그대로 생성할까요?",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(onClick = {
                    showEmptyDirWarning = false
                    doCreate()
                }) {
                    Text("그래도 생성")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showEmptyDirWarning = false
                    openPickerFromWarning = true
                }) {
                    Text("폴더 선택")
                }
            }
        )
    }

    if (openPickerFromWarning) {
        FolderPickerDialog(
            initialPath = "~",
            onDismiss = { openPickerFromWarning = false },
            onSelect = { selected ->
                bridgeWorkDir = selected
                openPickerFromWarning = false
            }
        )
    }
}

private fun shareSessionAsMarkdown(context: Context, project: Project, session: AgentSession) {
    val md = buildString {
        append("# ${project.name} - ${session.title}\n\n")
        session.messages.forEach { msg ->
            when (msg.role) {
                MessageRole.USER -> append("## User\n${msg.content}\n\n")
                MessageRole.ASSISTANT -> append("## ${msg.agentName.ifBlank { "Assistant" }}\n${msg.content}\n\n")
                MessageRole.SYSTEM -> append("> ${msg.content}\n\n")
            }
        }
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_SUBJECT, "${project.name} - ${session.title}")
        putExtra(Intent.EXTRA_TEXT, md)
    }
    context.startActivity(Intent.createChooser(intent, "Markdown으로 공유"))
}
