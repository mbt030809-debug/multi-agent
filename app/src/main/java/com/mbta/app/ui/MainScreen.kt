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
import kotlinx.coroutines.flow.first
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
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
import com.mbta.app.chat.AUTO_ROLE_VERSION
import com.mbta.app.chat.HandoffEnv
import com.mbta.app.chat.HandoffRequest
import com.mbta.app.chat.HandoffRunner
import com.mbta.app.chat.HandoffText
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.moved
import com.mbta.app.data.WorkspaceStore
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AgentTokenUsage
import com.mbta.app.model.withWorkingOwners
import com.mbta.app.model.AiConnection
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.groupedByBrand
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.folderDisplayName
import com.mbta.app.model.formatTokens
import com.mbta.app.model.groupSessionsByFolder
import com.mbta.app.model.kindBadge
import com.mbta.app.model.labelIn
import com.mbta.app.model.normalizedFolderKey
import com.mbta.app.model.reorderSessionsByNavKey
import com.mbta.app.model.shortLabel
import com.mbta.app.model.forgetsAppHistory
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.network.AiApiClient
import com.mbta.app.network.GitBridgeClient
import com.mbta.app.util.AppUpdater
import com.mbta.app.util.UpdateInfo
import com.mbta.app.orch.OrchEnv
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
    onNotifyEvent: (sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) -> Unit = { _, _, _, _, _ -> },
    pendingNotifSessionId: String? = null,
    pendingNotifReply: Pair<String, String>? = null,
    onConsumeNotifAction: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var connections by remember { mutableStateOf(store.loadConnections()) }
    var customSkills by remember { mutableStateOf(store.loadCustomSkills()) }
    val legacyProjects = remember { store.loadProjects() }
    // 세션 상태와 저장은 SessionRepository 가 맡음 (화면을 새로 만든 시점의 중단 표시 복구 포함)
    val sessionRepo = remember { SessionRepository(store) }
    val sessions by sessionRepo.state
    var activeSessionId by remember { mutableStateOf(store.loadActiveSessionId()) }
    var sessionSortMode by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getSessionSortMode(context)) }
    /** 세로·가로에서 현재 펼쳐진 폴더 그룹 키 (null 이면 1줄 유지) */
    var expandedFolderKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // 앱을 켠 직후 여는 창: 오케 폴더의 메인창(저장된 폴더 키, 또는 세션 화면에 보일 세션이 오케 폴더의 메인·서브일 때). 그 밖에는 세션 화면
    var activeFolderKey by remember {
        val shown = sessionRepo.sessions.filter { s -> !s.isFolderMain && !s.archived && connections.any { c -> c.enabled && c.id == s.connectionId } }
        mutableStateOf(startupFolderKey(store.loadActiveFolderKey(), store.loadActiveSessionId(), sessionRepo.sessions, shown))
    }
    // 폴더 메인창을 보고 있는지 저장 (다음 실행에서 같은 창을 열기 위함)
    LaunchedEffect(activeFolderKey) { store.saveActiveFolderKey(activeFolderKey.orEmpty()) }
    /** 앱이 화면에 켜져 있는지 (끝난 답을 '새 결과'로 남길지 정할 때도 씀) */
    var isAppForegroundState by remember { mutableStateOf(true) }
    /** 폴더별로 마지막에 본 세션 (폴더 탭을 펼칠 때 본문을 그 폴더로 맞추는 데 씀) */
    val lastSeenInFolder = remember { mutableStateMapOf<String, String>() }
    var mainPickerFolder by remember { mutableStateOf<String?>(null) }
    var archivedSubDialogFolder by remember { mutableStateOf<String?>(null) }
    /** 머리줄 마크로 AI 를 바꿀 세션 */
    var aiPickerSessionId by remember { mutableStateOf<String?>(null) }
    // 예전 세션 오케는 폴더 오케로 옮김 (오케는 폴더 오케 하나로 통일)
    LaunchedEffect(Unit) {
        if (sessionRepo.sessions.any { it.isOrchestration }) sessionRepo.update { com.mbta.app.model.migrateSessionOrch(it) }
    }
    /** 폴더 오케가 새 서브를 만들기 전 AI·모델 선택을 기다리는 요청들 (앞 것부터 하나씩 보임) */
    val workerPicks = remember { androidx.compose.runtime.mutableStateListOf<WorkerPickRequest>() }
    var flowCollapsed by remember { mutableStateOf(com.mbta.app.data.AppPrefs.flowCollapsedFolders(context)) }
    /** 특정 폴더 그룹의 '+' 버튼으로 새 세션을 열 때 미리 채울 폴더 경로 */
    var newSessionDefaultFolder by remember { mutableStateOf<String?>(null) }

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
    var showWiki by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }
    var showFolderOrchDialog by remember { mutableStateOf(false) }
    // 세션 전달의 요약이 실패하면 (요청, 실패한 AI, 이유) → 다른 AI 선택 창
    var handoffFailure by remember { mutableStateOf<Triple<HandoffRequest, AiConnection?, String>?>(null) }
    // 일반 대화 실행 상태 (ChatRunner 와 화면이 같은 인스턴스를 씀)
    val chatState = remember { ChatRunState() }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableStateOf(0f) }
    var updateStatusMsg by remember { mutableStateOf<String?>(null) }
    var showNewSessionDialog by remember { mutableStateOf(false) }
    var sessionPendingDelete by remember { mutableStateOf<AgentSession?>(null) }

    val sendingMap = chatState.sendingMap
    // AI 컨텍스트 압축이 진행 중인 세션 → 시작 시각(ms). 알림 줄 표시에 씀
    val compactingMap = chatState.compactingSince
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

    val activeJobs = chatState.activeJobs
    val subagentJobsMap = chatState.subagentJobsMap
    val queuedPromptsMap = chatState.queuedPromptsMap
    // 앱을 다시 켰을 때 디스크에 저장해 둔 세션별 대기열을 메모리 상태로 복원
    remember {
        sessions.forEach { s ->
            if (s.queuedPrompts.isNotEmpty() && queuedPromptsMap[s.id] == null) {
                queuedPromptsMap[s.id] = s.queuedPrompts
            }
        }
        Unit
    }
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
        // 기존 프로젝트에 묶여 있던 세션들의 workDir 을 세션 자체로 1회 자동 이관
        val projMap = legacyProjects.associateBy { it.id }
        val needsMigrate = sessionRepo.sessions.any { s ->
            s.workDir.isBlank() && s.worktreePath.isBlank() && (projMap[s.projectId]?.workDir?.isNotBlank() == true)
        }
        if (needsMigrate) {
            sessionRepo.update { list ->
                list.map { s ->
                    if (s.workDir.isBlank() && s.worktreePath.isBlank()) {
                        val dir = projMap[s.projectId]?.workDir.orEmpty().trim()
                        if (dir.isNotBlank()) s.copy(workDir = dir) else s
                    } else s
                }
            }
        }
        availableUpdate = AppUpdater.checkLatestRelease(context)
    }

    val enabledConnections = connections.filter { it.enabled }
    val validProjectSessions = sessions.filter { sess ->
        !sess.isFolderMain &&
        !sess.archived &&
        sess.connectionId != null &&
            enabledConnections.any { c -> c.id == sess.connectionId }
    }
    // 오케 폴더는 보이는 서브가 1개 이하여도 폴더 묶음으로 보임 (메인창에 갈 길이 폴더 묶음뿐이라서)
    val orchFolders = com.mbta.app.model.orchFolderKeys(sessions)
    // 폴더 메인창의 최근 활동 시각도 폴더 그룹 시간순 정렬에 반영
    val folderMainRecent = sessions.filter { it.isFolderMain }
        .groupBy { it.groupFolderKey() }
        .filterKeys { it.isNotBlank() }
        .mapValues { (_, list) -> list.maxOfOrNull { it.lastActivityTimestamp() } ?: 0L }
    val primarySession: AgentSession? =
        validProjectSessions.find { it.id == activeSessionId } ?: validProjectSessions.firstOrNull()
    val activeWorkDir = primarySession?.effectiveWorkDir().orEmpty()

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

    val latestOnRecordTokens by rememberUpdatedState(onRecordTokens)
    val latestOnNotifyEvent by rememberUpdatedState(onNotifyEvent)

    /** 답 하나의 토큰 사용량과 한도 표시를 반영 */
    fun recordUsage(conn: AiConnection, reply: AgentReply) {
        if (reply.inputTokens > 0L || reply.outputTokens > 0L) {
            latestOnRecordTokens(conn.id, conn.kind, reply.inputTokens, reply.outputTokens)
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

    /** 세션 자체의 작업 폴더 기반 경량 컨텍스트 객체 (프로젝트 개념 제거 후 호환 유지) */
    fun projectOf(session: AgentSession): Project {
        val dir = session.effectiveWorkDir()
        return Project(
            id = session.projectId,
            name = folderDisplayName(dir).ifBlank { "세션" },
            workDir = dir,
            memoryText = ""
        )
    }

    // 오케스트레이션과 일반 대화 러너는 서로를 부르므로, remember 인스턴스 간 참조를 홀더로 연결
    val chatRunnerRef = remember { arrayOfNulls<ChatRunner>(1) }

    suspend fun loadGlobalRulesForSend(): String {
        if (!com.mbta.app.data.AppPrefs.isGlobalRulesEnabled(context)) return ""
        val fresh = GitBridgeClient.fetchGlobalRules()
        return if (fresh != null) {
            com.mbta.app.data.AppPrefs.setCachedGlobalRules(context, fresh)
            fresh
        } else {
            com.mbta.app.data.AppPrefs.getCachedGlobalRules(context)
        }
    }

    val orchEnv = remember {
        object : OrchEnv {
            override fun connectionList(): List<AiConnection> = connections
            override fun enabledConnections(): List<AiConnection> = connections.filter { it.enabled }
            override fun projectFor(session: AgentSession): Project = projectOf(session)
            override fun projectContextOn(): Boolean = true
            override fun currentActiveSessionId(): String = activeSessionId
            override fun isSessionInView(sessionId: String): Boolean = activeSessionId == sessionId && activeFolderKey == null && isAppForegroundState
            override fun toast(message: String, long: Boolean) = showToast(message, long)
            override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) =
                latestOnNotifyEvent(sessionId, title, body, isUrgent, actions)
            override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) = recordUsage(conn, reply)
            // 큐에서 꺼낸 글은 남은 큐 뒤로 다시 서지 않게 바로 보냄
            override fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String) {
                chatRunnerRef[0]?.sendQueued(session, conn, prompt)
            }
            override fun isOnline(): Boolean = runCatching {
                val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }.getOrDefault(true)
            override suspend fun fetchGlobalRules(): String = loadGlobalRulesForSend()
            override suspend fun pickNewWorkerModels(
                mainSessionId: String, specs: List<com.mbta.app.orch.NewWorkerSpec>, defaults: List<Pair<AiConnection, String>>
            ): List<Pair<AiConnection, String>> {
                val req = WorkerPickRequest(specs, defaults, kotlinx.coroutines.CompletableDeferred())
                workerPicks.add(req)
                return try { req.result.await() } finally { workerPicks.remove(req) }
            }
            override suspend fun writePlanFile(workDir: String, plan: com.mbta.app.orch.TaskPlan): String? {
                if (com.mbta.app.orch.PlanFileStore.writePlan(workDir, plan) != null) {
                    return com.mbta.app.orch.PlanFileStore.relativePath(plan.id)
                }
                return GitBridgeClient.writePlanFile(
                    workDir = workDir,
                    planId = plan.id,
                    content = com.mbta.app.orch.PlanFileStore.formatMarkdown(plan)
                )
            }
            override suspend fun appendPlanSection(workDir: String, planId: String, heading: String, body: String): Boolean {
                if (com.mbta.app.orch.PlanFileStore.appendSection(workDir, planId, heading, body)) return true
                return GitBridgeClient.appendPlanFile(workDir, planId, heading, body)
            }
            override suspend fun fetchDiffStat(workDir: String): String {
                if (workDir.isBlank()) return ""
                val st = GitBridgeClient.fetchStatus(workDir)
                if (!st.isGit || st.files.isEmpty()) return ""
                val head = st.files.take(30).joinToString("\n")
                val more = if (st.files.size > 30) "\n... 외 ${st.files.size - 30}개 파일" else ""
                return head + more
            }
        }
    }
    val sessionCompactor = remember {
        com.mbta.app.chat.SessionCompactor(
            repo = sessionRepo,
            state = chatState,
            gateway = gateway,
            scope = scope,
            // Termux 연결은 보낸 글을 셸 명령으로 실행하므로 요약을 맡기지 않음 (없으면 로컬 압축)
            // 압축은 오래 걸릴 수 있으므로 만든 때의 목록이 아니라 부를 때의 최신 연결 목록을 읽음
            connectionFor = { sess ->
                val live = connections.filter { it.enabled }
                live.find { it.id == sess.connectionId && it.kind != ConnectionKind.TERMUX_CLI }
                    ?: live.firstOrNull { it.kind != ConnectionKind.TERMUX_CLI }
            },
            workDirFor = { sess -> sess.worktreePath.ifBlank { projectOf(sess).workDir } },
            toast = { msg, long -> showToast(msg, long) },
            onFinished = { sid ->
                // 압축 중에 보관된 글을 이어 보냄
                val sess = sessionRepo.sessions.find { it.id == sid }
                val c = sess?.let { s -> connections.find { it.enabled && it.id == s.connectionId } }
                if (c != null) chatRunnerRef[0]?.sendNextInQueue(sid, c)
            },
            releaseWeb = { key ->
                webHost.releaseWebView(key)
                forgetWebApplied(key)
            }
        )
    }

    val folderOrchestrator = remember {
        com.mbta.app.orch.FolderOrchestrator(
            repo = sessionRepo,
            state = chatState,
            gateway = gateway,
            scope = scope,
            env = orchEnv,
            cancelWeb = { key -> gateway.cancelWebRequest(key) },
            cancelBridge = { sid -> GitBridgeClient.cancelSession(sid) },
            compactor = sessionCompactor
        )
    }
    val latestFolderOrchestrator by rememberUpdatedState(folderOrchestrator)


    // 일반 대화 러너가 화면 값·안드로이드 기능을 읽는 통로 (값은 호출 시점의 최신 값)
    // 오케 v2 (기본 켜짐, 설정에서 끄면 v1 폴백): 화면이 채우는 창구와 진입점 한 개. 세션 변경은 화면 스레드에서만 일어난다
    var orchV2Tick by remember { mutableStateOf(0) }
    val orchV2Host = remember {
        object : com.mbta.app.chat.v2.OrchV2Host {
            override fun v2Allowed(): Boolean = com.mbta.app.data.AppPrefs.isOrchV2Allowed(context)
            override fun session(folderSessionId: String): AgentSession? = sessionRepo.sessions.firstOrNull { it.id == folderSessionId }
            override fun appendUser(folderSessionId: String, text: String) {
                scope.launch { webQuestionMap.remove(folderSessionId) }
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(id = "msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.USER, content = text))
                }
            }
            override fun appendAssistant(folderSessionId: String, text: String) {
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(id = "msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.ASSISTANT, content = text))
                }
            }
            override fun notice(folderSessionId: String, text: String) {
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(id = "msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.ASSISTANT, content = text, agentName = "오케"))
                }
            }
            override fun saveMainWebUrl(folderSessionId: String, url: String) {
                sessionRepo.updateSession(folderSessionId) { s -> s.copy(webConversationUrl = url) }
            }
            override fun onStateChanged(folderSessionId: String) {
                scope.launch { orchV2Tick += 1 }
            }
            override fun mainConnection(folderSessionId: String): AiConnection? =
                session(folderSessionId)?.let { s -> connections.firstOrNull { it.id == s.connectionId } }
            override fun resolveWorkerConnection(folderSessionId: String, trackName: String, role: String): AiConnection? {
                val roleSlot = when (role.lowercase()) {
                    "impl" -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL
                    "verify" -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_VERIFY
                    "research" -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_RESEARCH
                    else -> null
                }
                val trackSlot = if (trackName.equals("FULL", ignoreCase = true)) {
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FULL
                } else {
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FAST
                }
                val mainConn = mainConnection(folderSessionId)
                val slotsToTry = listOfNotNull(roleSlot, trackSlot)
                var chosenConnId = ""
                var chosenModel = ""
                for (slot in slotsToTry) {
                    if (chosenConnId.isBlank()) {
                        val cid = com.mbta.app.data.AppPrefs.getOrchV2WorkerConnectionId(context, slot)
                        if (cid.isNotBlank()) chosenConnId = cid
                    }
                    if (chosenModel.isBlank()) {
                        val m = com.mbta.app.data.AppPrefs.getOrchV2WorkerModel(context, slot)
                        if (m.isNotBlank()) chosenModel = m
                    }
                }
                val baseConn = if (chosenConnId.isNotBlank()) {
                    connections.firstOrNull { it.id == chosenConnId } ?: mainConn
                } else {
                    mainConn
                } ?: return null
                return if (chosenModel.isNotBlank()) baseConn.copy(model = chosenModel) else baseConn
            }
        }
    }
    val orchV2Engine = remember { com.mbta.app.orch.v2.OrchV2Engine(context.filesDir, orchV2Host, gateway, scope, cancelBridge = { GitBridgeClient.cancelSession(it) }) }
    fun cancelV2OpenTasks(folderSessionId: String) {
        orchV2Engine.cancelAll(folderSessionId)
    }
    val chatEnv = remember {
        object : ChatEnv {
            override fun connectionList(): List<AiConnection> = connections
            override fun enabledConnections(): List<AiConnection> = connections.filter { it.enabled }
            override fun projectFor(session: AgentSession): Project = projectOf(session)
            override fun projectContextOn(): Boolean = true
            override fun a2uiAutoPromptOn(): Boolean = com.mbta.app.data.AppPrefs.isA2UiAutoPromptEnabled(context)
            override fun autoInferRoleOnReply(): Boolean = true
            override fun orchV2(): com.mbta.app.chat.v2.OrchV2Entry? = orchV2Engine
            override fun currentActiveSessionId(): String = activeSessionId
            override fun isSessionInView(sessionId: String): Boolean = activeSessionId == sessionId && activeFolderKey == null && isAppForegroundState
            override fun isAppForeground(): Boolean = isAppForegroundState
            override fun toast(message: String, long: Boolean) = showToast(message, long)
            override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) =
                latestOnNotifyEvent(sessionId, title, body, isUrgent, actions)
            override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) = recordUsage(conn, reply)
            override fun cancelWebRequest(key: String) = gateway.cancelWebRequest(key)
            override suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean =
                gateway.insertWhileAnswering(key, kind, text)
            override suspend fun cancelBridgeSession(sessionId: String) {
                GitBridgeClient.cancelSession(sessionId)
            }
            override fun startFolderOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String) {
                if (orchV2Engine.accepts(session)) return
                folderOrchestrator.run(session, conn, textRaw, text)
            }
            override fun cancelFolderOrchestration(session: AgentSession) {
                if (orchV2Engine.accepts(session)) {
                    cancelV2OpenTasks(session.id)
                    return
                }
                folderOrchestrator.cancelFolder(session)
            }
            override suspend fun fetchProjectRules(cwd: String): String =
                GitBridgeClient.fetchProjectRules(cwd)
            override suspend fun fetchGlobalRules(): String = loadGlobalRulesForSend()
            override suspend fun fetchSkillContent(name: String): String =
                GitBridgeClient.fetchGlobalSkill(name)?.content.orEmpty()
            override fun wikiOn(): Boolean = true
            override suspend fun wikiSearch(query: String): String =
                GitBridgeClient.wikiSearch(query)?.joinToString("\n") { "${it.page} | ${it.line}" }
                    ?: "위키를 읽지 못했습니다 (브리지 v${GitBridgeClient.WIKI_BRIDGE_VERSION} 이상이 켜져 있어야 함)"
            override suspend fun wikiRecord(record: com.mbta.app.chat.WikiLookup.Record): String =
                GitBridgeClient.wikiRecord(record.page, record.fact, record.source, record.replaces).second
        }
    }
    val chatRunner = remember {
        ChatRunner(sessionRepo, chatState, gateway, scope, chatEnv).also { chatRunnerRef[0] = it }
    }

    fun compactSession(sessionId: String) {
        sessionCompactor.compact(sessionId)
    }

    var idleCompactEnabled by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)) }
    var idleCompactMinutes by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getIdleCompactMinutes(context)) }
    var idleCompactMinTokensK by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getIdleCompactMinTokensK(context)) }
    var orchV2AllowedState by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isOrchV2Allowed(context)) }
    fun isV2ActiveMain(main: AgentSession?): Boolean =
        main != null && orchV2AllowedState && orchV2Engine.accepts(main)
    fun isV2Busy(sess: AgentSession?): Boolean {
        orchV2Tick
        if (!isV2ActiveMain(sess)) return false
        val snap = orchV2Engine.uiBoardSnapshot(sess!!.id) ?: return false
        return snap.mainBusy || snap.lanes.any { it.stateName == "RUNNING" }
    }
    fun isV2ActiveSession(sess: AgentSession?): Boolean {
        if (sess == null || !orchV2AllowedState) return false
        val main = if (sess.isFolderMain) {
            sess
        } else {
            val fk = sess.groupFolderKey()
            if (fk.isBlank()) null
            else sessionRepo.sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == fk }
        }
        return main != null && orchV2Engine.accepts(main)
    }
    DisposableEffect(context) {
        val prefs = com.mbta.app.data.AppPrefs.uiPrefs(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            idleCompactEnabled = com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)
            idleCompactMinutes = com.mbta.app.data.AppPrefs.getIdleCompactMinutes(context)
            idleCompactMinTokensK = com.mbta.app.data.AppPrefs.getIdleCompactMinTokensK(context)
            orchV2AllowedState = com.mbta.app.data.AppPrefs.isOrchV2Allowed(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncHeadlessCompactedSessions(compactedIds: Set<String> = emptySet()) {
        val pendingIds = compactedIds + com.mbta.app.service.IdleCompactScheduler.consumePendingHeadlessCompactedIds()
        val busyIds = sendingMap.filterValues { it }.keys
        sessionRepo.syncCompactedFromStorage(compactedIds = pendingIds, busyIds = busyIds)
    }

    fun triggerIdleCompactIfDue() {
        if (!com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)) return
        if (com.mbta.app.service.IdleCompactScheduler.isHeadlessRunning) return
        val idleMs = com.mbta.app.data.AppPrefs.getIdleCompactMinutes(context) * 60_000L
        val minTokens = com.mbta.app.data.AppPrefs.getIdleCompactMinTokens(context)
        val jobs = sessionCompactor.compactIdle(System.currentTimeMillis(), idleMs, minTokens)
        if (jobs.isEmpty()) return
        com.mbta.app.service.AgentKeepAliveService.start(context, "유휴 세션 ${jobs.size}개 자동 컴팩트 중...")
        scope.launch {
            try {
                jobs.forEach { it.join() }
            } finally {
                if (sendingMap.values.none { it }) {
                    com.mbta.app.service.AgentKeepAliveService.stop(context)
                }
            }
        }
    }

    val idleLifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    val latestTriggerIdleCompact by rememberUpdatedState { triggerIdleCompactIfDue() }
    val latestSyncHeadlessCompacted by rememberUpdatedState { ids: Set<String> -> syncHeadlessCompactedSessions(ids) }
    DisposableEffect(idleLifecycleOwner) {
        fun registerForegroundHandler() {
            com.mbta.app.service.IdleCompactScheduler.registerHandler {
                scope.launch { latestTriggerIdleCompact() }
            }
        }
        com.mbta.app.service.IdleCompactScheduler.registerHeadlessCompactedListener { ids ->
            scope.launch { latestSyncHeadlessCompacted(ids) }
        }
        if (idleLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            registerForegroundHandler()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> registerForegroundHandler()
                Lifecycle.Event.ON_RESUME -> {
                    latestSyncHeadlessCompacted(emptySet())
                    registerForegroundHandler()
                }
                Lifecycle.Event.ON_STOP -> {
                    // 백그라운드 진입 즉시 포그라운드 핸들러를 해제해 알람이 헤드리스 포그라운드 서비스로 실행되게 함
                    com.mbta.app.service.IdleCompactScheduler.registerHandler(null)
                }
                else -> Unit
            }
        }
        idleLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            idleLifecycleOwner.lifecycle.removeObserver(observer)
            com.mbta.app.service.IdleCompactScheduler.registerHandler(null)
            com.mbta.app.service.IdleCompactScheduler.registerHeadlessCompactedListener(null)
        }
    }

    val idleBusyKey = sendingMap.filterValues { it }.keys.sorted()
    val idleActivityKey = sessions.map {
        "${it.id}:${it.archived}:${it.pendingRequestId.isNotBlank()}:${it.messages.size}:${com.mbta.app.chat.ContextCompaction.estimateTokens(it.messages)}:${it.lastActivityTimestamp()}"
    }
    LaunchedEffect(idleCompactEnabled, idleCompactMinutes, idleCompactMinTokensK, idleBusyKey, idleActivityKey, isAppForegroundState) {
        if (!idleCompactEnabled) {
            com.mbta.app.service.IdleCompactScheduler.cancel(context)
            return@LaunchedEffect
        }
        val now = System.currentTimeMillis()
        val idleMs = idleCompactMinutes * 60_000L
        val minTokens = com.mbta.app.chat.ContextCompaction.minTokensFromK(idleCompactMinTokensK)
        val nextAt = com.mbta.app.chat.ContextCompaction.nextIdleCompactAtMs(
            sessions = sessions,
            nowMs = now,
            idleMs = idleMs,
            busyIds = idleBusyKey.toSet(),
            minTokens = minTokens
        )
        when {
            nextAt == null -> com.mbta.app.service.IdleCompactScheduler.cancel(context)
            nextAt <= now && isAppForegroundState -> triggerIdleCompactIfDue()
            else -> com.mbta.app.service.IdleCompactScheduler.schedule(context, nextAt)
        }
    }

    fun compactFolderTeam(mainSession: AgentSession) {
        if (sendingMap[mainSession.id] == true) {
            showToast("메인창 작업이 끝난 뒤 압축해 주세요", false)
            return
        }
        val n = sessionCompactor.compactFolder(mainSession, onlyLong = false)
        if (n == 0) showToast("압축할 수 있는 팀 세션이 없습니다 (작업 중인 세션은 제외)", false)
        else showToast("팀 세션 ${n}개 압축을 시작합니다", false)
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
                activeFolderKey = null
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
        // v2 오케스트레이터는 pendingRequestId 를 쓰지 않으므로, pendingRequestId 가 있으면 v2 활성 폴더 메인이라도 일반 전송 되받기를 수행
        val pending = sessions.filter { it.pendingRequestId.isNotBlank() }
        var attached = 0
        for (sess in pending) {
            val conn = connections.find { it.id == sess.connectionId && it.enabled }
            if (conn != null) { chatRunner.reattach(sess, conn); attached++ }
        }
        android.util.Log.i("MbtARefresh", "되받기: 대기 ${pending.size}개 중 ${attached}개 시도 (연결 ${connections.size}개, 복귀 $returnCount)")
        // v2 활성 폴더 메인은 v1 대기열 비우기 경로를 타지 않도록 정리
        sessions.filter { isV2ActiveMain(it) && chatRunner.queueOf(it.id).isNotEmpty() }.forEach { v2Main ->
            chatRunner.setQueue(v2Main.id, emptyList())
        }
        // 되살린 대기열을 이어 보냄 (되받을 세션·전송 중인 세션은 건너뜀)
        chatRunner.drainRestoredQueues()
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
            activeFolderKey = null
            activeSessionId = session.id
            store.saveActiveSessionId(session.id)
        } else deliverHandoff(transfer, session.id)
    }

    fun deleteSession(session: AgentSession) {
        // 실행 중이면 먼저 멈춤 (웹 창 중지·브릿지 취소·폴더 메인이면 이번 오케 서브·v2 작업 정지 포함). 대기열은 보내지 않음
        val conn = connections.find { it.id == session.connectionId }
        val v2Active = isV2ActiveMain(session)
        if (conn != null && (chatState.sendingMap[session.id] == true || chatState.activeJobs.containsKey(session.id))) {
            chatRunner.cancelSessionTask(session, conn, drainQueue = false)
        } else if (v2Active && (isV2Busy(session) || orchV2Engine.uiBoardSnapshot(session.id)?.lanes.orEmpty().isNotEmpty())) {
            cancelV2OpenTasks(session.id)
        }
        chatState.forgetSession(session.id)
        val releasedKey = com.mbta.app.model.webSessionKey(session.connectionId.orEmpty(), session.id)
        webHost.releaseWebView(releasedKey)
        forgetWebApplied(releasedKey)
        com.mbta.app.data.AppPrefs.setGeminiTaskSession(context, session.id, false)
        val remainingInProject = validProjectSessions.filterNot { it.id == session.id }
        sessionRepo.updateUnsaved { list -> list.filterNot { it.id == session.id } }
        if (activeSessionId == session.id) {
            activeSessionId = remainingInProject.firstOrNull()?.id ?: ""
            store.saveActiveSessionId(activeSessionId)
        }
        sessionRepo.save()
    }

    fun clearSessionMessages(session: AgentSession) {
        val key = com.mbta.app.model.webSessionKey(session.connectionId.orEmpty(), session.id)
        forgetWebApplied(key)
        // 웹 창을 남기면 다음 전송이 그 창의 예전 대화를 그대로 이어 씀. 닫고, 다음 전송은 웹·브리지 모두 새 대화로 시작
        webHost.releaseWebView(key)
        sessionRepo.update { list ->
            list.map {
                if (it.id == session.id) it.copy(webConversationUrl = "", cliSessionId = "", freshConversation = true, messages = emptyList()) else it
            }
        }
    }

    fun notifySubBatchResult(updated: Int, skipped: Int) {
        when {
            skipped > 0 && updated > 0 -> showToast("유휴 서브 ${updated}개에 반영 (실행 중 ${skipped}개 제외)", true)
            skipped > 0 -> showToast("실행 중인 서브 ${skipped}개는 완료 후 유지됩니다", false)
            updated > 1 -> showToast("유휴 서브 ${updated}개에 AI·모델 일괄 반영", false)
        }
    }

    // 모델·effort 는 여기서 저장만 하고, 웹 화면에는 다음 명령을 보내기 직전에 적용 (AgentGateway)
    fun selectModelForSession(session: AgentSession, conn: AiConnection, model: String) {
        val fk = session.groupFolderKey()
        if (!session.isFolderMain && fk.isNotBlank() && sessionRepo.sessions.any { it.isFolderMain && it.groupFolderKey() == fk }) {
            var res = com.mbta.app.orch.FolderSubSyncResult(emptyList(), 0, 0)
            sessionRepo.update { list ->
                res = com.mbta.app.orch.applySubModelToFolder(
                    sessions = list,
                    folderKey = fk,
                    conn = conn,
                    model = model,
                    isBusy = { id -> id != session.id && sendingMap[id] == true }
                )
                res.sessions
            }
            notifySubBatchResult(res.updatedSubCount, res.skippedBusyCount)
            return
        }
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
        val fk = session.groupFolderKey()
        if (!session.isFolderMain && fk.isNotBlank() && sessionRepo.sessions.any { it.isFolderMain && it.groupFolderKey() == fk }) {
            var res = com.mbta.app.orch.FolderSubSyncResult(emptyList(), 0, 0)
            sessionRepo.update { list ->
                res = com.mbta.app.orch.applySubModelToFolder(
                    sessions = list,
                    folderKey = fk,
                    conn = conn,
                    model = updatedModel,
                    effort = effort,
                    isBusy = { id -> id != session.id && sendingMap[id] == true }
                )
                res.sessions
            }
            notifySubBatchResult(res.updatedSubCount, res.skippedBusyCount)
            return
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

    /** 웹·CLI 에서 읽은 대화를 앱의 세션에 반영 */
    fun applyFetched(sessionId: String, raw: List<ChatMessage>) {
        // 중지·실패한 인수인계 요약의 요청과 답은 앱 대화에 가져오지 않음
        val fetched = HandoffText.withoutSummaryExchange(raw)
        if (sendingMap[sessionId] == true) return
        val latest = sessions.find { it.id == sessionId } ?: return
        if (!RemoteMerge.appliesTo(latest)) return
        val merged = RemoteMerge.merge(latest.messages, fetched) ?: return
        val resolvedChecking = latest.messages.lastOrNull()?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } == true &&
            merged.lastOrNull()?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } != true
        sessionRepo.update { list ->
            list.map {
                if (it.id != sessionId) it
                else it.copy(messages = merged, pendingRequestId = if (resolvedChecking) "" else it.pendingRequestId)
            }
        }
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
        } else if (!conn.usesHiddenWebBridge() && conn.kind == ConnectionKind.REMOTE_CONTROL) {
            val bridgeKind = conn.bridgeKind()
            scope.launch {
                val fetched = GitBridgeClient.fetchSessionMessagesWithId(
                    kind = bridgeKind,
                    sessionId = sess.cliSessionId,
                    agentName = conn.name,
                    mbtaSessionId = sess.id
                )
                if (sess.cliSessionId.isBlank() && fetched.cliSessionId.isNotBlank()) {
                    sessionRepo.updateSession(sess.id) { it.copy(cliSessionId = fetched.cliSessionId) }
                }
                mergeFetched(fetched.messages)
            }
        }
    }

    fun findFolderMain(folderKey: String): AgentSession? {
        val norm = normalizedFolderKey(folderKey)
        return sessionRepo.sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == norm }
    }

    /** 고른 AI·모델로 폴더 메인창(세션 목록에는 안 보임)을 만들거나 바꿈 */
    /**
     * 세션의 AI(연결·모델)를 바꿈. 연결이 바뀌면 예전 AI 의 대화에 이어 붙지 않게 웹 대화 주소·CLI 세션·effort 를 비우고,
     * 새 AI 가 앱 기록을 받지 않는 연결(웹·CLI)이면 다음 전송에 앞 대화 원문을 붙이게 표시함 (API 는 기록을 늘 보내므로 안 붙임)
     */
    fun changeSessionAi(sessionId: String, conn: AiConnection, model: String, extra: (AgentSession) -> AgentSession = { it }) {
        sessionRepo.updateSession(sessionId) {
            val changedAi = it.connectionId != conn.id
            extra(it.copy(
                connectionId = conn.id,
                selectedModel = model,
                selectedEffort = if (changedAi) "" else it.selectedEffort,
                webConversationUrl = if (changedAi) "" else it.webConversationUrl,
                cliSessionId = if (changedAi) "" else it.cliSessionId,
                carryTranscript = if (changedAi) it.messages.isNotEmpty() && conn.forgetsAppHistory() else it.carryTranscript
            ))
        }
    }

    fun setFolderMain(
        folderKey: String,
        conn: AiConnection,
        model: String,
        subConn: AiConnection = conn,
        subModel: String = model
    ) {
        val norm = normalizedFolderKey(folderKey)
        if (norm.isBlank()) return
        val existing = findFolderMain(norm)
        if (existing != null) {
            changeSessionAi(existing.id, conn, model) { it.copy(mainAiChosen = true) }
            var res = com.mbta.app.orch.FolderSubSyncResult(emptyList(), 0, 0)
            sessionRepo.update { list ->
                res = com.mbta.app.orch.applySubModelToFolder(
                    sessions = list,
                    folderKey = norm,
                    conn = subConn,
                    model = subModel,
                    isBusy = { id -> sendingMap[id] == true }
                )
                res.sessions
            }
            notifySubBatchResult(res.updatedSubCount, res.skippedBusyCount)
            return
        }
        val firstMember = sessionRepo.sessions.firstOrNull { it.groupFolderKey() == norm }
        sessionRepo.update {
            it + AgentSession(
                id = java.util.UUID.randomUUID().toString(),
                projectId = firstMember?.projectId ?: "default",
                title = "${com.mbta.app.model.folderDisplayName(norm).ifBlank { "폴더" }} 메인창",
                connectionId = conn.id,
                selectedModel = model,
                subConnectionId = subConn.id,
                subModel = subModel,
                workDir = norm,
                isFolderMain = true,
                mainAiChosen = true
            )
        }
    }

    /** 메인창을 엶. 메인이 없으면(그냥 폴더) 입력이 막힌 빈 메인창을 보이고, 입력창을 누르면 메인 AI 를 고름 */
    fun openFolderMain(folderKey: String) {
        activeFolderKey = folderKey
        findFolderMain(folderKey)?.let { unreadDoneSessions.remove(it.id) }
    }

    /** 펼친 폴더 탭과 본문이 어긋나지 않게, 본문이 다른 폴더를 보이면 이 폴더의 세션으로 바꿈 (작업은 취소하지 않음) */
    fun showFolderBody(entry: SessionNavEntry.FolderGroup) {
        val id = folderBodyTarget(entry.folderKey, entry.sessions, activeFolderKey, primarySession?.id, lastSeenInFolder[entry.folderKey]) ?: return
        unreadDoneSessions.remove(id)
        activeFolderKey = null
        activeSessionId = id
        store.saveActiveSessionId(id)
    }

    /** 폴더를 누르면 전용 메인창을 띄우며 펼치고, 메인창을 보는 중에 다시 누르면 접음 */
    fun clickFolder(entry: SessionNavEntry.FolderGroup) {
        if (expandedFolderKey == entry.folderKey && activeFolderKey == entry.folderKey) {
            expandedFolderKey = null
            return
        }
        expandedFolderKey = entry.folderKey
        openFolderMain(entry.folderKey)
        // 메인창 AI 를 먼저 골라야 하면(선택창) 그동안 본문은 이 폴더의 세션을 보임
        if (activeFolderKey != entry.folderKey) showFolderBody(entry)
    }

    // 본문이 바뀌면(검색·알림·세션 선택 등) 펼쳐 둔 폴더 탭을 본문이 속한 폴더로 맞추고, 폴더별 마지막 세션을 기억
    // 앱을 다시 켜서 그 세션 화면이 보이게 되면 '새 결과' 표시를 내림 (백그라운드에서 끝난 답)
    LaunchedEffect(activeSessionId, activeFolderKey, isAppForegroundState) {
        if (isAppForegroundState && activeFolderKey == null) unreadDoneSessions.remove(activeSessionId)
    }
    // adb 진단: 화면이 읽을 값·동작을 내놓음 (진단이 꺼져 있으면 아무도 읽지 않음) / 시작 창과 창 전환을 사건 로그로 알림
    androidx.compose.runtime.SideEffect {
        AppProbe.bind(AppProbe.Handle(
            repo = sessionRepo, chatState = chatState,
            activeSessionId = { activeSessionId }, activeFolderKey = { activeFolderKey }, foreground = { isAppForegroundState },
            openSession = { id -> unreadDoneSessions.remove(id); activeFolderKey = null; activeSessionId = id; store.saveActiveSessionId(id) },
            openFolder = { key -> openFolderMain(key) },
            sendText = { sid, text ->
                val sess = sessionRepo.sessions.find { it.id == sid }
                val conn = sess?.let { s -> connections.filter { it.enabled }.find { it.id == s.connectionId } }
                if (sess != null && conn != null) { chatRunner.send(sess, conn, text); true } else false
            },
            enabledConnections = { enabledConnections }
        ))
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AppProbe.unbind() } }
    LaunchedEffect(Unit) {
        com.mbta.app.util.AppEvents.emit("startup-window") {
            "kind=${if (activeFolderKey != null) "folderMain" else "session"} session=${activeSessionId.take(8)} savedFolder=${store.loadActiveFolderKey().isNotBlank()}"
        }
    }
    LaunchedEffect(activeSessionId, activeFolderKey) {
        com.mbta.app.util.AppEvents.emit("window") { "kind=${if (activeFolderKey != null) "folderMain" else "session"} session=${activeSessionId.take(8)}" }
    }
    // 앱을 켤 때 정리한 낡은 흐름도 실패 기록을 한 번 알림
    LaunchedEffect(Unit) {
        com.mbta.app.util.AppEvents.emit("tidy-restore") { "removed=${sessionRepo.tidiedOnRestore}" }
        if (sessionRepo.tidiedOnRestore > 0) showToast("흐름도의 낡은 실패·정지 기록 ${sessionRepo.tidiedOnRestore}개를 정리했습니다", false)
    }
    // 앱을 다시 켠 뒤 브리지·웹에서 계속 돌던 서브 일이 끝났는지 살펴 단계 상태에 반영하고 메인 취합으로 이어 감 (판단·실행은 오케가 함)
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(4000L)
            val hasV1OrchMain = sessionRepo.sessions.any { main -> main.isFolderMain && !isV2ActiveMain(main) }
            if (hasV1OrchMain) {
                runCatching { latestFolderOrchestrator.reconcileRunning() }
            }
        }
    }
    // 오케 폴더의 메인·서브를 열면 사용자 조치 없이 되는 실패 단계를 한 번 자동으로 다시 보냄 (판단·실행은 오케가 함)
    LaunchedEffect(activeSessionId, activeFolderKey) {
        val opened = activeFolderKey?.let { findFolderMain(it)?.id } ?: activeSessionId
        val openedSess = sessionRepo.sessions.find { it.id == opened }
        if (opened.isNotBlank() && !isV2ActiveSession(openedSess)) {
            folderOrchestrator.onSessionOpened(opened)
        }
    }
    LaunchedEffect(primarySession?.id, activeFolderKey) {
        val cur = primarySession
        if (activeFolderKey == null && cur != null) lastSeenInFolder[cur.groupFolderKey()] = cur.id
        val groups = groupSessionsByFolder(validProjectSessions, sessionSortMode, orchFolders).filterIsInstance<SessionNavEntry.FolderGroup>()
        expandedFolderKey = syncedExpandedFolder(expandedFolderKey, activeFolderKey, cur?.id, groups)
    }

    // 폴더 하위 세션의 질문은 메인창에 바로가기로만 보이고, 답은 그 서브 화면에서 함
    //  - 웹: 이번 오케에 참여 중인 서브의 질문 카드 / CLI·API: 오케 결과가 `<<ASK>>` 질문으로 끝나 '질문 대기'로 남은 서브
    fun lastAskJson(w: com.mbta.app.model.AgentSession): String? =
        w.messages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.let { com.mbta.app.chat.askJsonOf(it.content) }
    /** [folderMain] 메인창에 바로가기로 보일 서브 질문 (없으면 null). 답은 그 서브에 들어가서 함 */
    fun workerQuestionFor(folderMain: com.mbta.app.model.AgentSession): com.mbta.app.chat.WorkerQ? {
        if (isV2ActiveMain(folderMain)) return null
        val folderKey = folderMain.groupFolderKey()
        val candidates = sessions.map { w ->
            val wConn = connections.find { it.id == w.connectionId }
            val last = w.messages.lastOrNull()
            com.mbta.app.chat.WorkerQCandidate(
                id = w.id, title = w.title, folderKey = w.groupFolderKey(), isFolderMain = w.isFolderMain,
                sending = sendingMap[w.id] == true, usesWeb = wConn?.usesHiddenWebBridge() != false,
                webCard = webQuestionMap[w.id],
                askJson = lastAskJson(w),
                askMsgTime = last?.timestamp ?: 0L
            )
        }
        return com.mbta.app.chat.pickWorkerQuestion(
            folderKey, chatState.folderActiveWorkerIds[folderMain.id].orEmpty(),
            folderMain.flowChart?.askingSince().orEmpty(), candidates
        )
    }
    /**
     * 오케 서브에서 직접 질문(CLI·API `<<ASK>>`)에 답하면 흐름 차트 단계를 '진행'으로, 서브가 끝나면 결과(완료·질문 대기·오류)로 맞춤.
     * 완료되고 다른 서브가 모두 쉬면 메인에게 자동으로 알려 취합·다음 진행을 이어 감
     */
    fun trackSubAnswer(sub: com.mbta.app.model.AgentSession) {
        if (sub.isFolderMain) return
        val main = findFolderMain(sub.groupFolderKey())?.takeIf { isFolderOrch(it) } ?: return
        if (isV2ActiveMain(main)) return
        if (main.flowChart?.askingSince()?.containsKey(sub.id) != true) return
        val wid = sub.id
        sessionRepo.updateSession(main.id) { m -> m.flowChart?.let { m.copy(flowChart = it.resumeAsking(wid)) } ?: m }
        scope.launch {
            var waited = 0
            while (sendingMap[wid] != true && waited < 20) { kotlinx.coroutines.delay(250L); waited++ }
            while (sendingMap[wid] == true) kotlinx.coroutines.delay(1000L)
            val last = sessions.find { it.id == wid }?.messages?.lastOrNull()
            val status = when {
                last == null || last.isError -> com.mbta.app.model.FLOW_FAILED
                last?.role != MessageRole.ASSISTANT -> com.mbta.app.model.FLOW_STOPPED
                com.mbta.app.chat.askJsonOf(last?.content.orEmpty()) != null -> com.mbta.app.model.FLOW_ASKING
                // 서브가 스스로 막힘·실패로 판정하면 오케 실행과 같이 완료로 보이지 않게
                com.mbta.app.orch.subVerdict(last?.content.orEmpty()) in setOf("막힘", "실패") -> com.mbta.app.model.FLOW_FAILED
                else -> com.mbta.app.model.FLOW_DONE
            }
            sessionRepo.updateSession(main.id) { m -> m.flowChart?.let { m.copy(flowChart = it.settleSession(wid, status)) } ?: m }
            val mainNow = sessions.find { it.id == main.id } ?: return@launch
            val resultText = last?.content.orEmpty()
            val finished = status == com.mbta.app.model.FLOW_DONE || status == com.mbta.app.model.FLOW_FAILED
            val failed = status == com.mbta.app.model.FLOW_FAILED
            // 질문 때문에 취합을 미룬 라운드가 있으면: 이 서브의 결과를 보관분에 합치고, 마지막 대기 서브가 끝났을 때만 메인이 한 번 취합
            if (chatState.deferredOf(main.id).any { wid in it.pending }) {
                if (!finished && status != com.mbta.app.model.FLOW_STOPPED) return@launch // 또 질문함: 계속 대기
                val settled = chatState.settleDeferred(main.id, wid, if (finished) resultText else com.mbta.app.orch.WORKER_STOPPED, failed || !finished)
                val mainConn = connections.find { it.id == mainNow.connectionId && it.enabled } ?: return@launch
                // 메인이 다른 라운드로 바쁘면 보내지 않음: 보관분은 준비된 채 남고 그 라운드가 끝날 때 오케가 이어 취합
                if (settled?.ready == true && sendingMap[main.id] != true) chatRunner.send(mainNow, mainConn, subAnsweredNote(sub.title, resultText, failed, merged = true))
                return@launch
            }
            // 보관한 라운드가 없으면(예전 방식): 완료뿐 아니라 막힘·실패로 끝나도 메인에게 결과를 넘김.
            // 메인이 바쁘거나 다른 서브가 아직 진행·질문 대기면 메인 큐에 넣어 두고 메인이 쉴 때 이어 보냄 (예전에는 버려졌음)
            if (finished) latestFolderOrchestrator.handSubResultToMain(main.id, subAnsweredNote(sub.title, resultText, failed))
        }
    }
    /** 알림을 눌렀을 때: 그 세션을 열고, 알림 버튼 답이 있으면 바로 보냄 */
    fun applyNotificationAction(targetSid: String, replyText: String?) {
        val targetSess = sessions.find { it.id == targetSid } ?: return
        // 오케 폴더의 메인·서브 알림은 메인창을 엶 (버튼 답은 아래에서 그 세션으로 보냄)
        val folder = notificationFolderKey(targetSess.id, sessions)
        if (folder != null) {
            activeFolderKey = folder
            sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == folder }?.let { unreadDoneSessions.remove(it.id) }
        } else {
            activeFolderKey = null
            activeSessionId = targetSess.id
            store.saveActiveSessionId(targetSess.id)
        }
        unreadDoneSessions.remove(targetSess.id)
        if (replyText.isNullOrBlank()) return
        val targetConn = connections.find { it.id == targetSess.connectionId } ?: return
        val isPermChoice = replyText in setOf("허용", "허용 안 함", "항상 허용", "거부")
        // 서브 화면에서 답할 때와 같이 오케 서브의 질문 답이면 흐름도 단계를 맞추고 끝나면 메인에 넘김 (아니면 아무 일 안 함)
        if (isPermChoice && targetConn.usesHiddenWebBridge()) {
            gateway.clickWebActionButton(com.mbta.app.model.webSessionKey(targetConn.id, targetSess.id), replyText) { clicked ->
                if (!clicked) { chatRunner.send(targetSess, targetConn, replyText); trackSubAnswer(targetSess) }
            }
        } else {
            chatRunner.send(targetSess, targetConn, replyText)
            trackSubAnswer(targetSess)
        }
    }

    // 앱이 이미 떠 있을 때는 화면이 앞으로 오기를 기다리지 않고 알림 버튼 답을 바로 처리 (화면이 멈춰 있으면 화면을 열 때까지 안 보내지던 문제)
    // 처음 그릴 때의 함수를 붙잡지 않게 늘 마지막으로 그린 화면의 함수를 부름
    val latestNotificationAction by rememberUpdatedState<(String, String?) -> Unit> { sid, reply -> applyNotificationAction(sid, reply) }
    DisposableEffect(Unit) {
        NotificationActionBridge.handler = { sid, reply -> latestNotificationAction(sid, reply) }
        onDispose { NotificationActionBridge.handler = null }
    }

    // 앱이 꺼져 있다가 알림으로 시작된 경우: 시작 인텐트에 담긴 값을 처리
    LaunchedEffect(pendingNotifSessionId, pendingNotifReply) {
        val targetSid = pendingNotifSessionId ?: return@LaunchedEffect
        val replyPair = pendingNotifReply
        applyNotificationAction(targetSid, replyPair?.takeIf { it.first == targetSid }?.second)
        onConsumeNotifAction()
    }

    /** 폴더의 프로젝트 흐름 차트 및 '!' 오류 일괄 배너. 둘 다 없으면 아무것도 그리지 않음 */
    @Composable
    fun FolderFlow(folderKey: String, modifier: Modifier) {
        val main = findFolderMain(folderKey) ?: return
        val normKey = normalizedFolderKey(folderKey)
        val chart = main.flowChart?.takeIf { it.steps.isNotEmpty() }
        val errorSubs = sessions.filter { s ->
            !s.isFolderMain && s.groupFolderKey() == normKey &&
                !isSessionWorking(s, sendingMap[s.id] == true) &&
                s.messages.lastOrNull()?.isError == true
        }
        val attentionSteps = chart?.steps?.filter { it.status() == com.mbta.app.model.FlowStatus.ATTENTION }.orEmpty()
        val bannerErrorCount = if (errorSubs.isNotEmpty()) errorSubs.size else attentionSteps.size
        if (chart == null && bannerErrorCount == 0) return
        fun edit(change: (com.mbta.app.model.FlowChart) -> com.mbta.app.model.FlowChart) {
            sessionRepo.updateSession(main.id) { s ->
                s.flowChart?.let { s.copy(flowChart = change(it), prevFlowChart = it) } ?: s
            }
        }
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (chart != null) {
                // 지금 일하는 서브가 맡은 단계는 '진행'으로 보임 (저장된 기록은 그대로)
                val workingIds = sessions.filter { !it.isFolderMain && it.groupFolderKey() == normKey && sendingMap[it.id] == true }.map { it.id }.toSet()
                FlowChartPanel(
                    chart = chart.withWorkingOwners(workingIds),
                    sessionTitles = sessions.filterNot { it.isFolderMain }.associate { it.id to it.title },
                    subConnections = normKey.let { key ->
                        sessions.filter { !it.isFolderMain && it.groupFolderKey() == key }
                            .associate { s -> s.id to enabledConnections.find { it.id == s.connectionId } }
                    },
                    unreadDoneIds = unreadDoneSessions.filterValues { it }.keys,
                    collapsed = folderKey in flowCollapsed,
                    onToggle = {
                        flowCollapsed = if (folderKey in flowCollapsed) flowCollapsed - folderKey else flowCollapsed + folderKey
                        com.mbta.app.data.AppPrefs.setFlowCollapsedFolders(context, flowCollapsed)
                    },
                    onOpenSession = { id ->
                        sessions.find { it.id == id }?.let { sess ->
                            unreadDoneSessions.remove(sess.id)
                            activeFolderKey = null
                            activeSessionId = sess.id
                            store.saveActiveSessionId(sess.id)
                            refreshSessionFromRemote(sess)
                        }
                    },
                    onRename = { stepId, title -> edit { it.rename(stepId, title) } },
                    onDelete = { stepId -> edit { it.delete(stepId) } },
                    onClearAttention = { stepId -> edit { it.clearAttention(stepId) } },
                    onToggleArchive = { stepId -> edit { if (it.step(stepId)?.archived == true) it.unarchiveStep(stepId) else it.archiveStep(stepId) } },
                    onCompactFolder = { compactFolderTeam(main) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (bannerErrorCount > 0) {
                FolderErrorBanner(
                    errorCount = bannerErrorCount,
                    onRetryAll = {
                        val targets = com.mbta.app.orch.collectFolderErrorRetryTargets(sessionRepo.sessions, folderKey) {
                            isSessionWorking(it, sendingMap[it.id] == true)
                        }
                        if (targets.stepIds.isNotEmpty() && targets.mainSession != null && !isV2ActiveMain(targets.mainSession)) {
                            folderOrchestrator.retrySteps(targets.mainSession, targets.stepIds, auto = false)
                        }
                        targets.fallbackSubs.forEach { sub ->
                            val prompt = sub.messages.lastOrNull { it.role == com.mbta.app.model.MessageRole.USER }?.content
                            val subConn = enabledConnections.find { it.id == sub.connectionId }
                            if (!prompt.isNullOrBlank() && subConn != null) {
                                chatRunner.sendQueued(sub, subConn, prompt)
                            }
                        }
                    },
                    onDismissAll = {
                        var cleared = 0
                        sessionRepo.update { list ->
                            val res = com.mbta.app.orch.dismissFolderSubErrors(list, folderKey) {
                                isSessionWorking(it, sendingMap[it.id] == true)
                            }
                            cleared = res.clearedCount
                            res.sessions
                        }
                        if (cleared > 0) showToast("오류 ! 표시 ${cleared}개를 해제했습니다", false)
                    }
                )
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
                syncHeadlessCompactedSessions()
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
        orchV2Engine.onAppResume()
        // 화면과 숨은 웹 창을 붙인 뒤에, 보고 있는 세션 우선 + 종료되지 않은 다른 모든 세션 바로 리프레시
        kotlinx.coroutines.delay(500L)
        val priority = listOfNotNull(primarySession)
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
        } else if (sess.cliSessionId.isNotBlank() ||
            (conn.kind == ConnectionKind.REMOTE_CONTROL &&
                (sess.pendingRequestId.isNotBlank() || sess.messages.lastOrNull()?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } == true))
        ) {
            if (sess.cliSessionId.isNotBlank()) {
                val bridgeKind = conn.bridgeKind()
                applyFetched(sess.id, GitBridgeClient.fetchSessionMessages(bridgeKind, sess.cliSessionId, conn.name))
            }
            val afterCli = sessions.find { it.id == sess.id }
            val lastCli = afterCli?.messages?.lastOrNull()
            if (afterCli != null && lastCli != null && com.mbta.app.model.InterruptedMessages.isChecking(lastCli)) {
                if (afterCli.pendingRequestId.isNotBlank() && conn.kind == ConnectionKind.REMOTE_CONTROL) {
                    // pendingRequestId 가 남아 있으면 브릿지 재시작·만료·완료 여부를 /job_status 로 재확인 (일시 단절 후 자동 복구)
                    chatRunner.reattach(afterCli, conn)
                } else {
                    val stillRunning = gateway.isBridgeRunning(sess.id)
                    if (!stillRunning) {
                        sessionRepo.update { list ->
                            list.map { s ->
                                if (s.id != sess.id) s else s.copy(
                                    pendingRequestId = "",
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
            listOfNotNull(primarySession)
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

    val isLandscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // 지금 보고 있는 세션 (설정·웹 화면이 덮고 있으면 없음) — 답변 확인 간격을 정함
    val viewedWebKeys: Set<String> = if (showSettings || loginConnection != null) emptySet() else {
        listOfNotNull(primarySession).mapNotNull { s ->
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
                    sessionSortMode = sessionSortMode,
                    onSessionSortModeChanged = { mode ->
                        sessionSortMode = mode
                        com.mbta.app.data.AppPrefs.setSessionSortMode(context, mode)
                    },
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
                    onDeleteSkill = { skillId ->
                        customSkills = customSkills.filterNot { it.id == skillId }
                        store.saveCustomSkills(customSkills)
                    },
                    onLoginConnection = { conn -> loginConnection = conn },
                    totalTokens = totalTokensAll,
                    onOpenTokenDashboard = { showTokenDashboard = true },
                    onOpenWiki = { showWiki = true },
                    orchV2StatusSummary = remember(orchV2Tick, showSettings) { orchV2Engine.overallStatusSummary() },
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
                val navEntries = remember(validProjectSessions, sessionSortMode, orchFolders, folderMainRecent) {
                    groupSessionsByFolder(validProjectSessions, sessionSortMode, orchFolders, folderMainRecent)
                }
                val shownExpandedKey = visibleExpandedFolder(expandedFolderKey) { isFolderOrch(findFolderMain(it)) }
                val expandedGroup = navEntries.filterIsInstance<SessionNavEntry.FolderGroup>()
                    .find { it.folderKey == shownExpandedKey }
                val tabListState = rememberLazyListState()
                val tabReorder = rememberDragReorderState(
                    listState = tabListState,
                    canMove = { key -> navEntries.any { it.key == key } },
                    onMove = { fromKey, toKey ->
                        sessionRepo.updateUnsaved { list -> reorderSessionsByNavKey(list, fromKey, toKey) }
                    }
                )
                // 상단 목록 위치: 앱으로 돌아오거나 화면 폭이 바뀌거나 앱을 켰을 때 선택된 카드가 보이게 함. 이미 보이면 움직이지 않음.
                // 이 효과의 키에는 세션 상태(진행·완료·정렬)를 넣지 않아, 사용자가 밀어 보는 중에는 상태 변화로 저절로 움직이지 않음
                val screenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
                val selectedKeyNow = selectedNavKey(navEntries, activeFolderKey, primarySession?.id)
                val latestEntries by androidx.compose.runtime.rememberUpdatedState(navEntries)
                LaunchedEffect(selectedKeyNow, isAppForegroundState, screenWidthDp, navEntries.isNotEmpty()) {
                    if (!isAppForegroundState) return@LaunchedEffect
                    val key = selectedKeyNow ?: return@LaunchedEffect
                    // 첫 배치가 끝나 카드 위치를 알 때까지 기다림 (배치 전에 스크롤하면 보이는 카드도 맨 앞으로 끌려 옴)
                    kotlinx.coroutines.withTimeoutOrNull(1000L) {
                        androidx.compose.runtime.snapshotFlow { tabListState.layoutInfo.visibleItemsInfo.size }.first { it > 0 }
                    } ?: return@LaunchedEffect
                    if (tabListState.isScrollInProgress) return@LaunchedEffect
                    val info = tabListState.layoutInfo
                    val index = latestEntries.indexOfFirst { it.key == key }
                    val item = info.visibleItemsInfo.firstOrNull { it.key == key }
                    val visible = item != null && tabCardFullyVisible(item.offset, item.size, info.viewportStartOffset, info.viewportEndOffset)
                    scrollTargetForSelected(index, latestEntries.size, visible)?.let { tabListState.animateScrollToItem(it) }
                }
                // 카드 순서가 바뀌어도(최근순 정렬 등) 보던 자리를 그대로: 맨 앞에 보이던 카드가 옮겨 가도 목록이 따라가지 않게
                val orderMemo = remember { arrayOf<List<String>>(emptyList()) }
                val keysNow = navEntries.map { it.key }
                androidx.compose.runtime.SideEffect {
                    pinnedScrollAfterReorder(orderMemo[0], keysNow, tabListState.firstVisibleItemIndex, tabListState.firstVisibleItemScrollOffset)
                        ?.let { (i, o) -> tabListState.requestScrollToItem(i, o) }
                    orderMemo[0] = keysNow
                }
                fun selectSessionFromTab(sess: AgentSession) {
                    unreadDoneSessions.remove(sess.id)
                    activeFolderKey = null
                    activeSessionId = sess.id
                    store.saveActiveSessionId(sess.id)
                    refreshSessionFromRemote(sess)
                }

                val folderTrayBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)
                val folderBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                val selectedCardBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f)
                val selectedCardBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                var expandedTabBounds by remember(expandedFolderKey) { mutableStateOf<Pair<Float, Float>?>(null) }
                var trayLeftX by remember { mutableStateOf(0f) }

                // 최상단 1줄: [단독 세션 / 📁 폴더 그룹 (N) / +] + 우측 액션 아이콘 (검색·설정) — 폴더 펼침 시 아래 트레이와 하나로 연결
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = if (expandedGroup != null) 0.dp else 4.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        LazyRow(
                            state = tabListState,
                            modifier = Modifier
                                .weight(1f)
                                .reorderContainer(tabReorder, Orientation.Horizontal) { sessionRepo.save() },
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            items(navEntries, key = { it.key }) { entry ->
                                when (entry) {
                                    is SessionNavEntry.Single -> {
                                        val sess = entry.session
                                        val conn = enabledConnections.find { it.id == sess.connectionId }
                                        val isSelected = activeFolderKey == null && sess.id == primarySession?.id
                                        Surface(
                                            modifier = Modifier
                                                .padding(bottom = if (expandedGroup != null) 3.dp else 0.dp)
                                                .reorderItem(tabReorder, entry.key, Orientation.Horizontal),
                                            // 폴더와 같은 줄의 단독 세션을 고르면 펼친 폴더를 접음
                                            onClick = {
                                                expandedFolderKey = null
                                                selectSessionFromTab(sess)
                                            },
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (isSelected) {
                                                selectedCardBg
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
                                            },
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSelected) selectedCardBorder
                                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                                            )
                                        ) {
                                            val contentAlpha = if (isSelected) 1f else 0.52f
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                // 상태 배지(?, !, 작업중, 완료)는 비선택 탭에서도 어두워지지 않게 100% 유지
                                                SessionStatusBadge(sess, conn, sendingMap[sess.id] == true, unreadDoneSessions[sess.id] == true, sess.id in webQuestionMap)
                                                Row(
                                                    modifier = Modifier.alpha(contentAlpha),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                ) {
                                                    ProviderMarkIcon(connection = conn, size = 16.dp)
                                                    Text(
                                                        text = sess.title.trim().ifBlank { "세션" },
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface
                                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.widthIn(max = 100.dp)
                                                    )
                                                    Icon(
                                                        Icons.Default.Close,
                                                        contentDescription = "세션 삭제",
                                                        modifier = Modifier
                                                            .size(14.dp)
                                                            .clickable { sessionPendingDelete = sess },
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    is SessionNavEntry.FolderGroup -> {
                                        val isExpanded = shownExpandedKey == entry.folderKey
                                        val isOrchFolder = isFolderOrch(findFolderMain(entry.folderKey))
                                        val isFolderSelected = activeFolderKey == entry.folderKey
                                        val containsSelected = isFolderSelected || (activeFolderKey == null && entry.sessions.any { it.id == primarySession?.id })
                                        val folderShape = if (isExpanded) {
                                            RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
                                        } else {
                                            RoundedCornerShape(9.dp)
                                        }
                                        Surface(
                                            modifier = Modifier
                                                .padding(bottom = if (expandedGroup != null && !isExpanded) 3.dp else 0.dp)
                                                .reorderItem(tabReorder, entry.key, Orientation.Horizontal)
                                                .then(
                                                    if (isExpanded) {
                                                        Modifier
                                                            .onGloballyPositioned { coords ->
                                                                val x = coords.positionInWindow().x
                                                                expandedTabBounds = x to (x + coords.size.width)
                                                            }
                                                            .drawBehind {
                                                                val sw = 1.2.dp.toPx()
                                                                val r = 9.dp.toPx()
                                                                val half = sw / 2f
                                                                val path = androidx.compose.ui.graphics.Path().apply {
                                                                    moveTo(half, size.height)
                                                                    lineTo(half, r)
                                                                    arcTo(androidx.compose.ui.geometry.Rect(half, half, 2 * r - half, 2 * r - half), 180f, 90f, false)
                                                                    lineTo(size.width - r, half)
                                                                    arcTo(androidx.compose.ui.geometry.Rect(size.width - 2 * r + half, half, size.width - half, 2 * r - half), 270f, 90f, false)
                                                                    lineTo(size.width - half, size.height)
                                                                }
                                                                drawPath(path, color = folderBorderColor, style = androidx.compose.ui.graphics.drawscope.Stroke(width = sw))
                                                            }
                                                    } else Modifier
                                                ),
                                            onClick = { clickFolder(entry) },
                                            shape = folderShape,
                                            color = when {
                                                isExpanded -> folderTrayBg
                                                containsSelected -> selectedCardBg
                                                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f)
                                            },
                                            border = if (isExpanded) null else BorderStroke(
                                                1.dp,
                                                if (containsSelected) selectedCardBorder
                                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                                            )
                                        ) {
                                            val folderContentAlpha = if (containsSelected || isExpanded) 1f else 0.52f
                                            Row(
                                                modifier = Modifier.padding(
                                                    start = 8.dp,
                                                    end = 8.dp,
                                                    top = 4.dp,
                                                    bottom = if (isExpanded) 7.dp else 4.dp
                                                ),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                // 폴더 묶음에는 메인이 없으므로, 메인이 계획·취합 중이거나 v2 메인/레인이 작업 중이면 메인도 작업 중으로 올림
                                                val folderMain = findFolderMain(entry.folderKey)
                                                val folderMainBusy = folderMain != null && (sendingMap[folderMain.id] == true || isV2Busy(folderMain))
                                                val folderSendingMap = if (folderMain != null && folderMainBusy && sendingMap[folderMain.id] != true) {
                                                    sendingMap + (folderMain.id to true)
                                                } else {
                                                    sendingMap
                                                }
                                                FolderStatusBadge(
                                                    entry.sessions + listOfNotNull(folderMain?.takeIf { folderMainBusy }),
                                                    folderSendingMap, unreadDoneSessions, webQuestionMap
                                                )
                                                Row(
                                                    modifier = Modifier.alpha(folderContentAlpha),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    FolderKindIcon(isOrchFolder, isExpanded, 15.dp)
                                                    Text(
                                                        text = "${entry.label} (${entry.sessions.size})",
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (containsSelected || isExpanded) MaterialTheme.colorScheme.onSurface
                                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.widthIn(max = 100.dp)
                                                    )
                                                    // 오케 폴더는 서브 탭을 펼치지 않음 (서브는 흐름도에서 엶)
                                                    if (!isOrchFolder) Icon(
                                                        Icons.Default.ArrowDropDown,
                                                        contentDescription = "폴더 세션 보기",
                                                        modifier = Modifier
                                                            .size(16.dp)
                                                            .clickable {
                                                                if (isExpanded) expandedFolderKey = null
                                                                else {
                                                                    expandedFolderKey = entry.folderKey
                                                                    showFolderBody(entry)
                                                                }
                                                            }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                IconButton(
                                    onClick = {
                                        newSessionDefaultFolder = null
                                        showNewSessionDialog = true
                                    },
                                    modifier = Modifier
                                        .padding(bottom = if (expandedGroup != null) 3.dp else 0.dp)
                                        .size(26.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "새 세션", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        IconButton(
                            onClick = { showGlobalSearch = true },
                            modifier = Modifier.padding(bottom = if (expandedGroup != null) 3.dp else 0.dp).size(28.dp)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "통합 검색", modifier = Modifier.size(17.dp))
                        }
                        IconButton(
                            onClick = { showFolderOrchDialog = true },
                            modifier = Modifier.padding(bottom = if (expandedGroup != null) 3.dp else 0.dp).size(28.dp)
                        ) {
                            Icon(Icons.Default.AccountTree, contentDescription = "폴더 오케스트레이션", modifier = Modifier.size(17.dp))
                        }
                        IconButton(
                            onClick = { showSettings = true },
                            modifier = Modifier.padding(bottom = if (expandedGroup != null) 3.dp else 0.dp).size(28.dp)
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = "설정", modifier = Modifier.size(17.dp))
                        }
                    }
                }

                // 폴더 그룹을 눌렀을 때만 바로 아래에 같은 폴더의 세션들 표시 — 상단 폴더 탭과 하나로 이어지는 폴더 프레임
                if (expandedGroup != null) {
                    val subListState = rememberLazyListState()
                    val subReorder = rememberDragReorderState(
                        listState = subListState,
                        canMove = { key -> expandedGroup.sessions.any { it.id == key } },
                        onMove = { from, to -> sessionRepo.updateUnsaved { list -> list.moved(from, to) } }
                    )
                    val gapL = ((expandedTabBounds?.first ?: trayLeftX) - trayLeftX).coerceAtLeast(0f)
                    val gapR = ((expandedTabBounds?.second ?: trayLeftX) - trayLeftX).coerceAtLeast(gapL)
                    val trayShape = RoundedCornerShape(
                        topStart = if (gapL > 8f) 9.dp else 0.dp,
                        topEnd = 9.dp,
                        bottomStart = 9.dp,
                        bottomEnd = 9.dp
                    )
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 8.dp, end = 8.dp, bottom = 4.dp)
                                .onGloballyPositioned { coords -> trayLeftX = coords.positionInWindow().x }
                                .background(folderTrayBg, trayShape)
                                .drawBehind {
                                    val sw = 1.2.dp.toPx()
                                    val r = 9.dp.toPx()
                                    val half = sw / 2f
                                    val openL = gapL.coerceIn(0f, size.width)
                                    val openR = gapR.coerceIn(openL, size.width)
                                    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = sw)
                                    val path = androidx.compose.ui.graphics.Path().apply {
                                        // 상단 열린 구간 오른쪽 끝에서 시작해 시계 방향으로 전체 테두리를 그림
                                        moveTo(openR.coerceAtMost(size.width - r), half)
                                        lineTo(size.width - r, half)
                                        arcTo(androidx.compose.ui.geometry.Rect(size.width - 2 * r + half, half, size.width - half, 2 * r - half), 270f, 90f, false)
                                        lineTo(size.width - half, size.height - r)
                                        arcTo(androidx.compose.ui.geometry.Rect(size.width - 2 * r + half, size.height - 2 * r + half, size.width - half, size.height - half), 0f, 90f, false)
                                        lineTo(r, size.height - half)
                                        arcTo(androidx.compose.ui.geometry.Rect(half, size.height - 2 * r + half, 2 * r - half, size.height - half), 90f, 90f, false)
                                        if (openL > 8f) {
                                            lineTo(half, r)
                                            arcTo(androidx.compose.ui.geometry.Rect(half, half, 2 * r - half, 2 * r - half), 180f, 90f, false)
                                            lineTo(openL, half)
                                        } else {
                                            lineTo(half, 0f)
                                        }
                                    }
                                    drawPath(path, color = folderBorderColor, style = stroke)
                                }
                        ) {
                            LazyRow(
                                state = subListState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .reorderContainer(subReorder, Orientation.Horizontal) { sessionRepo.save() },
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                            items(expandedGroup.sessions, key = { it.id }) { sess ->
                                val conn = enabledConnections.find { it.id == sess.connectionId }
                                val isSelected = activeFolderKey == null && sess.id == primarySession?.id
                                Surface(
                                    modifier = Modifier.reorderItem(subReorder, sess.id, Orientation.Horizontal),
                                    onClick = { selectSessionFromTab(sess) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.45f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                                    )
                                ) {
                                    val subAlpha = if (isSelected) 1f else 0.52f
                                    Column(
                                        modifier = Modifier.padding(
                                            start = 8.dp,
                                            end = 8.dp,
                                            top = 4.dp,
                                            bottom = if (sess.role.isNotBlank()) 2.dp else 4.dp
                                        ),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        SessionStatusBadge(sess, conn, sendingMap[sess.id] == true, unreadDoneSessions[sess.id] == true, sess.id in webQuestionMap)
                                        Row(
                                            modifier = Modifier.alpha(subAlpha),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            ProviderMarkIcon(connection = conn, size = 16.dp)
                                            Text(
                                                text = sess.title.trim().ifBlank { "세션" },
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isSelected) MaterialTheme.colorScheme.onSurface
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 100.dp)
                                            )
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "세션 삭제",
                                                modifier = Modifier
                                                    .size(14.dp)
                                                    .clickable { sessionPendingDelete = sess },
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
                                            )
                                        }
                                    }
                                    if (sess.role.isNotBlank()) {
                                        Text(
                                            text = sess.role,
                                            fontSize = 8.sp,
                                            lineHeight = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 150.dp).alpha(subAlpha)
                                        )
                                    }
                                    }
                                }
                            }
                            item {
                                IconButton(
                                    onClick = {
                                        newSessionDefaultFolder = expandedGroup.folderKey
                                        showNewSessionDialog = true
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "이 폴더에 새 세션", modifier = Modifier.size(16.dp))
                                }
                            }
                            }
                        }
                    }
                    val expandedMain = findFolderMain(expandedGroup.folderKey)
                    if (expandedMain == null || !orchV2AllowedState || !orchV2Engine.accepts(expandedMain)) {
                        FolderFlow(expandedGroup.folderKey, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 2.dp))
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
                sessions = validProjectSessions,
                sortMode = sessionSortMode,
                // 오케 폴더는 펼치지 않아 서브가 목록에 보이지 않음
                expandedFolderKey = visibleExpandedFolder(expandedFolderKey) { isFolderOrch(findFolderMain(it)) },
                activeFolderKey = activeFolderKey,
                onToggleFolder = { fk -> expandedFolderKey = if (expandedFolderKey == fk) null else fk },
                onFolderClick = { clickFolder(it) },
                isFolderOrch = { fk -> isFolderOrch(findFolderMain(fk)) },
                orchFolders = orchFolders,
                folderMain = { fk -> findFolderMain(fk) },
                folderMainRecent = folderMainRecent,
                onMoveSession = { from, to -> sessionRepo.updateUnsaved { list -> list.moved(from, to) } },
                onMoveSessionEnd = { sessionRepo.save() },
                enabledConnections = enabledConnections,
                primarySession = primarySession,
                sendingMap = remember(sendingMap.toMap(), orchV2Tick, orchV2AllowedState, sessions) {
                    val v2BusyIds = sessions.filter { isV2Busy(it) }.map { it.id }
                    if (v2BusyIds.isEmpty()) sendingMap
                    else sendingMap + v2BusyIds.associateWith { true }
                },
                unreadDoneSessions = unreadDoneSessions,
                webQuestionMap = webQuestionMap,
                onSearch = { showGlobalSearch = true },
                onOrchestration = { showFolderOrchDialog = true },
                onSettings = { showSettings = true },
                onSelectSession = { sess ->
                    unreadDoneSessions.remove(sess.id)
                    activeFolderKey = null
                    activeSessionId = sess.id
                    store.saveActiveSessionId(sess.id)
                    refreshSessionFromRemote(sess)
                },
                onDeleteSession = { sessionPendingDelete = it },
                onNewSession = {
                    // 폴더 메인을 보고 있으면 그 폴더의 서브로 (세로 화면 폴더 줄의 '+' 와 같음)
                    newSessionDefaultFolder = activeFolderKey
                    showNewSessionDialog = true
                },
                onSelectModel = { sess, conn, m -> selectModelForSession(sess, conn, m) },
                onSelectEffort = { sess, conn, ef -> selectEffortForSession(sess, conn, ef) }
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        }
        val activeFolderGroup = remember(validProjectSessions, sessionSortMode, activeFolderKey, orchFolders, folderMainRecent) {
            activeFolderKey?.let { fk ->
                groupSessionsByFolder(validProjectSessions, sessionSortMode, orchFolders, folderMainRecent)
                    .filterIsInstance<SessionNavEntry.FolderGroup>()
                    .find { it.folderKey == fk }
            }
        }
        // 오케 메인은 폴더 키로 바로 찾음 (보이는 서브가 1개 이하라 묶음이 없어도 메인창이 열리게)
        val folderMainSess = orchFolderMain(activeFolderKey, sessionRepo.sessions)
        // 메인이 없는 폴더의 메인창: 입력을 막고, 누르면 메인 AI 를 골라 오케로 바꿈
        val pendingFolder = activeFolderGroup?.takeIf { folderMainSess == null }
        val displayedSession = folderMainSess ?: primarySession
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            if (pendingFolder != null) {
                FolderMainPendingPane(
                    folderLabel = pendingFolder.label,
                    onPickMain = { mainPickerFolder = pendingFolder.folderKey }
                )
            } else if (displayedSession == null) {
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
                val targetSess = displayedSession
                val workerQ = if (targetSess.isFolderMain) com.mbta.app.chat.questionForPanel(webQuestionMap[targetSess.id], workerQuestionFor(targetSess)) else null
                val targetConn = enabledConnections.find { it.id == targetSess.connectionId }
                Column(modifier = Modifier.fillMaxSize()) {
                    // 오케 메인창: v2 활성 시 기존 v1 Flowchart 대신 S2 전용 파이프라인 보드 표시 (v1 폴백 시에만 기존 Flowchart 표시)
                    if (folderMainSess != null) {
                        val v2Active = orchV2AllowedState && orchV2Engine.accepts(folderMainSess)
                        if (v2Active) {
                            val v2Board = remember(orchV2Tick, folderMainSess.id) {
                                orchV2Engine.uiBoardSnapshot(folderMainSess.id).toBoardUi()
                            }
                            OrchV2BoardPanel(
                                board = v2Board,
                                onCloseTask = { tid -> orchV2Engine.closeTask(folderMainSess.id, tid) },
                                onCancelTask = { tid -> orchV2Engine.cancelTask(folderMainSess.id, tid) },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        } else {
                            FolderFlow(folderMainSess.groupFolderKey(), Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "오케 v1 폴백",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "설정에서 v2 엔진을 켤 수 있음",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    // 오케 서브 화면: 탭이 없으므로 메인창으로 돌아가는 줄
                    val subOfOrch = targetSess.takeIf { !it.isFolderMain }?.let { findFolderMain(it.groupFolderKey()) }?.takeIf { isFolderOrch(it) }
                    if (subOfOrch != null) {
                        SubBackBar(onBack = { openFolderMain(subOfOrch.groupFolderKey()) })
                    }
                    // 메인창: 서브 질문은 여기서 답하지 않고, 눌러서 그 서브로 이동해 답함
                    if (workerQ != null) {
                        SubQuestionBar(title = workerQ.title, onOpen = {
                            sessions.find { it.id == workerQ.workerId }?.let { sub ->
                                unreadDoneSessions.remove(sub.id)
                                activeFolderKey = null
                                activeSessionId = sub.id
                                store.saveActiveSessionId(sub.id)
                            }
                        })
                    }
                    Box(modifier = Modifier.weight(1f)) {
                SessionPane(
                    drafts = sessionDrafts,
                    // 폴더 메인창은 사이드바에 없어 가로 화면에서도 여기서 모델을 바꿈
                    showModelControls = !isLandscape || targetSess.isFolderMain,
                    session = targetSess,
                    connection = targetConn,
                    enabledConnections = enabledConnections,
                    customSkills = customSkills,
                    tokenUsage = targetConn?.let { tokenUsageMap[it.id] },
                    isLoggedIn = targetConn?.let { loginStatusMap[it.id] == true } ?: false,
                    isSending = sendingMap[targetSess.id] == true || isV2Busy(targetSess),
                    onSendMessage = { text ->
                        if (targetConn != null) { chatRunner.send(targetSess, targetConn, text); trackSubAnswer(targetSess) }
                    },
                    onSendNow = { text ->
                        if (targetConn != null) { chatRunner.sendNow(targetSess, targetConn, text); trackSubAnswer(targetSess) }
                    },
                    onSendDirect = { text ->
                        if (targetConn != null) { chatRunner.sendDirect(targetSess, targetConn, text); trackSubAnswer(targetSess) }
                    },
                    onRetryLast = {
                        if (targetConn != null) retryLastInSession(targetSess, targetConn)
                    },
                    onClearSession = { clearSessionMessages(targetSess) },
                    onSelectModel = { model ->
                        if (targetConn != null) selectModelForSession(targetSess, targetConn, model)
                    },
                    onSelectEffort = { ef ->
                        if (targetConn != null) selectEffortForSession(targetSess, targetConn, ef)
                    },
                    onHandoff = { openTransfer(targetSess) },
                    onOpenTokenDashboard = { showTokenDashboard = true },
                    onOpenSettings = { showSettings = true },
                    onLoginConnection = { conn -> loginConnection = conn },
                    onViewWeb = { conn -> viewWebSession = targetSess; loginConnection = conn },
                    webQueries = webQueries,
                    webHost = webHost,
                    gateway = gateway,
                    queuedMessages = queuedPromptsMap[targetSess.id].orEmpty(),
                    webQuestion = webQuestionMap[targetSess.id],
                    webActivity = webActivityMap[targetSess.id],
                    onWebQuestionClosed = { chatRunner.onWebQuestion(targetSess.id, null) },
                    onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == targetSess.id) it.copy(webConversationUrl = url) else it } } },
                    onCancelSending = {
                        if (isV2ActiveMain(targetSess)) {
                            if (targetConn != null) {
                                chatRunner.cancelSessionTask(targetSess, targetConn, drainQueue = false)
                            } else {
                                cancelV2OpenTasks(targetSess.id)
                            }
                        } else if (targetConn != null) {
                            chatRunner.cancelSessionTask(targetSess, targetConn)
                        }
                    },
                    onRetryStalled = { if (targetConn != null) retryStalledSession(targetSess, targetConn) },
                    onRemoveQueued = { idx -> chatRunner.removeQueued(targetSess.id, idx) },
                    onSendQueuedNow = { idx ->
                        if (targetConn != null) chatRunner.sendQueuedNow(targetSess, targetConn, idx)
                    },
                    onRenameSession = { newTitle -> renameSession(targetSess, newTitle) },
                    onTogglePinSession = {
                        sessionRepo.update { list ->
                            val nextOrder = (list.maxOfOrNull { it.pinnedOrder } ?: 0L)
                                .coerceAtLeast(System.currentTimeMillis() - 1L) + 1L
                            list.map { s ->
                                if (s.id == targetSess.id) {
                                    s.copy(pinnedOrder = if (s.isPinned) 0L else nextOrder)
                                } else s
                            }
                        }
                    },
                    availableFolders = validProjectSessions.map { it.groupFolderKey() }.filter { it.isNotBlank() }.distinct(),
                    onUpdateSessionFolder = { newDir ->
                        val norm = normalizedFolderKey(newDir)
                        sessionRepo.update { list ->
                            list.map { s ->
                                if (s.id == targetSess.id) {
                                    s.copy(
                                        workDir = norm,
                                        worktreePath = if (norm != normalizedFolderKey(s.workDir)) "" else s.worktreePath
                                    )
                                } else s
                            }
                        }
                        // 변경 후 새 폴더가 2개 이상 묶였으면 펼치고, 1개 이하면 접음
                        val newCount = if (norm.isBlank()) 0 else sessionRepo.sessions.count { !it.isFolderMain && it.groupFolderKey() == norm }
                        expandedFolderKey = if (newCount >= 2) norm else null
                    },
                    onUpdateSessionRole = { newRole, pinnedByUser ->
                        sessionRepo.updateSession(targetSess.id) {
                            it.copy(role = newRole, rolePinnedByUser = pinnedByUser, autoRoleVersion = AUTO_ROLE_VERSION)
                        }
                    },
                    archivedSubCount = if (targetSess.isFolderMain) {
                        com.mbta.app.orch.archivedFolderSubs(sessions, targetSess.groupFolderKey()).size
                    } else 0,
                    onOpenArchivedSubs = { archivedSubDialogFolder = targetSess.groupFolderKey() },
                    chatLocked = com.mbta.app.model.isOrchSub(targetSess, sessions) && !isV2ActiveSession(targetSess),
                    onMakeFolderOrch = {
                        val fk = targetSess.groupFolderKey()
                        when {
                            fk.isBlank() -> showToast("폴더 안 세션만 오케로 만들 수 있습니다", true)
                            isFolderOrch(findFolderMain(fk)) -> openFolderMain(fk)
                            else -> mainPickerFolder = fk
                        }
                    },
                    onChangeMainAi = {
                        if (sendingMap[targetSess.id] == true || isV2Busy(targetSess)) showToast("답변이 끝난 뒤 바꿔 주세요", false)
                        else mainPickerFolder = targetSess.groupFolderKey()
                    },
                    onChangeAi = {
                        if (sendingMap[targetSess.id] == true || isV2Busy(targetSess)) showToast("답변이 끝난 뒤 바꿔 주세요", false)
                        else aiPickerSessionId = targetSess.id
                    },
                    onCompactSession = { compactSession(targetSess.id) },
                    onCompactFolder = { compactFolderTeam(targetSess) },
                    compactingSince = compactingMap[targetSess.id] ?: 0L,
                    onToggleSkipPermissions = { toggleSkipPermissions(targetSess) },
                    modifier = Modifier.fillMaxSize()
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

    if (showWiki) {
        WikiDialog(onDismiss = { showWiki = false })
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
            activeFolderKey = activeFolderKey ?: primarySession?.groupFolderKey().orEmpty(),
            sessions = validProjectSessions,
            onSelectHit = { sessId ->
                activeFolderKey = null
                activeSessionId = sessId
                store.saveActiveSessionId(sessId)
                unreadDoneSessions.remove(sessId)
            },
            onDismiss = { showGlobalSearch = false }
        )
    }

    if (showFolderOrchDialog) {
        val existingFolders = validProjectSessions.map { it.groupFolderKey() }.filter { it.isNotBlank() }.distinct()
        val targetProjId = primarySession?.projectId ?: "default"
        FolderOrchestrationDialog(
            enabledConnections = enabledConnections,
            existingFolders = existingFolders,
            defaultWorkDir = activeFolderKey ?: primarySession?.groupFolderKey().orEmpty().ifBlank { activeWorkDir },
            onDismiss = { showFolderOrchDialog = false },
            onCreateBatch = { workDir, mainConn, workers ->
                val norm = normalizedFolderKey(workDir)
                val workerSessions = workers.mapIndexed { idx, w ->
                    val wConn = enabledConnections.find { it.id == w.connectionId } ?: mainConn
                    val cleanRole = w.role.trim()
                    AgentSession(
                        id = java.util.UUID.randomUUID().toString(),
                        projectId = targetProjId,
                        title = cleanRole.ifBlank { "팀원 ${idx + 1}" },
                        connectionId = wConn.id,
                        selectedModel = com.mbta.app.model.initialModelFor(wConn),
                        workDir = norm,
                        role = cleanRole,
                        rolePinnedByUser = cleanRole.isNotBlank()
                    )
                }
                sessionRepo.update { it + workerSessions }
                setFolderMain(norm, mainConn, com.mbta.app.model.initialModelFor(mainConn))
                activeFolderKey = norm
                expandedFolderKey = norm
            },
            onAddToFolder = { workDir, role, conn ->
                val norm = normalizedFolderKey(workDir)
                val newId = java.util.UUID.randomUUID().toString()
                val workerSess = AgentSession(
                    id = newId,
                    projectId = targetProjId,
                    title = role.ifBlank { "세션 ${validProjectSessions.size + 1}" },
                    connectionId = conn.id,
                    selectedModel = com.mbta.app.model.initialModelFor(conn),
                    workDir = norm,
                    role = role,
                    rolePinnedByUser = role.isNotBlank()
                )
                sessionRepo.update { it + workerSess }
                val totalInFolder = sessionRepo.sessions.count { !it.isFolderMain && it.groupFolderKey() == norm }
                if (totalInFolder >= 2) {
                    openFolderMain(norm)
                    expandedFolderKey = norm
                } else {
                    activeFolderKey = null
                    activeSessionId = newId
                    store.saveActiveSessionId(newId)
                }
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

    val handlePickExisting: (AiConnection, com.mbta.app.model.ExternalSessionItem) -> Unit = { conn, item ->
        val transfer = pendingTransfer
        pendingTransfer = null
        showNewSessionDialog = false
        val sessId = "sess_${UUID.randomUUID()}"
        val loadingMsg = ChatMessage(
            id = "msg_${UUID.randomUUID()}",
            role = MessageRole.SYSTEM,
            content = "이전 대화 기록 불러오는 중..."
        )
        val newSess = AgentSession(
            id = sessId,
            title = item.title.take(30),
            connectionId = conn.id,
            workDir = normalizedFolderKey(newSessionDefaultFolder ?: activeWorkDir),
            webConversationUrl = item.url,
            cliSessionId = if (item.url.isBlank()) item.id else "",
            messages = listOf(loadingMsg)
        )
        sessionRepo.update { list -> list + newSess }
        if (transfer == null) {
            activeFolderKey = null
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

    workerPicks.firstOrNull()?.let { req -> WorkerModelPickerDialogs(req, enabledConnections) }
    mainPickerFolder?.let { fk ->
        val existingMain = findFolderMain(fk)
        val normFk = normalizedFolderKey(fk)
        val folderSubs = sessions.filter { !it.isFolderMain && it.groupFolderKey() == normFk }
        val busySubCount = folderSubs.count { sendingMap[it.id] == true }
        val idleSubCount = folderSubs.size - busySubCount
        val initialMainConn = existingMain?.connectionId?.let { cid -> enabledConnections.find { it.id == cid } }
        val initialMainModel = existingMain?.selectedModel
        val subDefaults = existingMain?.takeIf { it.subConnectionId != null }?.let {
            com.mbta.app.orch.resolveSubDefaults(it, enabledConnections)
        }
        FolderMainAndSubPickerDialog(
            folderLabel = com.mbta.app.model.folderDisplayName(fk).ifBlank { "폴더" },
            sessionId = existingMain?.id ?: "folder_main_$fk",
            connections = enabledConnections,
            initialMainConn = initialMainConn,
            initialMainModel = initialMainModel,
            initialSubConn = subDefaults?.connection,
            initialSubModel = subDefaults?.model,
            idleSubCount = idleSubCount,
            busySubCount = busySubCount,
            onConfirm = { mainConn, mainModel, subConn, subModel ->
                mainPickerFolder = null
                setFolderMain(fk, mainConn, mainModel, subConn, subModel)
                activeFolderKey = fk
            },
            onDismiss = { mainPickerFolder = null }
        )
    }

    archivedSubDialogFolder?.let { fk ->
        val archivedList = com.mbta.app.orch.archivedFolderSubs(sessions, fk)
        AlertDialog(
            onDismissRequest = { archivedSubDialogFolder = null },
            title = { Text("보관된 서브 세션 (${archivedList.size})", fontSize = 15.sp) },
            text = {
                if (archivedList.isEmpty()) {
                    Text("보관된 서브 세션이 없습니다.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        archivedList.forEach { sub ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = sub.title.ifBlank { "서브" },
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            sub.role.takeIf { it.isNotBlank() },
                                            "대화 ${sub.messages.size}건"
                                        ).joinToString(" · "),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        sessionRepo.update { com.mbta.app.orch.restoreArchivedSub(it, sub.id) }
                                    }
                                ) { Text("복원", fontSize = 12.sp) }
                                TextButton(
                                    onClick = {
                                        sessionRepo.update { com.mbta.app.orch.restoreArchivedSub(it, sub.id) }
                                        archivedSubDialogFolder = null
                                        activeFolderKey = null
                                        activeSessionId = sub.id
                                        store.saveActiveSessionId(sub.id)
                                    }
                                ) { Text("열기", fontSize = 12.sp) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { archivedSubDialogFolder = null }) { Text("닫기") }
            }
        )
    }

    aiPickerSessionId?.let { sid ->
        val target = sessions.find { it.id == sid }
        if (target == null) aiPickerSessionId = null
        else FolderMainPickerDialog(
            folderLabel = "",
            sessionId = target.id,
            connections = enabledConnections,
            title = "${target.title.trim().ifBlank { "세션" }} AI 바꾸기",
            initialConn = enabledConnections.find { it.id == target.connectionId },
            initialModel = target.selectedModel,
            confirmLabel = "바꾸기",
            onConfirm = { conn, model ->
                aiPickerSessionId = null
                val fk = target.groupFolderKey()
                if (!target.isFolderMain && fk.isNotBlank() && findFolderMain(fk) != null) {
                    var res = com.mbta.app.orch.FolderSubSyncResult(emptyList(), 0, 0)
                    sessionRepo.update { list ->
                        res = com.mbta.app.orch.applySubModelToFolder(
                            sessions = list,
                            folderKey = fk,
                            conn = conn,
                            model = model,
                            isBusy = { id -> id != target.id && sendingMap[id] == true }
                        )
                        res.sessions
                    }
                    notifySubBatchResult(res.updatedSubCount, res.skippedBusyCount)
                } else {
                    changeSessionAi(target.id, conn, model)
                }
            },
            onDismiss = { aiPickerSessionId = null }
        )
    }

    if (showNewSessionDialog) {
        val defaultDirForNew = newSessionDefaultFolder
            ?: pendingTransfer?.let { p -> sessions.find { it.id == p.sourceId }?.effectiveWorkDir() }
            ?: activeWorkDir
        NewSessionDialog(
            webQueries = webQueries,
            webDiagnostics = webDiagnostics,
            onPickExisting = handlePickExisting,
            enabledConnections = enabledConnections,
            hasWorkDir = defaultDirForNew.isNotBlank(),
            defaultWorkDir = defaultDirForNew,
            defaultIndex = validProjectSessions.size + 1,
            transfer = pendingTransfer?.let { pending ->
                TransferUi(
                    state = pending,
                    hasWorkDir = defaultDirForNew.isNotBlank(),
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
                                        title = title,
                                        connectionId = conn.id,
                                        workDir = normalizedFolderKey(phone.dir),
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
                    val baseDir = normalizedFolderKey(customWorkDir)
                    val wtPath = if (useWorktree && baseDir.isNotBlank()) {
                        GitBridgeClient.createWorktree(baseDir, title) ?: ""
                    } else ""
                    val newSess = AgentSession(
                        id = "sess_${UUID.randomUUID()}",
                        title = title,
                        connectionId = conn.id,
                        workDir = baseDir,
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
            onCreateOrchestration = { _, mainConnId, mainModel, _, subs, _ ->
                // 오케는 폴더 오케 하나로 통일: 이 폴더의 메인창 AI 를 정하고, 고른 서브는 폴더의 서브 세션으로 만듦
                val mainConn = enabledConnections.find { it.id == mainConnId } ?: return@NewSessionDialog
                val baseDir = normalizedFolderKey(defaultDirForNew)
                if (baseDir.isBlank()) {
                    showToast("오케는 폴더 안에서 만듭니다. 폴더를 골라 주세요", true)
                    return@NewSessionDialog
                }
                showNewSessionDialog = false
                pendingTransfer = null
                setFolderMain(baseDir, mainConn, mainModel)
                val projectId = sessionRepo.sessions.firstOrNull { it.groupFolderKey() == baseDir }?.projectId ?: "default"
                if (subs.isNotEmpty()) sessionRepo.update { list -> list + subs.map { com.mbta.app.model.subSessionFrom(it, projectId, baseDir, "") } }
                openFolderMain(baseDir)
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
}

private fun com.mbta.app.chat.v2.OrchV2BoardSnapshot?.toBoardUi(): OrchV2BoardUi {
    val snap = this ?: return OrchV2BoardUi()
    return OrchV2BoardUi(
        isFullTrack = snap.isFullTrack,
        lanes = snap.lanes.map { l ->
            OrchV2LaneUi(
                id = l.id,
                title = l.title,
                stateName = l.stateName,
                trackName = l.trackName,
                generation = l.generation,
                attempts = l.attempts,
                maxAttempts = l.maxAttempts,
                spentTokens = l.spentTokens,
                budgetTokens = l.budgetTokens,
                unreadInbox = l.unreadInbox,
                contractId = l.contractId,
                contractHash = l.contractHash,
                pendingStep = l.pendingStep,
                isMerging = l.isMerging,
            )
        },
        contracts = snap.contracts.map { c ->
            OrchV2ContractUi(
                id = c.id,
                hash = c.hash,
                version = c.version,
                affectedTaskIds = c.affectedTaskIds,
                changeRequestCount = c.changeRequestCount,
            )
        },
        activeMergeTaskId = snap.activeMergeTaskId,
        mergeQueueTaskIds = snap.mergeQueueTaskIds,
        mainCalls = snap.mainCalls,
        mainErrors = snap.mainErrors,
        mainBusy = snap.mainBusy,
        mainPhase = snap.mainPhase,
    )
}
