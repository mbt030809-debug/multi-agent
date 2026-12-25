package com.mbta.app.ui

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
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
import com.mbta.app.model.AiConnection
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.bridgeKind
import com.mbta.app.model.groupedByBrand
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.folderDisplayName
import com.mbta.app.model.formatTokens
import com.mbta.app.model.groupSessionsByFolder
import com.mbta.app.model.isUserRequest
import com.mbta.app.model.kindBadge
import com.mbta.app.model.labelIn
import com.mbta.app.model.normalizedFolderKey
import com.mbta.app.model.reorderSessionsByNavKey
import com.mbta.app.model.shortLabel
import com.mbta.app.model.forgetsAppHistory
import com.mbta.app.model.supportsOrch
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.network.AiApiClient
import com.mbta.app.network.WorkspaceClient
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

/** 앱이 아직 할 일이 남은 v2 작업 상태 */
private val V2_WORKING_STATES = setOf("RUNNING", "RETRYING", "QUEUED")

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
    onNotifyEvent: (sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>, messageId: String) -> Unit = { _, _, _, _, _, _ -> },
    pendingNotifSessionId: String? = null,
    pendingNotifReply: NotificationReply? = null,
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
    /** 앱이 화면에 켜져 있는지 (끝난 답을 '새 결과'로 남길지 정할 때도 씀) */
    var isAppForegroundState by remember { mutableStateOf(true) }
    /** 머리줄 마크로 AI·오케 역할 모델을 바꿀 세션 */
    var aiPickerSessionId by remember { mutableStateOf<String?>(null) }
    /** 새 세션을 열 때 미리 채울 폴더 경로 */
    var newSessionDefaultFolder by remember { mutableStateOf<String?>(null) }

    var showSettings by remember { mutableStateOf(false) }
    var showTerminal by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler {
        when {
            showTerminal -> showTerminal = false
            showSettings -> showSettings = false
            else -> (context as? android.app.Activity)?.moveTaskToBack(true)
        }
    }
    var loginConnection by remember { mutableStateOf<AiConnection?>(null) }
    // 눈알로 열면 그 세션의 웹 창을 보여줌. null 이면 로그인용 창
    var viewWebSession by remember { mutableStateOf<AgentSession?>(null) }
    var showTokenDashboard by remember { mutableStateOf(false) }
    var showWiki by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }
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
    // 새 세션 창을 열 때 Termux 터미널 연결이 하나도 없으면 기본 연결(127.0.0.1:8765/exec)을 자동으로 등록해 바로 고를 수 있게 함
    LaunchedEffect(showNewSessionDialog) {
        if (showNewSessionDialog && connections.none { it.kind == ConnectionKind.TERMUX_CLI }) {
            connections = connections + AiConnection(
                id = "termux_cli_${UUID.randomUUID()}",
                name = "Termux 터미널",
                kind = ConnectionKind.TERMUX_CLI,
                endpointUrl = com.mbta.app.model.defaultEndpointFor(ConnectionKind.TERMUX_CLI)
            )
            store.saveConnections(connections)
        }
    }
    // 기존 오케 전용(isFolderMain=true) 세션을 일반 세션 목록으로 1회 통합 (대화·오케 런타임·세션 ID 보존)
    LaunchedEffect(Unit) {
        val savedFolderKey = store.loadActiveFolderKey()
        val prevFolderMain = savedFolderKey.takeIf { it.isNotBlank() }?.let { fk ->
            sessionRepo.sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == normalizedFolderKey(fk) }
        }
        if (sessionRepo.sessions.any { it.isFolderMain }) {
            sessionRepo.update { list -> list.map { if (it.isFolderMain) it.copy(isFolderMain = false) else it } }
        }
        if (prevFolderMain != null) {
            activeSessionId = prevFolderMain.id
            store.saveActiveSessionId(prevFolderMain.id)
        }
        if (savedFolderKey.isNotBlank()) store.saveActiveFolderKey("")
    }
    val validProjectSessions = sessions.filter { sess ->
        !sess.archived &&
        sess.connectionId != null &&
            enabledConnections.any { c -> c.id == sess.connectionId }
    }
    val primarySession: AgentSession? =
        validProjectSessions.find { it.id == activeSessionId } ?: validProjectSessions.firstOrNull()
    val activeWorkDir = primarySession?.effectiveWorkDir().orEmpty()

    val totalTokensAll = tokenUsageMap.values.sumOf { it.totalTokens }
    // `!` 마크용: 초기화 시각이 지나면 내려가도록 1분마다 다시 봄
    LaunchedEffect(tokenUsageMap.toMap()) {
        while (true) {
            val now = System.currentTimeMillis()
            val hit = tokenUsageMap.filterValues { com.mbta.app.model.isLimitHit(it, now) }.keys
            LimitedConnections.ids.keys.retainAll(hit)
            hit.forEach { LimitedConnections.ids[it] = true }
            kotlinx.coroutines.delay(60_000L)
        }
    }

    fun applyQuotaUpdate(connId: String, pct: Int, lbl: String, reset5: Long = 0L, reset7: Long = 0L) {
        val cur = tokenUsageMap[connId] ?: AgentTokenUsage(panelId = connId)
        tokenUsageMap[connId] = cur.copy(
            quotaPercent = pct,
            quotaLabel = lbl,
            // 새 값에 리셋 시각이 없을 때 이미 지난 옛 시각을 붙들지 않음(새 창이 열려 시각이 비면 '곧 초기화' 로 굳음)
            quotaResetFiveHourMs = if (reset5 > 0L) reset5 else cur.quotaResetFiveHourMs.takeIf { it > System.currentTimeMillis() } ?: 0L,
            quotaResetWeekMs = if (reset7 > 0L) reset7 else cur.quotaResetWeekMs.takeIf { it > System.currentTimeMillis() } ?: 0L,
            updatedAt = System.currentTimeMillis()
        )
        store.saveTokenUsage(tokenUsageMap)
    }

    fun refreshQuotaForConnection(conn: AiConnection, force: Boolean = false) {
        when (conn.kind) {
            ConnectionKind.REMOTE_CONTROL -> {
                val bridgeKind = conn.bridgeKind()
                scope.launch {
                    val q = WorkspaceClient.fetchQuota(bridgeKind, force)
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
                        val q = WorkspaceClient.fetchQuota("claude", force)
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
    LaunchedEffect(showSettings) {
        if (showSettings) refreshAllQuotas(force = false)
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
    // 알림 버튼이 지난 것인지 가리도록, 알릴 때 마지막이던 메시지를 같이 넘김
    fun emitNotify(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) =
        latestOnNotifyEvent(sessionId, title, body, isUrgent, actions, sessionRepo.sessions.firstOrNull { it.id == sessionId }?.messages?.lastOrNull()?.id.orEmpty())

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
        val fresh = WorkspaceClient.fetchGlobalRules()
        return if (fresh != null) {
            com.mbta.app.data.AppPrefs.setCachedGlobalRules(context, fresh)
            fresh
        } else {
            com.mbta.app.data.AppPrefs.getCachedGlobalRules(context)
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

    // 오케 v2: 화면이 채우는 창구와 진입점 한 개. 세션 변경은 화면 스레드에서만 일어난다
    var orchV2Tick by remember { mutableStateOf(0) }
    val orchV2Host = remember {
        object : com.mbta.app.chat.v2.OrchV2Host {
            override fun session(folderSessionId: String): AgentSession? = sessionRepo.sessions.firstOrNull { it.id == folderSessionId }
            override fun appendUser(folderSessionId: String, text: String) {
                scope.launch { webQuestionMap.remove(folderSessionId) }
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(id = "msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.USER, content = text))
                }
            }
            override fun appendAssistant(folderSessionId: String, text: String) = addOrchMessage(folderSessionId, text, null)
            private fun addOrchMessage(folderSessionId: String, text: String, work: com.mbta.app.chat.v2.OrchRoundWork?) {
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(
                        id = "orch_msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.ASSISTANT, content = text,
                        inputTokens = work?.inputTokens ?: 0L, outputTokens = work?.outputTokens ?: 0L, elapsedMs = work?.elapsedMs ?: 0L
                    ))
                }
                scope.launch { orchV2Tick += 1 }
            }
            override fun appendAnswer(folderSessionId: String, text: String, work: com.mbta.app.chat.v2.OrchRoundWork) =
                addOrchMessage(folderSessionId, text, work)
            override fun answerReady(folderSessionId: String, text: String) {
                // 출구는 일반 대화와 같은 하나: 안 보고 있으면 새 결과 표시, 백그라운드면 알림 (완료 ✅ / 질문 ❓)
                val s = session(folderSessionId) ?: return
                if (!(isAppForegroundState && activeSessionId == folderSessionId)) unreadDoneSessions[folderSessionId] = true
                val conn = connections.firstOrNull { it.id == s.connectionId }
                val n = com.mbta.app.chat.answerNotice(conn?.labelIn(connections) ?: "오케", text)
                emitNotify(folderSessionId, n.title, n.body, n.urgent, n.actions)
            }
            override fun noticeError(folderSessionId: String, text: String) {
                sessionRepo.updateSession(folderSessionId) { s ->
                    s.copy(messages = s.messages + com.mbta.app.model.ChatMessage(id = "msg_${java.util.UUID.randomUUID()}", role = com.mbta.app.model.MessageRole.ASSISTANT, content = text, agentName = "오케", isError = true))
                }
                val n = com.mbta.app.chat.errorNotice("오케", text)
                emitNotify(folderSessionId, n.title, n.body, n.urgent, n.actions)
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
                scope.launch {
                    orchV2Tick += 1
                    chatRunnerRef[0]?.sendQueuedIfSettled(folderSessionId)
                }
            }
            override fun mainConnection(folderSessionId: String): AiConnection? =
                session(folderSessionId)?.let { s -> connections.firstOrNull { it.id == s.connectionId } }
            override fun resolveRouterConnection(folderSessionId: String): AiConnection? {
                val routerSlot = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(
                    context,
                    folderSessionId,
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER,
                )
                val cid = routerSlot.connectionId
                val model = routerSlot.model
                if (cid.isBlank() && model.isBlank()) return null
                val baseConn = if (cid.isNotBlank()) {
                    connections.firstOrNull { it.id == cid } ?: return null
                } else {
                    com.mbta.app.orch.v2.BridgeRouterBackend.ROUTER_CONNECTION
                }
                val effModel = if (model.isNotBlank()) {
                    modelWithEffort(model, routerSlot.effort, availableModelsFor(baseConn))
                } else ""
                return if (effModel.isNotBlank()) baseConn.copy(model = effModel) else baseConn
            }
            override fun resolveWorkerConnection(folderSessionId: String, trackName: String, role: String): AiConnection? {
                val mainSess = session(folderSessionId)
                val mainConn = mainConnection(folderSessionId)
                val mainModel = mainSess?.selectedModel.orEmpty()
                val implSlot = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(
                    context,
                    folderSessionId,
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL,
                )
                val implConn = implSlot.connectionId.takeIf { it.isNotBlank() }?.let { id -> connections.firstOrNull { it.id == id } }

                // 디버거(verify)는 팀장(메인) 모델을 공유하되, 팀장이 파일 편집 불가한 웹/API면 브리지 CLI로 안전 폴백
                if (role.equals("verify", ignoreCase = true)) {
                    val verifySlot = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(
                        context,
                        folderSessionId,
                        com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_VERIFY,
                    )
                    if (verifySlot.connectionId.isNotBlank()) {
                        val explicit = connections.firstOrNull { it.id == verifySlot.connectionId }
                        if (explicit != null && explicit.kind == ConnectionKind.REMOTE_CONTROL) {
                            val m = if (verifySlot.model.isNotBlank()) modelWithEffort(verifySlot.model, verifySlot.effort, availableModelsFor(explicit)) else ""
                            return if (m.isNotBlank()) explicit.copy(model = m) else explicit
                        }
                    }
                    if (mainConn != null && mainConn.kind == ConnectionKind.REMOTE_CONTROL) {
                        val m = verifySlot.model.ifBlank { mainModel }
                        val ef = if (verifySlot.model.isNotBlank()) verifySlot.effort else mainSess?.selectedEffort.orEmpty()
                        val effModel = if (m.isNotBlank()) modelWithEffort(m, ef, availableModelsFor(mainConn)) else ""
                        return if (effModel.isNotBlank()) mainConn.copy(model = effModel) else mainConn
                    }
                    // 팀장이 웹/API이면 워커 슬롯의 브리지 CLI 또는 기본 WORKER_CONNECTION(null)으로 폴백
                    val fallbackCli = implConn?.takeIf { it.kind == ConnectionKind.REMOTE_CONTROL }
                        ?: connections.firstOrNull { it.enabled && it.kind == ConnectionKind.REMOTE_CONTROL }
                        ?: return null
                    val m = verifySlot.model.ifBlank { implSlot.model }
                    val ef = if (verifySlot.model.isNotBlank()) verifySlot.effort else implSlot.effort
                    val effModel = if (m.isNotBlank()) modelWithEffort(m, ef, availableModelsFor(fallbackCli)) else ""
                    return if (effModel.isNotBlank()) fallbackCli.copy(model = effModel) else fallbackCli
                }

                val roleSlot = when (role.lowercase()) {
                    "impl" -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL
                    "research" -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_RESEARCH
                    else -> com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL
                }
                val trackSlot = if (trackName.equals("FULL", ignoreCase = true)) {
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FULL
                } else {
                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FAST
                }
                val slotsToTry = listOf(roleSlot, com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL, trackSlot).distinct()
                var chosenConnId = ""
                var chosenModel = ""
                var chosenEffort = ""
                for (slot in slotsToTry) {
                    val cfg = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(context, folderSessionId, slot)
                    if (chosenConnId.isBlank() && cfg.connectionId.isNotBlank()) chosenConnId = cfg.connectionId
                    if (chosenModel.isBlank() && cfg.model.isNotBlank()) {
                        chosenModel = cfg.model
                        chosenEffort = cfg.effort
                    }
                }
                val baseConn = if (chosenConnId.isNotBlank()) {
                    connections.firstOrNull { it.id == chosenConnId } ?: mainConn
                } else {
                    mainConn
                } ?: return null
                val effModel = if (chosenModel.isNotBlank()) {
                    modelWithEffort(chosenModel, chosenEffort, availableModelsFor(baseConn))
                } else ""
                return if (effModel.isNotBlank()) baseConn.copy(model = effModel) else baseConn
            }
        }
    }
    val orchV2Engine = remember { com.mbta.app.orch.v2.OrchV2Engine(context.filesDir, orchV2Host, gateway, scope, cancelBridge = { WorkspaceClient.cancelSession(it) }, forgetCli = com.mbta.app.terminal.CliPtyBridge::forgetOrchSessions) }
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
            override suspend fun conversationTitle(session: AgentSession, conn: AiConnection): String = when {
                conn.usesHiddenWebBridge() -> headlessWebBridge.queries.pageTitle(com.mbta.app.model.webSessionKey(conn.id, session.id)).orEmpty()
                conn.kind == ConnectionKind.REMOTE_CONTROL -> {
                    val kind = conn.bridgeKind()
                    val cliId = RemoteMerge.cliIdToRead(session, kind, com.mbta.app.terminal.CliPtyBridge.savedCliId(session.id, kind))
                    if (cliId.isBlank()) "" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.mbta.app.terminal.ConversationTitles.read(kind, cliId)
                    }
                }
                else -> ""
            }
            override fun orchV2(): com.mbta.app.chat.v2.OrchV2Entry? = orchV2Engine
            override fun isOrchMainBusy(sessionId: String): Boolean = orchV2Engine.isMainBusyForQueue(sessionId)
            override fun isOrchBusy(sessionId: String): Boolean {
                if (orchV2Engine.isMainBusyForQueue(sessionId)) return true
                val snap = orchV2Engine.uiBoardSnapshot(sessionId) ?: return false
                return snap.mainBusy || snap.mergeQueueTaskIds.isNotEmpty() || snap.lanes.any { it.stateName in V2_WORKING_STATES }
            }
            override fun currentActiveSessionId(): String = activeSessionId
            override fun isSessionInView(sessionId: String): Boolean = activeSessionId == sessionId && isAppForegroundState
            override fun isAppForeground(): Boolean = isAppForegroundState
            override fun toast(message: String, long: Boolean) = showToast(message, long)
            override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) =
                emitNotify(sessionId, title, body, isUrgent, actions)
            override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) = recordUsage(conn, reply)
            override fun quotaPercentOf(conn: AiConnection): Int? = tokenUsageMap[conn.id]?.let { u ->
                if (u.quotaResetFiveHourMs > 0L && System.currentTimeMillis() >= u.quotaResetFiveHourMs) null else u.quotaPercent
            }
            override fun cancelWebRequest(key: String) = gateway.cancelWebRequest(key)
            override suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean =
                gateway.insertWhileAnswering(key, kind, text)
            override suspend fun cancelBridgeSession(sessionId: String) {
                WorkspaceClient.cancelSession(sessionId)
            }
            override suspend fun fetchProjectRules(cwd: String): String =
                WorkspaceClient.fetchProjectRules(cwd)
            override suspend fun fetchGlobalRules(): String = loadGlobalRulesForSend()
            override suspend fun fetchSkillContent(name: String): String =
                WorkspaceClient.fetchGlobalSkill(name)?.content.orEmpty()
            override fun wikiOn(): Boolean = true
            override fun wikiAutoSave(question: String, answer: String) =
                com.mbta.app.terminal.WikiIngest.autoSave(context.applicationContext, question, answer)
            override suspend fun wikiSearch(query: String): String =
                WorkspaceClient.wikiSearch(query)?.joinToString("\n") { "${it.page} | ${it.line}" }
                    ?: "위키를 읽지 못했습니다 (${com.mbta.app.terminal.WikiLocal.NEEDS_PYTHON})"
            override suspend fun wikiRecord(record: com.mbta.app.chat.WikiLookup.Record): String =
                WorkspaceClient.wikiRecord(record.page, record.fact, record.source, record.replaces).second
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
    fun isV2Busy(sess: AgentSession?): Boolean {
        orchV2Tick
        if (sess == null) return false
        val snap = orchV2Engine.uiBoardSnapshot(sess.id) ?: return false
        return snap.mainBusy || snap.mergeQueueTaskIds.isNotEmpty() || snap.lanes.any { it.stateName in V2_WORKING_STATES }
    }
    fun isV2Active(sess: AgentSession?): Boolean {
        orchV2Tick
        if (sess == null) return false
        val snap = orchV2Engine.uiBoardSnapshot(sess.id) ?: return false
        return snap.mainBusy || snap.lanes.isNotEmpty()
    }
    fun hasV2Question(sess: AgentSession?): Boolean {
        orchV2Tick
        if (sess == null) return false
        val snap = orchV2Engine.uiBoardSnapshot(sess.id) ?: return false
        return snap.lanes.any { laneBadgeKind(it.stateName) == SessionBadgeKind.QUESTION }
    }
    fun sendAuto(sess: AgentSession, conn: AiConnection, text: String) {
        if (conn.supportsOrch() && isV2Active(sess)) chatRunner.send(sess, conn, text)
        else chatRunner.sendDirect(sess, conn, text)
    }
    DisposableEffect(context) {
        val prefs = com.mbta.app.data.AppPrefs.uiPrefs(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            idleCompactEnabled = com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)
            idleCompactMinutes = com.mbta.app.data.AppPrefs.getIdleCompactMinutes(context)
            idleCompactMinTokensK = com.mbta.app.data.AppPrefs.getIdleCompactMinTokensK(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun syncHeadlessCompactedSessions(compactedIds: Set<String> = emptySet()) {
        val pendingIds = compactedIds + com.mbta.app.service.IdleCompactScheduler.consumePendingHeadlessCompactedIds()
        val busyIds = sendingMap.filterValues { it }.keys
        sessionRepo.syncCompactedFromStorage(compactedIds = pendingIds, busyIds = busyIds)
    }

    var idleCompactingNow by remember { mutableStateOf(false) }
    // 워커의 CLI 에 뜬 선택 창은 오케 화면에 보이지 않으므로 대화에 알림. 앱이 스스로 닫는 창(신뢰·한도)은 잠시 기다려 거름
    LaunchedEffect(orchV2Engine) {
        androidx.compose.runtime.snapshotFlow {
            com.mbta.app.terminal.CliPtyBridge.overlayMap
                .filterKeys { com.mbta.app.terminal.CliPtyBridge.isOrchSession(it) }
                .mapValues { (_, o) -> o.title + o.options.joinToString(" / ") { it.label }.let { if (it.isBlank()) "" else " (선택지: $it)" } }
        }.distinctUntilChanged().collectLatest { waiting ->
            delay(5_000L)
            orchV2Engine.reportWaitingWorkers(waiting)
        }
    }

    // 백그라운드에서도 일이 이어지게: 보내는 중인 대화·오케 일·자동 압축이 하나라도 있으면 포그라운드 서비스를 켜 둠 (끝나면 끔).
    // 서비스가 앱 프로세스를 살려 두므로, 화면이 가려져도 워커 결과를 받아 게이트·머지·메인 호출로 넘기는 일이 멈추지 않음
    val keepAliveGate = remember {
        com.mbta.app.service.KeepAliveGate(
            scope = scope,
            work = {
                val waitingCli = com.mbta.app.terminal.CliPtyBridge.waitingForUser()
                com.mbta.app.service.keepAliveWork(
                    sending = chatState.sendingMap.filterValues { it }.keys.toSet(),
                    waitingForUser = waitingCli + chatState.webQuestionMap.keys,
                    compacting = idleCompactingNow,
                    orchActive = orchV2Engine.isActive(),
                    orchProgressing = orchV2Engine.isProgressing(waitingCli),
                    followingBackground = com.mbta.app.terminal.CliPtyBridge.waitingForBackground().isNotEmpty(),
                )
            },
            turnOn = { com.mbta.app.service.AgentKeepAliveService.start(context, "AI 작업 진행 중...") },
            isOn = { com.mbta.app.service.AgentKeepAliveService.isOn() },
            turnOff = { com.mbta.app.service.AgentKeepAliveService.stop(context) },
            renew = { com.mbta.app.service.AgentKeepAliveService.holdWakeLock(context) },
            nowMs = { android.os.SystemClock.elapsedRealtime() },
        )
    }
    // 앱이 뒤에 있으면 Compose 가 화면을 다시 그리지 않으므로, 그리기를 거치지 않고 상태 변화를 직접 받음
    LaunchedEffect(keepAliveGate) {
        androidx.compose.runtime.snapshotFlow {
            orchV2Tick
            idleCompactingNow
            chatState.sendingMap.toMap()
            chatState.webQuestionMap.toMap()
            com.mbta.app.terminal.CliPtyBridge.waitingForUser()
            com.mbta.app.terminal.CliPtyBridge.waitingForBackground()
            Any() // 읽은 상태가 바뀔 때마다 늘 새 값으로 전달
        }.collect { keepAliveGate.check() }
    }
    fun triggerIdleCompactIfDue() {
        if (!com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)) return
        if (com.mbta.app.service.IdleCompactScheduler.isHeadlessRunning) return
        val idleMs = com.mbta.app.data.AppPrefs.getIdleCompactMinutes(context) * 60_000L
        val minTokens = com.mbta.app.data.AppPrefs.getIdleCompactMinTokens(context)
        scope.launch {
            val measured = com.mbta.app.service.IdleContextSizes.measure(sessions, connections, minTokens)
            val jobs = sessionCompactor.compactIdle(
                System.currentTimeMillis(), idleMs, minTokens, measured, com.mbta.app.terminal.CliPtyBridge.waitingForBackground()
            )
            if (jobs.isEmpty()) return@launch
            com.mbta.app.service.AgentKeepAliveService.start(context, "유휴 세션 ${jobs.size}개 자동 컴팩트 중...")
            idleCompactingNow = true
            keepAliveGate.check()
            try {
                jobs.forEach { it.join() }
            } finally {
                idleCompactingNow = false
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

    // 백그라운드 작업의 결과를 기다리는 세션도 쉬는 것이 아님
    val idleBusyKey = (sendingMap.filterValues { it }.keys + com.mbta.app.terminal.CliPtyBridge.waitingForBackground()).sorted()
    val idleActivityKey = sessions.map {
        "${it.id}:${it.archived}:${it.pendingRequestId.isNotBlank()}:${it.messages.size}:${com.mbta.app.chat.ContextCompaction.estimateTokens(it.messages)}:${it.lastActivityTimestamp()}"
    }
    LaunchedEffect(isAppForegroundState) {
        if (!isAppForegroundState) return@LaunchedEffect
        val summary = com.mbta.app.terminal.CliAutoUpdater.runIfDue(
            context = context,
            isBusy = { sendingMap.values.any { it } || orchV2Engine.isActive() },
        )
        if (summary?.updatedAny == true) {
            showToast(summary.message, true)
        }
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
            minTokens = minTokens,
            measured = com.mbta.app.service.IdleContextSizes.measure(sessions, connections, minTokens)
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
            val st = WorkspaceClient.fetchStatus(dir)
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
        // v2 오케스트레이터는 pendingRequestId 를 쓰지 않으므로, pendingRequestId 가 있으면 v2 활성 폴더 메인이라도 일반 전송 되받기를 수행
        val pending = sessions.filter { it.pendingRequestId.isNotBlank() }
        var attached = 0
        for (sess in pending) {
            val conn = connections.find { it.id == sess.connectionId && it.enabled }
            if (conn != null) { chatRunner.reattach(sess, conn); attached++ }
        }
        android.util.Log.i("MbtARefresh", "되받기: 대기 ${pending.size}개 중 ${attached}개 시도 (연결 ${connections.size}개, 복귀 $returnCount)")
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
            activeSessionId = session.id
            store.saveActiveSessionId(session.id)
        } else deliverHandoff(transfer, session.id)
    }

    fun deleteSession(session: AgentSession) {
        // 실행 중이면 먼저 멈춤 (웹 창 중지·브릿지 취소·폴더 메인이면 이번 오케 서브·v2 작업 정지 포함). 대기열은 보내지 않음
        val conn = connections.find { it.id == session.connectionId }
        if (conn != null && (chatState.sendingMap[session.id] == true || chatState.activeJobs.containsKey(session.id))) {
            chatRunner.cancelSessionTask(session, conn, drainQueue = false)
        }
        // 재시도 대기만 남은 경우는 바쁨·작업 줄에 안 보이므로 열려 있는 오케 작업도 늘 취소
        cancelV2OpenTasks(session.id)
        // 오케 기록(폴더·CLI 연결)은 취소가 끝난 뒤에 지워짐
        orchV2Engine.forget(session.id)
        com.mbta.app.terminal.CliPtyBridge.forgetSession(session.id)
        chatState.forgetSession(session.id)
        val releasedKey = com.mbta.app.model.webSessionKey(session.connectionId.orEmpty(), session.id)
        webHost.releaseWebView(releasedKey)
        forgetWebApplied(releasedKey)
        com.mbta.app.data.AppPrefs.setGeminiTaskSession(context, session.id, false)
        com.mbta.app.data.AppPrefs.clearSessionOrchV2Overrides(context, session.id)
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
        // 답을 받는 중이면 먼저 멈춤 (deleteSession 과 같은 순서). 대기열은 보내지 않음
        val conn = connections.find { it.id == session.connectionId }
        if (conn != null && (chatState.sendingMap[session.id] == true || chatState.activeJobs.containsKey(session.id))) {
            chatRunner.cancelSessionTask(session, conn, drainQueue = false)
        }
        // 재시도 대기만 남은 경우는 바쁨·작업 줄에 안 보이므로 열려 있는 오케 작업도 늘 취소
        cancelV2OpenTasks(session.id)
        forgetWebApplied(key)
        // 웹 창을 남기면 다음 전송이 그 창의 예전 대화를 그대로 이어 씀. 닫고, 다음 전송은 웹·브리지 모두 새 대화로 시작
        com.mbta.app.terminal.CliPtyBridge.forgetSession(session.id)
        webHost.releaseWebView(key)
        sessionRepo.update { list ->
            list.map {
                if (it.id == session.id) it.copy(webConversationUrl = "", cliSessionId = "", freshConversation = true, messages = emptyList()) else it
            }
        }
    }

    // 모델·effort 는 여기서 저장만 하고, 웹 화면에는 다음 명령을 보내기 직전에 적용 (AgentGateway)
    fun selectModelForSession(session: AgentSession, conn: AiConnection, model: String) {
        sessionRepo.update { list -> list.map { if (it.id == session.id) it.copy(selectedModel = model) else it } }
    }

    fun selectEffortForSession(session: AgentSession, conn: AiConnection, effort: String) {
        val curModel = session.selectedModel.ifBlank { conn.model.ifBlank { com.mbta.app.model.defaultModelFor(conn) } }
        val hasParen = com.mbta.app.model.extractParenEffort(curModel).isNotBlank()
        val hasHyphen = !hasParen &&
            conn.kind == ConnectionKind.REMOTE_CONTROL &&
            conn.bridgeKind() == "agy" &&
            com.mbta.app.model.extractHyphenEffort(curModel).isNotBlank()
        val updatedModel = when {
            hasParen -> "${com.mbta.app.model.stripParenEffort(curModel)} ($effort)"
            hasHyphen -> com.mbta.app.model.stripEffortSuffix(curModel)
            else -> session.selectedModel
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
        if (!session.skipPermissions) orchV2Engine.autoApproveEnabled(session.id)
    }

    /** '답 이어받는 중'이 확정되면 기다리던 대기열을 이어 보냄. 일부만 읽힌 답일 수 있어 웹·CLI 작업이 끝날 때까지 기다림 */
    fun continueQueueAfterSettled(sessionId: String) {
        if (chatRunner.queueOf(sessionId).isEmpty()) return
        val conn = sessions.find { it.id == sessionId }?.let { s -> connections.find { it.id == s.connectionId } } ?: return
        scope.launch {
            if (conn.usesHiddenWebBridge()) {
                val key = com.mbta.app.model.webSessionKey(conn.id, sessionId)
                while (kotlinx.coroutines.withTimeoutOrNull(2000L) {
                        kotlinx.coroutines.suspendCancellableCoroutine<String?> { done ->
                            headlessWebBridge.queries.readWebActivity(key) { if (done.isActive) done.resumeWith(Result.success(it)) }
                        }
                    } != null) kotlinx.coroutines.delay(1500L)
            } else {
                while (gateway.isBridgeRunning(sessionId)) kotlinx.coroutines.delay(1500L)
            }
            chatRunner.sendQueuedIfSettled(sessionId)
        }
    }

    /** 웹·CLI 에서 읽은 대화를 앱의 세션에 반영. 이 기록으로 더 바꿀 것이 없게 됐으면 그때의 앱 대화, 반영하지 못했으면 null */
    fun applyFetched(sessionId: String, raw: List<ChatMessage>): List<ChatMessage>? {
        // 인수인계·압축 요약의 요청과 답은 앱 대화에 가져오지 않음
        val fetched = HandoffText.withoutSummaryExchange(raw)
        if (sendingMap[sessionId] == true) return null
        val latest = sessions.find { it.id == sessionId } ?: return null
        // 오케가 현재 동작 중일 때만 CLI 로그 병합을 건너뜀 (오케 종료 후 일반 대화 백그라운드 동기화는 허용)
        if (isV2Active(latest)) return null
        if (!RemoteMerge.appliesTo(latest)) return null
        val merged = RemoteMerge.merge(latest.messages, fetched) ?: return latest.messages
        val oldLast = latest.messages.lastOrNull()
        val newLast = merged.lastOrNull()
        val resolvedChecking = oldLast?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } == true &&
            newLast?.let { com.mbta.app.model.InterruptedMessages.isChecking(it) } != true
        val gotNewCompletedAnswer = newLast != null &&
            newLast.role == MessageRole.ASSISTANT &&
            !newLast.isError &&
            !com.mbta.app.model.isBackgroundProgressMessage(newLast) &&
            !com.mbta.app.model.InterruptedMessages.isChecking(newLast) &&
            (oldLast == null || oldLast.id != newLast.id || oldLast.content != newLast.content)
        sessionRepo.update { list ->
            list.map {
                if (it.id != sessionId) it
                else it.copy(messages = merged, pendingRequestId = if (resolvedChecking) "" else it.pendingRequestId)
            }
        }
        if (gotNewCompletedAnswer && (sessionId != primarySession?.id || !isAppForegroundState)) {
            unreadDoneSessions[sessionId] = true
        }
        if (resolvedChecking) continueQueueAfterSettled(sessionId)
        return merged.takeIf { RemoteMerge.merge(it, fetched) == null }
    }

    val transcriptPoll = remember { com.mbta.app.terminal.TranscriptPoll() }

    /** 보고 있는 CLI 세션의 기록이 바뀌었을 때만 읽어 반영 */
    suspend fun pollTranscript(sess: AgentSession, kind: String, cliId: String, agentName: String) {
        // 폴더 메인의 대화는 기록으로 맞추지 않음. agy 만 백그라운드 작업 표시 때문에 읽음
        val applies = RemoteMerge.appliesTo(sess)
        if (!applies && kind != "agy") return
        val before = if (applies) sessions.find { it.id == sess.id }?.messages ?: return else emptyList()
        val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            transcriptPoll.fetch(sess.id, kind, cliId, agentName, before)
        } ?: return
        val after = if (applies) applyFetched(sess.id, fetched.messages) else before
        if (after != null) transcriptPoll.settled(sess.id, fetched, after)
    }

    /** 백그라운드 작업 뒤에 이어진 답을 대화에 넣고 알림. 앱이 앞에 있으면 알림은 뜨지 않음 (onNotifyEvent) */
    suspend fun showFollowUp(sessionId: String, answer: String) {
        val sess = sessionRepo.sessions.find { it.id == sessionId } ?: return
        val conn = connections.find { it.id == sess.connectionId }?.takeIf { it.kind == ConnectionKind.REMOTE_CONTROL } ?: return
        val kind = conn.bridgeKind()
        val cliId = RemoteMerge.cliIdToRead(sess, kind, com.mbta.app.terminal.CliPtyBridge.savedCliId(sess.id, kind))
        if (cliId.isNotBlank()) pollTranscript(sess, kind, cliId, conn.name)
        val n = com.mbta.app.chat.answerNotice(conn.labelIn(connections), answer)
        emitNotify(sessionId, n.title, n.body, n.urgent, n.actions)
    }
    val latestFollowUp by rememberUpdatedState<suspend (String, String) -> Unit> { sid, answer -> showFollowUp(sid, answer) }
    DisposableEffect(Unit) {
        com.mbta.app.terminal.CliPtyBridge.onFollowUp = { sid, answer ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { latestFollowUp(sid, answer) }
        }
        onDispose { com.mbta.app.terminal.CliPtyBridge.onFollowUp = null }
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
            if (isV2Active(sess)) return skip("오케 동작 중")
            val bridgeKind = conn.bridgeKind()
            val effectiveCliId = RemoteMerge.cliIdToRead(sess, bridgeKind, com.mbta.app.terminal.CliPtyBridge.savedCliId(sess.id, bridgeKind))
            if (effectiveCliId.isBlank()) return skip("읽을 CLI 대화 없음")
            scope.launch {
                val fetched = WorkspaceClient.fetchSessionMessagesWithId(
                    kind = bridgeKind,
                    sessionId = effectiveCliId,
                    agentName = conn.name,
                    mbtaSessionId = sess.id
                )
                if (sess.cliSessionId.isBlank() && fetched.cliSessionId.isNotBlank()) {
                    sessionRepo.updateSession(sess.id) {
                        if (it.connectionId == conn.id && it.cliSessionId.isBlank()) it.copy(cliSessionId = fetched.cliSessionId) else it
                    }
                }
                mergeFetched(fetched.messages)
            }
        }
    }

    /**
     * 세션의 AI(연결·모델)를 바꿈. 연결이 바뀌면 예전 AI 의 대화에 이어 붙지 않게 웹 대화 주소·CLI 세션·effort 를 비우고,
     * 새 AI 가 앱 기록을 받지 않는 연결(웹·CLI)이면 다음 전송에 앞 대화 원문을 붙이게 표시함 (API 는 기록을 늘 보내므로 안 붙임)
     */
    fun changeSessionAi(
        sessionId: String,
        conn: AiConnection,
        model: String,
        effort: String? = null,
        extra: (AgentSession) -> AgentSession = { it }
    ) {
        var switchedConnection = false
        sessionRepo.updateSession(sessionId) {
            val changedAi = it.connectionId != conn.id
            if (changedAi) switchedConnection = true
            val nextEffort = effort ?: if (changedAi) "" else it.selectedEffort
            extra(it.copy(
                connectionId = conn.id,
                selectedModel = model,
                selectedEffort = nextEffort,
                webConversationUrl = if (changedAi) "" else it.webConversationUrl,
                cliSessionId = if (changedAi) "" else it.cliSessionId,
                carryTranscript = if (changedAi) it.messages.isNotEmpty() && conn.forgetsAppHistory() else it.carryTranscript
            ))
        }
        if (switchedConnection) {
            chatRunner.cancelWebRunForAiChange(sessionId, conn)
            if (sendingMap[sessionId] == true || com.mbta.app.terminal.CliPtyBridge.isRunningTurn(sessionId)) {
                com.mbta.app.terminal.CliPtyBridge.clearSavedSessionIds(sessionId)
            } else {
                com.mbta.app.terminal.CliPtyBridge.forgetSession(sessionId)
            }
        }
    }

    // 앱을 다시 켜서 그 세션 화면이 보이게 되면 '새 결과' 표시를 내림 (백그라운드에서 끝난 답)
    LaunchedEffect(activeSessionId, isAppForegroundState) {
        if (isAppForegroundState) unreadDoneSessions.remove(activeSessionId)
    }
    // adb 진단: 화면이 읽을 값·동작을 내놓음 (진단이 꺼져 있으면 아무도 읽지 않음) / 시작 창과 창 전환을 사건 로그로 알림
    androidx.compose.runtime.SideEffect {
        AppProbe.bind(AppProbe.Handle(
            repo = sessionRepo, chatState = chatState,
            activeSessionId = { activeSessionId }, activeFolderKey = { null }, foreground = { isAppForegroundState },
            openSession = { id ->
                unreadDoneSessions.remove(id)
                activeSessionId = id
                store.saveActiveSessionId(id)
                sessionRepo.sessions.find { it.id == id }?.let { refreshSessionFromRemote(it) }
            },
            sendText = { sid, text ->
                val sess = sessionRepo.sessions.find { it.id == sid }
                val conn = sess?.let { s -> connections.filter { it.enabled }.find { it.id == s.connectionId } }
                if (sess != null && conn != null) { sendAuto(sess, conn, text); true } else false
            },
            enabledConnections = { enabledConnections },
            reportToSession = { sid, sender, body ->
                val target = sessionRepo.sessions.find { it.id == sid }
                if (target == null || body.isBlank()) {
                    false
                } else {
                    val label = sender.ifBlank { "세션 보고" }
                    sessionRepo.updateSession(sid) { s ->
                        s.copy(
                            messages = s.messages + ChatMessage(
                                id = "report_${UUID.randomUUID()}",
                                role = MessageRole.ASSISTANT,
                                content = body,
                                agentName = label
                            )
                        )
                    }
                    if (!(isAppForegroundState && activeSessionId == sid)) {
                        unreadDoneSessions[sid] = true
                    }
                    emitNotify(sid, "📨 ${target.title.ifBlank { "세션" }} ($label)", body.take(160), false, emptyList())
                    com.mbta.app.util.AppEvents.emit("session-report") { "to=${sid.take(8)} len=${body.length}" }
                    true
                }
            },
            ptySnapshots = {
                val ids = (
                    com.mbta.app.terminal.CliPtyBridge.statusMap.keys +
                        com.mbta.app.terminal.CliPtyBridge.overlayMap.keys +
                        com.mbta.app.terminal.CliPtyBridge.questionMap.keys
                    ).toSortedSet()
                ids.map { id ->
                    AppProbe.PtySnapshot(
                        sessionId = id,
                        status = com.mbta.app.terminal.CliPtyBridge.statusMap[id].orEmpty(),
                        hasOverlay = com.mbta.app.terminal.CliPtyBridge.overlayMap.containsKey(id),
                        hasQuestion = com.mbta.app.terminal.CliPtyBridge.questionMap.containsKey(id),
                        hasBgTasks = com.mbta.app.terminal.CliPtyBridge.hasActiveBackgroundTasks(id),
                        progressTail = com.mbta.app.terminal.CliPtyBridge.getProgress(id).takeLast(5)
                    )
                }
            },
            webLogsText = { webDiagnostics.getLogsText() }
        ))
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AppProbe.unbind() } }
    LaunchedEffect(Unit) {
        com.mbta.app.util.AppEvents.emit("startup-window") {
            "kind=session session=${activeSessionId.take(8)} savedFolder=${store.loadActiveFolderKey().isNotBlank()}"
        }
    }
    LaunchedEffect(activeSessionId) {
        com.mbta.app.util.AppEvents.emit("window") { "kind=session session=${activeSessionId.take(8)}" }
    }

    fun retryLastInSession(session: AgentSession, conn: AiConnection) {
        val lastUserIdx = session.messages.indexOfLast { it.isUserRequest }
        if (lastUserIdx == -1) return
        val lastPrompt = session.messages[lastUserIdx].content
        val trimmed = session.messages.take(lastUserIdx)
        val cleaned = session.copy(messages = trimmed)
        sessionRepo.update { list -> list.map { if (it.id == session.id) cleaned else it } }
        sendAuto(cleaned, conn, lastPrompt)
    }

    /** 알림을 눌렀을 때: 그 세션을 열고, 알림 버튼 답이 있으면 바로 보냄 */
    fun applyNotificationAction(targetSid: String, action: NotificationReply?) {
        val targetSess = sessions.find { it.id == targetSid } ?: return
        activeSessionId = targetSess.id
        store.saveActiveSessionId(targetSess.id)
        unreadDoneSessions.remove(targetSess.id)
        val replyText = action?.reply ?: return
        val targetConn = connections.find { it.id == targetSess.connectionId } ?: return
        val working = isSessionWorking(targetSess, sendingMap[targetSess.id] == true) || activeJobs[targetSess.id] != null || isV2Busy(targetSess)
        if (!com.mbta.app.chat.canRunNoticeAction(targetSess, action.messageId, replyText, working)) return
        if (replyText == com.mbta.app.chat.RETRY_REPLY) {
            retryLastInSession(targetSess, targetConn)
            return
        }
        val isPermChoice = replyText in setOf("허용", "허용 안 함", "항상 허용", "거부")
        if (isPermChoice && targetConn.usesHiddenWebBridge()) {
            gateway.clickWebActionButton(com.mbta.app.model.webSessionKey(targetConn.id, targetSess.id), replyText) { clicked ->
                if (clicked) chatRunner.onWebQuestion(targetSess.id, null)
                else sendAuto(targetSess, targetConn, replyText)
            }
        } else {
            sendAuto(targetSess, targetConn, replyText)
        }
    }

    // 앱이 이미 떠 있을 때는 화면이 앞으로 오기를 기다리지 않고 알림 버튼 답을 바로 처리 (화면이 멈춰 있으면 화면을 열 때까지 안 보내지던 문제)
    // 처음 그릴 때의 함수를 붙잡지 않게 늘 마지막으로 그린 화면의 함수를 부름
    val latestNotificationAction by rememberUpdatedState<(String, NotificationReply?) -> Unit> { sid, action -> applyNotificationAction(sid, action) }
    DisposableEffect(Unit) {
        NotificationActionBridge.handler = { sid, action -> latestNotificationAction(sid, action) }
        onDispose { NotificationActionBridge.handler = null }
    }

    // 앱이 꺼져 있다가 알림으로 시작된 경우: 시작 인텐트에 담긴 값을 처리
    LaunchedEffect(pendingNotifSessionId, pendingNotifReply) {
        val targetSid = pendingNotifSessionId ?: return@LaunchedEffect
        val replyPair = pendingNotifReply
        applyNotificationAction(targetSid, replyPair?.takeIf { it.sessionId == targetSid })
        onConsumeNotifAction()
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
        orchV2Engine.restoreAll(sessions.map { it.id })
        orchV2Engine.onAppResume()
        chatRunner.nameUntitledSessions()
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

    /** 웹의 질문 카드를 다시 읽어 ? 표시를 맞춤. 웹에서 직접 답했으면 ? 를 내림 */
    suspend fun syncWebQuestion(sess: AgentSession) {
        if (sendingMap[sess.id] == true) return
        val conn = connections.find { it.id == sess.connectionId }?.takeIf { it.enabled && it.usesHiddenWebBridge() } ?: return
        // Remote (계정) 은 새 카드도 읽고, 나머지 웹 연결은 이미 떠 있는 ? 만 다시 확인
        if (conn.kind != ConnectionKind.REMOTE_WEB && sess.id !in webQuestionMap) return
        val webKey = com.mbta.app.model.webSessionKey(conn.id, sess.id)
        if (headlessWebBridge.queries.currentUrl(webKey) == null) return
        val card = gateway.pendingQuestion(webKey)
        if (sendingMap[sess.id] != true) chatRunner.onWebQuestion(sess.id, card)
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
        syncWebQuestion(sess)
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
                                if (m.id == lastWeb.id) m.copy(content = com.mbta.app.model.NO_REPLY_NOTICE, isError = true) else m
                            }
                        )
                    }
                }
                continueQueueAfterSettled(sess.id)
            }
        } else if (conn.kind == ConnectionKind.REMOTE_CONTROL) {
            if (isV2Active(sess)) return
            val bridgeKind = conn.bridgeKind()
            val effectiveCliId = RemoteMerge.cliIdToRead(sess, bridgeKind, com.mbta.app.terminal.CliPtyBridge.savedCliId(sess.id, bridgeKind))
            if (effectiveCliId.isNotBlank()) {
                pollTranscript(sess, bridgeKind, effectiveCliId, conn.name)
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
                                        if (m.id == lastCli.id) m.copy(content = com.mbta.app.model.NO_REPLY_NOTICE, isError = true) else m
                                    }
                                )
                            }
                        }
                        continueQueueAfterSettled(sess.id)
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
    // 동시에 5분 이상 유휴인 비활성 CLI PTY 를 슬립시켜 메모리 점유를 낮춤 (다시 열면 대화 ID로 자동 기상)
    LaunchedEffect(primarySession?.id) {
        com.mbta.app.MainActivity.currentActiveSessionId = primarySession?.id
    }
    LaunchedEffect(sessions, orchV2Tick) {
        com.mbta.app.MainActivity.backgroundProtectedSessionIds = sessions
            .filter { com.mbta.app.model.isBackgroundProgressMessage(it.messages.lastOrNull()) || isV2Active(it) }
            .map { it.id }
            .toSet()
    }
    LaunchedEffect(lifecycleOwner, enabledConnections.size) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                enabledConnections.filter { it.kind == ConnectionKind.REMOTE_CONTROL }
                    .forEach { refreshQuotaForConnection(it, force = false) }
                com.mbta.app.terminal.CliPtyBridge.sleepIdleSessions(
                    activeSessionId = com.mbta.app.MainActivity.currentActiveSessionId,
                    force = false,
                    protectedSessionIds = com.mbta.app.MainActivity.backgroundProtectedSessionIds
                )
                kotlinx.coroutines.delay(60_000L)
            }
        }
    }

    // 앱이 화면에 있고 세션이 보이는 동안 확인 (작업 중이면 1.5초, 유휴 시 4초로 배터리 절감)
    val pollViewed by rememberUpdatedState<suspend () -> Long> {
        val visible = if (!showSettings && !showTerminal && loginConnection == null) {
            listOfNotNull(primarySession)
        } else emptyList()
        // 안 보고 있는 탭에서 실행 중인 CLI 백그라운드 태스크·서브에이전트도 함께 폴링해 배지·완료(✓)·슬립 해제를 즉시 반영
        val bgCliSessions = sessions.filter { s ->
            visible.none { it.id == s.id } &&
                sendingMap[s.id] != true &&
                (com.mbta.app.terminal.CliPtyBridge.hasActiveBackgroundTasks(s.id) ||
                    com.mbta.app.model.isBackgroundProgressMessage(s.messages.lastOrNull()))
        }
        (visible + bgCliSessions).forEach { pollSession(it) }
        // 안 보고 있는 세션의 ? 도 웹에서 답하면 내려감
        sessions.filter { s -> s.id in webQuestionMap && visible.none { it.id == s.id } }.forEach { syncWebQuestion(it) }
        val active = bgCliSessions.isNotEmpty() || visible.any {
            sendingMap[it.id] == true ||
                webActivityMap.containsKey(it.id) ||
                com.mbta.app.terminal.CliPtyBridge.hasActiveBackgroundTasks(it.id) ||
                com.mbta.app.model.isBackgroundProgressMessage(it.messages.lastOrNull())
        }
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
    val viewedWebKeys: Set<String> = if (showSettings || showTerminal || loginConnection != null) emptySet() else {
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
                        val oldConn = connections.find { it.id == saved.id }
                        connections = if (oldConn != null) {
                            connections.map { if (it.id == saved.id) saved else it }
                        } else {
                            connections + saved
                        }
                        store.saveConnections(connections)
                        if (oldConn != null && oldConn.model != saved.model && saved.model.isNotBlank()) {
                            val oldDefault = com.mbta.app.model.defaultModelFor(oldConn)
                            sessionRepo.update { list ->
                                list.map { s ->
                                    if (s.connectionId == saved.id &&
                                        (s.selectedModel.isBlank() || s.selectedModel == oldConn.model || s.selectedModel == oldDefault)
                                    ) {
                                        s.copy(selectedModel = saved.model)
                                    } else s
                                }
                            }
                        }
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
                    tokenUsageMap = tokenUsageMap,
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
                    onOpenTerminal = {
                        showSettings = false
                        val existingTerm = connections.find { it.kind == ConnectionKind.TERMUX_CLI }
                        val termConn = if (existingTerm != null) {
                            if (!existingTerm.enabled) {
                                val enabledTerm = existingTerm.copy(enabled = true)
                                connections = connections.map { if (it.id == enabledTerm.id) enabledTerm else it }
                                store.saveConnections(connections)
                                enabledTerm
                            } else existingTerm
                        } else {
                            val created = AiConnection(
                                id = "conn_${UUID.randomUUID()}",
                                name = "내장 터미널",
                                kind = ConnectionKind.TERMUX_CLI,
                                endpointUrl = com.mbta.app.model.defaultEndpointFor(ConnectionKind.TERMUX_CLI),
                                enabled = true
                            )
                            connections = connections + created
                            store.saveConnections(connections)
                            created
                        }
                        val termIdx = sessionRepo.sessions.count { it.connectionId == termConn.id } + 1
                        val newSess = AgentSession(
                            id = "sess_${UUID.randomUUID()}",
                            title = if (termIdx == 1) "터미널" else "터미널 $termIdx",
                            connectionId = termConn.id
                        )
                        sessionRepo.update { it + newSess }
                        activeSessionId = newSess.id
                        store.saveActiveSessionId(newSess.id)
                    },
                    onRunTerminalCommand = { cmd ->
                        showSettings = false
                        val existingTerm = connections.find { it.kind == ConnectionKind.TERMUX_CLI }
                        val termConn = if (existingTerm != null) {
                            if (!existingTerm.enabled) {
                                val enabledTerm = existingTerm.copy(enabled = true)
                                connections = connections.map { if (it.id == enabledTerm.id) enabledTerm else it }
                                store.saveConnections(connections)
                                enabledTerm
                            } else existingTerm
                        } else {
                            val created = AiConnection(
                                id = "conn_${UUID.randomUUID()}",
                                name = "내장 터미널",
                                kind = ConnectionKind.TERMUX_CLI,
                                endpointUrl = com.mbta.app.model.defaultEndpointFor(ConnectionKind.TERMUX_CLI),
                                enabled = true
                            )
                            connections = connections + created
                            store.saveConnections(connections)
                            created
                        }
                        val termIdx = sessionRepo.sessions.count { it.connectionId == termConn.id } + 1
                        val newSess = AgentSession(
                            id = "sess_${UUID.randomUUID()}",
                            title = if (termIdx == 1) "터미널" else "터미널 $termIdx",
                            connectionId = termConn.id
                        )
                        sessionRepo.update { it + newSess }
                        activeSessionId = newSess.id
                        store.saveActiveSessionId(newSess.id)
                        com.mbta.app.terminal.TerminalManager.queueCommand(cmd)
                    },
                    onBack = { showSettings = false }
                )
            } else if (showTerminal) {
                TerminalScreen(onBack = { showTerminal = false })
            } else {
                Scaffold(
        topBar = {
            if (!isLandscape) Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
                val navEntries = remember(validProjectSessions, sessionSortMode) {
                    groupSessionsByFolder(validProjectSessions, sessionSortMode, emptySet())
                }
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
                val selectedKeyNow = selectedNavKey(navEntries, null, primarySession?.id)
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
                    activeSessionId = sess.id
                    store.saveActiveSessionId(sess.id)
                    refreshSessionFromRemote(sess)
                }

                val selectedCardBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f)
                val selectedCardBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)

                // 최상단 1줄: [세션 탭들 / +] + 우측 액션 아이콘 (검색·설정)
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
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
                            items(navEntries.filterIsInstance<SessionNavEntry.Single>(), key = { it.key }) { entry ->
                                val sess = entry.session
                                val conn = enabledConnections.find { it.id == sess.connectionId }
                                val isSelected = sess.id == primarySession?.id
                                Surface(
                                    modifier = Modifier
                                        .reorderItem(tabReorder, entry.key, Orientation.Horizontal),
                                    onClick = { selectSessionFromTab(sess) },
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
                                        SessionStatusBadge(
                                            sess,
                                            conn,
                                            sendingMap[sess.id] == true || isV2Busy(sess) || com.mbta.app.terminal.CliPtyBridge.hasActiveBackgroundTasks(sess.id),
                                            unreadDoneSessions[sess.id] == true,
                                            sess.id in webQuestionMap || hasV2Question(sess)
                                        )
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
                            item {
                                IconButton(
                                    onClick = {
                                        newSessionDefaultFolder = null
                                        showNewSessionDialog = true
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "새 세션", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Surface(
                                onClick = { showGlobalSearch = true },
                                shape = RoundedCornerShape(6.dp),
                                color = androidx.compose.ui.graphics.Color.Transparent,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Search, contentDescription = "통합 검색", modifier = Modifier.size(17.dp))
                                }
                            }
                            Surface(
                                onClick = { showSettings = true },
                                shape = RoundedCornerShape(6.dp),
                                color = androidx.compose.ui.graphics.Color.Transparent,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Settings, contentDescription = "설정", modifier = Modifier.size(17.dp))
                                }
                            }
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
                sessions = validProjectSessions,
                sortMode = sessionSortMode,
                onMoveSession = { from, to -> sessionRepo.updateUnsaved { list -> list.moved(from, to) } },
                onMoveSessionEnd = { sessionRepo.save() },
                enabledConnections = enabledConnections,
                primarySession = primarySession,
                sendingMap = remember(sendingMap.toMap(), orchV2Tick, sessions) {
                    val extraBusyIds = sessions.filter {
                        isV2Busy(it) || com.mbta.app.terminal.CliPtyBridge.hasActiveBackgroundTasks(it.id)
                    }.map { it.id }
                    if (extraBusyIds.isEmpty()) sendingMap
                    else sendingMap + extraBusyIds.associateWith { true }
                },
                unreadDoneSessions = unreadDoneSessions,
                webQuestionMap = remember(webQuestionMap.toMap(), orchV2Tick, sessions) {
                    val v2QuestionIds = sessions.filter { hasV2Question(it) }.map { it.id }
                    if (v2QuestionIds.isEmpty()) webQuestionMap
                    else webQuestionMap + v2QuestionIds.associateWith { "오케 승인/확인 대기" }
                },
                onSearch = { showGlobalSearch = true },
                onSettings = { showSettings = true },
                onSelectSession = { sess ->
                    unreadDoneSessions.remove(sess.id)
                    activeSessionId = sess.id
                    store.saveActiveSessionId(sess.id)
                    refreshSessionFromRemote(sess)
                },
                onDeleteSession = { sessionPendingDelete = it },
                onNewSession = {
                    newSessionDefaultFolder = null
                    showNewSessionDialog = true
                },
                onSelectModel = { sess, conn, m -> selectModelForSession(sess, conn, m) },
                onSelectEffort = { sess, conn, ef -> selectEffortForSession(sess, conn, ef) }
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        }
        val displayedSession = primarySession
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            if (displayedSession == null) {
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
                val targetConn = enabledConnections.find { it.id == targetSess.connectionId }
                val v2Board = if (targetConn != null && targetConn.supportsOrch()) {
                    remember(orchV2Tick, targetSess.id) {
                        orchV2Engine.uiBoardSnapshot(targetSess.id).toBoardUi()
                    }
                } else null
                val orchLiveStatus = if (v2Board != null && isV2Busy(targetSess)) {
                    val merging = v2Board.lanes.firstOrNull { it.isMerging }
                    val working = v2Board.lanes.filter { it.stateName in V2_WORKING_STATES }
                    when {
                        merging != null -> "머지 진행 중: ${merging.title.ifBlank { merging.id }}"
                        working.isNotEmpty() -> (if (working.all { it.stateName == "QUEUED" }) "워커 대기 중: " else "워커 실행 중: ") +
                            "${working.joinToString(", ") { it.title.ifBlank { it.id } }}" +
                            (roundProgressText(v2Board)?.let { " · $it" } ?: "")
                        v2Board.mainBusy -> v2Board.mainPhase.ifBlank { "최종 답변 작성 중…" }
                        else -> "오케 처리 중…"
                    }
                } else null
                Column(modifier = Modifier.fillMaxSize()) {
                    // 오케 현황 보드: 웹·터미널 제외 세션에서 오케가 동작 중(대기 중 제외)일 때만 표시
                    if (v2Board != null) {
                        if (shouldShowOrchBoard(v2Board)) {
                            OrchV2BoardPanel(
                                board = v2Board,
                                onCloseTask = { tid -> orchV2Engine.closeTask(targetSess.id, tid) },
                                onCancelTask = { tid -> orchV2Engine.cancelTask(targetSess.id, tid) },
                                workOf = { tid -> orchV2Engine.taskWork(targetSess.id, tid) },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                if (targetConn?.kind == ConnectionKind.TERMUX_CLI) {
                    TerminalScreen(
                        onBack = {},
                        embedded = true,
                        initialWorkDir = targetSess.workDir.ifBlank { null }
                    )
                } else {
                SessionPane(
                    drafts = sessionDrafts,
                    projectWorkDir = projectOf(targetSess).workDir,
                    showModelControls = !isLandscape,
                    session = targetSess,
                    connection = targetConn,
                    enabledConnections = enabledConnections,
                    customSkills = customSkills,
                    tokenUsage = targetConn?.let { tokenUsageMap[it.id] },
                    isLoggedIn = targetConn?.let { loginStatusMap[it.id] == true } ?: false,
                    isSending = sendingMap[targetSess.id] == true || isV2Busy(targetSess),
                    onSendMessage = { text ->
                        if (targetConn != null) sendAuto(targetSess, targetConn, text)
                    },
                    onSendNow = { text ->
                        if (targetConn != null) {
                            chatRunner.sendNow(targetSess, targetConn, text, directMain = !(targetConn.supportsOrch() && isV2Active(targetSess)))
                        }
                    },
                    onSendDirect = { text ->
                        if (targetConn != null) chatRunner.sendDirect(targetSess, targetConn, text)
                    },
                    onSendOrch = { text ->
                        if (targetConn != null) chatRunner.send(targetSess, targetConn, text)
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
                    liveOrchStatusText = orchLiveStatus,
                    orchWork = { orchV2Engine.roundWork(targetSess.id) },
                    hasOrchHistory = targetConn?.supportsOrch() == true && orchV2Engine.hasOrchHistory(targetSess.id),
                    onWebQuestionClosed = { chatRunner.onWebQuestion(targetSess.id, null) },
                    onQuestionAnswered = { answer -> chatRunner.recordQuestionAnswer(targetSess.id, answer) },
                    onWebUrlChanged = { url -> sessionRepo.update { list -> list.map { if (it.id == targetSess.id) it.copy(webConversationUrl = url) else it } } },
                    onCancelSending = {
                        val directBusy = sendingMap[targetSess.id] == true ||
                            activeJobs.containsKey(targetSess.id) ||
                            chatState.pendingSendNow.containsKey(targetSess.id)
                        val v2Active = isV2Active(targetSess) || isV2Busy(targetSess)
                        if (targetConn != null && directBusy) {
                            chatRunner.cancelSessionTask(targetSess, targetConn, drainQueue = !v2Active)
                        } else if (v2Active) {
                            sessionRepo.updateSession(targetSess.id) { s ->
                                s.copy(
                                    messages = s.messages + com.mbta.app.model.ChatMessage(
                                        id = "msg_${java.util.UUID.randomUUID()}",
                                        role = MessageRole.SYSTEM,
                                        content = com.mbta.app.model.InterruptedMessages.CANCELLED
                                    )
                                )
                            }
                        }
                        cancelV2OpenTasks(targetSess.id)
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
                    },
                    onUpdateSessionRole = { newRole, pinnedByUser ->
                        sessionRepo.updateSession(targetSess.id) {
                            val next = it.copy(role = newRole, rolePinnedByUser = pinnedByUser, autoRoleVersion = AUTO_ROLE_VERSION)
                            // 직접 정한 역할은 기본 이름이나 앱이 붙인 이름을 대신함
                            if (pinnedByUser) com.mbta.app.chat.SessionNaming.named(next, newRole, final = true) else next
                        }
                    },
                    onChangeAi = {
                        aiPickerSessionId = targetSess.id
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
            activeFolderKey = primarySession?.groupFolderKey().orEmpty(),
            sessions = validProjectSessions,
            onSelectHit = { sessId ->
                activeSessionId = sessId
                store.saveActiveSessionId(sessId)
                unreadDoneSessions.remove(sessId)
            },
            onDismiss = { showGlobalSearch = false }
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
        // 불러온 Claude 대화는 기록의 작업 폴더에서만 --resume 되므로 그 폴더의 세션으로 만듦
        val resumeCwd = if (item.url.isBlank() && conn.kind == ConnectionKind.REMOTE_CONTROL && conn.bridgeKind() == "claude") {
            com.mbta.app.terminal.LocalWorkspaceOps.fetchLocalSessionCwd(item.id).takeIf { java.io.File(it).isDirectory }
        } else null
        if (resumeCwd != null) com.mbta.app.terminal.CliPtyBridge.adoptSession(sessId, item.id, resumeCwd)
        val newSess = AgentSession(
            id = sessId,
            title = item.title.take(30),
            connectionId = conn.id,
            workDir = normalizedFolderKey(resumeCwd ?: newSessionDefaultFolder ?: activeWorkDir),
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
                applyMessages(WorkspaceClient.fetchSessionMessages(bridgeKind, item.id, conn.name))
            }
        }
    }

    LaunchedEffect(showNewSessionDialog) {
        if (!showNewSessionDialog) {
            pendingTransfer = null
        }
    }

    aiPickerSessionId?.let { sid ->
        val target = sessions.find { it.id == sid }
        val targetConn = target?.connectionId?.let { cid -> enabledConnections.find { it.id == cid } }
        if (target == null) aiPickerSessionId = null
        else if (targetConn == null || targetConn.supportsOrch()) {
            val initRouter = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(context, target.id, com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER)
            val initWorker = com.mbta.app.data.AppPrefs.getEffectiveOrchV2Slot(context, target.id, com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL)
            OrchRoleModelPickerDialog(
                folderLabel = target.title.trim().ifBlank { "세션" },
                sessionId = target.id,
                connections = enabledConnections,
                initialMainConn = targetConn,
                initialMainModel = target.selectedModel,
                initialMainEffort = target.selectedEffort,
                initialRouterConn = initRouter.connectionId.takeIf { it.isNotBlank() }?.let { cid -> enabledConnections.find { it.id == cid } },
                initialRouterModel = initRouter.model.takeIf { it.isNotBlank() },
                initialRouterEffort = initRouter.effort,
                initialWorkerConn = initWorker.connectionId.takeIf { it.isNotBlank() }?.let { cid -> enabledConnections.find { it.id == cid } },
                initialWorkerModel = initWorker.model.takeIf { it.isNotBlank() },
                initialWorkerEffort = initWorker.effort,
                onConfirm = { sel ->
                    aiPickerSessionId = null
                    changeSessionAi(target.id, sel.mainConn, sel.mainModel, sel.mainEffort)
                    com.mbta.app.data.AppPrefs.setSessionOrchV2Slot(
                        context,
                        target.id,
                        com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER,
                        sel.routerConnId,
                        sel.routerModel,
                        sel.routerEffort,
                    )
                    com.mbta.app.data.AppPrefs.setSessionOrchV2Slot(
                        context,
                        target.id,
                        com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL,
                        sel.workerConnId,
                        sel.workerModel,
                        sel.workerEffort,
                    )
                },
                onDismiss = { aiPickerSessionId = null }
            )
        } else {
            FolderMainPickerDialog(
                folderLabel = "",
                sessionId = target.id,
                connections = enabledConnections,
                title = "${target.title.trim().ifBlank { "세션" }} AI 바꾸기",
                initialConn = targetConn,
                initialModel = target.selectedModel,
                initialEffort = target.selectedEffort,
                confirmLabel = "바꾸기",
                onConfirm = { conn, model, effort ->
                    aiPickerSessionId = null
                    changeSessionAi(target.id, conn, model, effort)
                },
                onDismiss = { aiPickerSessionId = null }
            )
        }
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
            onCreate = { title, connId, customWorkDir, geminiTask ->
                val conn = enabledConnections.find { it.id == connId } ?: return@NewSessionDialog
                val transfer = pendingTransfer
                showNewSessionDialog = false
                scope.launch {
                    val baseDir = normalizedFolderKey(customWorkDir)
                    val newSess = AgentSession(
                        id = "sess_${UUID.randomUUID()}",
                        title = title,
                        connectionId = conn.id,
                        workDir = baseDir
                    )
                    if (geminiTask) com.mbta.app.data.AppPrefs.setGeminiTaskSession(context, newSess.id, true)
                    if (conn.usesHiddenWebBridge()) {
                        webHost.getOrCreateWebView(conn.id, conn.endpointUrl)
                    }
                    sessionRepo.update { list -> list + newSess }
                    openCreated(newSess, transfer)
                }
            }
        )
    }

    val delTarget = sessionPendingDelete
    if (delTarget != null) {
        val isTermSession = connections.find { it.id == delTarget.connectionId }?.kind == ConnectionKind.TERMUX_CLI
        val deleteMessage = if (isTermSession) {
            "'${delTarget.title}' 세션을 닫으시겠습니까?\n실행 중인 내장 터미널은 백그라운드에 유지됩니다."
        } else {
            "'${delTarget.title}' 세션을 삭제하시겠습니까?\n대화 기록이 함께 삭제됩니다."
        }
        AlertDialog(
            onDismissRequest = { sessionPendingDelete = null },
            title = { Text("세션 삭제") },
            text = { Text(deleteMessage) },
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
        roundDone = snap.roundDone,
        roundTotal = snap.roundTotal,
    )
}
