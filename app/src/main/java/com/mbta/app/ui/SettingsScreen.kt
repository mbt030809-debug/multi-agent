package com.mbta.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import com.mbta.app.util.TermuxRemote
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import com.mbta.app.network.GitBridgeClient
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.AppThemeMode
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.CustomSkill
import com.mbta.app.model.RemoteMode
import com.mbta.app.model.autoDetectConnection
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.defaultEndpointFor
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.groupedByBrand
import com.mbta.app.model.displayLabel
import com.mbta.app.model.isHiddenWebBridge
import com.mbta.app.model.kindBadge
import com.mbta.app.model.labelIn
import com.mbta.app.model.shortLabel
import com.mbta.app.util.AppUpdater
import java.util.UUID

private const val TERMUX_BRIDGE_CMD = "nohup python3 ~/MbtA/scripts/mbta-bridge.py > ~/mbta-bridge.log 2>&1 &"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    themeMode: AppThemeMode,
    sessionSortMode: com.mbta.app.model.SessionSortMode = com.mbta.app.model.SessionSortMode.MANUAL,
    onSessionSortModeChanged: (com.mbta.app.model.SessionSortMode) -> Unit = {},
    connections: List<AiConnection>,
    customSkills: List<CustomSkill>,
    loginStatusMap: Map<String, Boolean>,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    onSaveConnection: (AiConnection) -> Unit,
    onDeleteConnection: (String) -> Unit,
    onDeleteSkill: (String) -> Unit,
    onLoginConnection: (AiConnection) -> Unit,
    onCheckUpdate: () -> Unit,
    onCopyDiagnostics: () -> Unit = {},
    totalTokens: Long = 0L,
    onOpenTokenDashboard: () -> Unit = {},
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var editingConnection by remember { mutableStateOf<AiConnection?>(null) }
    var expandedConnId by remember { mutableStateOf<String?>(null) }
    var addingKind by remember { mutableStateOf<ConnectionKind?>(null) }
    var showSmartAdd by remember { mutableStateOf(false) }
    var localSkills by remember { mutableStateOf<List<GitBridgeClient.LocalSkill>>(emptyList()) }
    var localSkillsLoading by remember { mutableStateOf(false) }
    var localSkillsOffline by remember { mutableStateOf(false) }
    var editingLocalSkill by remember { mutableStateOf<GitBridgeClient.LocalSkill?>(null) }
    var deletingLocalSkill by remember { mutableStateOf<GitBridgeClient.LocalSkill?>(null) }
    var showAddSkill by remember { mutableStateOf(false) }
    val skillsScope = rememberCoroutineScope()
    fun reloadLocalSkills() {
        skillsScope.launch {
            localSkillsLoading = true
            val fetched = GitBridgeClient.fetchGlobalSkills()
            if (fetched != null) {
                localSkillsOffline = false
                // 기존 앱 전용 커스텀 스킬이 남아 있으면 통합 로컬 스킬(SKILL.md)로 자동 이관
                if (customSkills.isNotEmpty()) {
                    var migratedAny = false
                    customSkills.forEach { cs ->
                        val slug = cs.command.removePrefix("/").trim()
                        if (slug.isNotBlank() && GitBridgeClient.saveGlobalSkill(slug, cs.description.ifBlank { cs.title }, cs.promptTemplate)) {
                            onDeleteSkill(cs.id)
                            migratedAny = true
                        }
                    }
                    localSkills = if (migratedAny) GitBridgeClient.fetchGlobalSkills() ?: fetched else fetched
                } else {
                    localSkills = fetched
                }
            } else {
                localSkillsOffline = true
            }
            localSkillsLoading = false
        }
    }
    LaunchedEffect(Unit) { reloadLocalSkills() }
    var copiedBanner by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("설정", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        var showConnections by remember { mutableStateOf(connections.isEmpty()) }
        var showManualAdd by remember { mutableStateOf(false) }
        var showSkillsList by remember { mutableStateOf(false) }
        val bridgeScope = rememberCoroutineScope()

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 0. 최상단: 세션 정렬 방식 (핀 고정 세션은 항상 좌측 고정)
            item {
                SettingsSectionHeader("세션 정렬")
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                com.mbta.app.model.SessionSortMode.RECENT to "시간순 (최근 작업)",
                                com.mbta.app.model.SessionSortMode.NAME to "이름순",
                                com.mbta.app.model.SessionSortMode.MANUAL to "유저 자유"
                            ).forEach { (mode, label) ->
                                FilterChip(
                                    selected = sessionSortMode == mode,
                                    onClick = { onSessionSortModeChanged(mode) },
                                    label = { Text(label, fontSize = 11.5.sp) }
                                )
                            }
                        }
                        Text(
                            text = "핀(📌) 고정한 세션은 정렬 방식과 무관하게 좌측에 고정한 순서대로 표시됩니다.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1. 최상단: AI 연결 관리 (한 번 연결하면 기본 접힘, 탭하면 목록 펼침)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "AI 연결 (${connections.size}개) ${if (showConnections) "▴" else "▾"}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { showConnections = !showConnections }
                            .padding(vertical = 4.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { showSmartAdd = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.size(3.dp))
                            Text("스마트 추가", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { showManualAdd = !showManualAdd },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text(if (showManualAdd) "직접 추가 ▴" else "직접 추가 ▾", fontSize = 11.sp)
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(visible = showManualAdd || connections.isEmpty()) {
                    val groups = listOf(
                        "웹" to listOf(ConnectionKind.CLAUDE_WEB, ConnectionKind.CHATGPT_WEB, ConnectionKind.GEMINI_WEB),
                        "브릿지" to listOf(ConnectionKind.REMOTE_CONTROL, ConnectionKind.TERMUX_CLI),
                        "API" to listOf(ConnectionKind.CLAUDE_API, ConnectionKind.OPENAI_API, ConnectionKind.GEMINI_API),
                        "Remote" to listOf(ConnectionKind.REMOTE_WEB)
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            groups.forEach { (groupName, kinds) ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(groupName, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        kinds.forEach { kind ->
                                            OutlinedButton(
                                                onClick = { addingKind = kind },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(32.dp)
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(modifier = Modifier.size(3.dp))
                                                Text(kind.shortLabel(), fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                        if (groupName == "웹") {
                                            OutlinedButton(
                                                onClick = {
                                                    editingConnection = AiConnection(
                                                        id = "conn_${UUID.randomUUID()}",
                                                        name = "Claude Code",
                                                        kind = ConnectionKind.REMOTE_WEB,
                                                        endpointUrl = "https://claude.ai/code",
                                                        enabled = true
                                                    )
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(32.dp)
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(modifier = Modifier.size(3.dp))
                                                Text("Claude Code", fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                        if (groupName == "브릿지") {
                                            OutlinedButton(
                                                onClick = {
                                                    editingConnection = AiConnection(
                                                        id = "conn_${UUID.randomUUID()}",
                                                        name = "OpenCode",
                                                        kind = ConnectionKind.REMOTE_CONTROL,
                                                        endpointUrl = "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/opencode",
                                                        enabled = true
                                                    )
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.height(32.dp)
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(modifier = Modifier.size(3.dp))
                                                Text("OpenCode", fontSize = 11.sp, maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (connections.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "위 버튼으로 AI 연결을 추가해 주세요",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else if (showConnections) {
                connections.groupedByBrand().forEach { (brand, conns) ->
                    item(key = "brand_card_$brand") {
                        val activeConn = conns.find { it.id == expandedConnId }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                            border = BorderStroke(
                                1.dp,
                                if (activeConn != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "$brand · ${conns.size}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    conns.forEach { conn ->
                                        val isSelected = conn.id == expandedConnId
                                        val label = conn.labelIn(connections)
                                        val badge = conn.kindBadge()
                                        val chipText = if (!conn.name.contains(badge, ignoreCase = true) && badge.isNotBlank()) {
                                            "$label · $badge"
                                        } else label
                                        val needsLogin = conn.kind.isHiddenWebBridge() && loginStatusMap[conn.id] != true
                                        val dotColor = when {
                                            !conn.enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                            needsLogin -> MaterialTheme.colorScheme.error
                                            else -> Color(0xFF22C55E)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                            ),
                                            modifier = Modifier.clickable {
                                                expandedConnId = if (isSelected) null else conn.id
                                            }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text("●", fontSize = 8.sp, color = dotColor)
                                                Text(
                                                    text = chipText,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (conn.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                                androidx.compose.animation.AnimatedVisibility(visible = activeConn != null) {
                                    activeConn?.let { conn ->
                                        val subtitle = if (conn.model.isNotBlank()) {
                                            conn.model
                                        } else {
                                            conn.endpointUrl.ifBlank { defaultEndpointFor(conn.kind) }
                                        }
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                                            Text(
                                                text = subtitle,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (conn.kind.isHiddenWebBridge()) {
                                                    val isLoggedIn = loginStatusMap[conn.id] == true
                                                    TextButton(onClick = { onLoginConnection(conn) }) {
                                                        Text(
                                                            text = if (isLoggedIn) "● 로그인됨" else "○ 로그인 필요",
                                                            fontSize = 11.sp,
                                                            maxLines = 1,
                                                            color = if (isLoggedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.weight(1f))
                                                Switch(
                                                    checked = conn.enabled,
                                                    onCheckedChange = { enabled ->
                                                        onSaveConnection(conn.copy(enabled = enabled))
                                                    }
                                                )
                                                IconButton(onClick = { editingConnection = conn }) {
                                                    Icon(Icons.Default.Edit, contentDescription = "편집", modifier = Modifier.size(18.dp))
                                                }
                                                IconButton(onClick = {
                                                    expandedConnId = null
                                                    onDeleteConnection(conn.id)
                                                }) {
                                                    Icon(
                                                        Icons.Default.Delete,
                                                        contentDescription = "삭제",
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(18.dp)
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

            // 2. AI 공통 규칙 · 스킬 (전역 지침 + 통합 스킬 한 카드로 묶음)
            item {
                SettingsSectionHeader("AI 공통 규칙 · 스킬")
                var globalRulesOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isGlobalRulesEnabled(context)) }
                var showGlobalRulesDialog by remember { mutableStateOf(false) }
                var globalRulesDraft by remember { mutableStateOf("") }
                var globalRulesLoading by remember { mutableStateOf(false) }
                var globalRulesSaving by remember { mutableStateOf(false) }
                var globalRulesStatus by remember { mutableStateOf("") }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("전역 지침 (모든 AI 공통)", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text("CLAUDE.md · GEMINI.md 통합 동기화", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        showGlobalRulesDialog = true
                                        globalRulesLoading = true
                                        globalRulesStatus = ""
                                        bridgeScope.launch {
                                            val fresh = GitBridgeClient.fetchGlobalRules()
                                            if (fresh != null) {
                                                com.mbta.app.data.AppPrefs.setCachedGlobalRules(context, fresh)
                                                globalRulesDraft = fresh
                                                globalRulesStatus = "로컬 파일 최신본 불러옴 (${fresh.length}자)"
                                            } else {
                                                globalRulesDraft = com.mbta.app.data.AppPrefs.getCachedGlobalRules(context)
                                                globalRulesStatus = "브릿지 미연결 — 앱 캐시 표시 중"
                                            }
                                            globalRulesLoading = false
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("보기·편집", fontSize = 11.sp)
                                }
                                Switch(
                                    checked = globalRulesOn,
                                    onCheckedChange = { enabled ->
                                        globalRulesOn = enabled
                                        com.mbta.app.data.AppPrefs.setGlobalRulesEnabled(context, enabled)
                                    }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showSkillsList = !showSkillsList },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "통합 스킬 (${localSkills.size}개) ${if (showSkillsList) "▴" else "▾"}",
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                                Text(
                                    if (localSkillsOffline) "브릿지 미연결 (재실행 후 조회 가능)"
                                    else "Claude · agy · API · 웹 AI 공통 적용",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { reloadLocalSkills() },
                                    enabled = !localSkillsLoading,
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "새로고침", modifier = Modifier.size(17.dp))
                                }
                                OutlinedButton(
                                    onClick = { showAddSkill = true },
                                    enabled = !localSkillsOffline,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.size(3.dp))
                                    Text("추가", fontSize = 11.sp)
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(visible = showSkillsList) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (localSkills.isEmpty()) {
                                    Text(
                                        text = if (localSkillsOffline) "브릿지 연결 후 스킬 목록을 볼 수 있습니다." else "등록된 스킬이 없습니다.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    localSkills.forEach { skill ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("/${skill.name}", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                                    if (skill.description.isNotBlank()) {
                                                        Text(
                                                            skill.description,
                                                            fontSize = 11.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                                IconButton(onClick = { editingLocalSkill = skill }, modifier = Modifier.size(32.dp)) {
                                                    Icon(Icons.Default.Edit, contentDescription = "편집", modifier = Modifier.size(16.dp))
                                                }
                                                IconButton(onClick = { deletingLocalSkill = skill }, modifier = Modifier.size(32.dp)) {
                                                    Icon(Icons.Default.Delete, contentDescription = "삭제", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        var a2uiRenderOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isA2UiRenderEnabled(context)) }
                        var a2uiAutoPromptOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isA2UiAutoPromptEnabled(context)) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("A2UI 네이티브 UI 렌더링", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text("채팅의 a2ui 블록을 카드·폼·차트로 표시", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = a2uiRenderOn,
                                onCheckedChange = { enabled ->
                                    a2uiRenderOn = enabled
                                    com.mbta.app.data.AppPrefs.setA2UiRenderEnabled(context, enabled)
                                }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("AI에게 A2UI 자동 안내", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text("요청 시 폼·차트·카드에 A2UI 사용을 권장", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = a2uiAutoPromptOn,
                                onCheckedChange = { enabled ->
                                    a2uiAutoPromptOn = enabled
                                    com.mbta.app.data.AppPrefs.setA2UiAutoPromptEnabled(context, enabled)
                                }
                            )
                        }
                    }
                }

                if (showGlobalRulesDialog) {
                    AlertDialog(
                        onDismissRequest = { if (!globalRulesSaving) showGlobalRulesDialog = false },
                        title = { Text("전역 지침 편집", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    if (globalRulesLoading) "로컬 파일에서 불러오는 중..." else globalRulesStatus,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = globalRulesDraft,
                                    onValueChange = { globalRulesDraft = it },
                                    enabled = !globalRulesLoading && !globalRulesSaving,
                                    placeholder = { Text("모든 AI에게 공통으로 적용할 전역 규칙을 입력하세요", fontSize = 12.sp) },
                                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                                    modifier = Modifier.fillMaxWidth().height(320.dp)
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = !globalRulesLoading && !globalRulesSaving,
                                onClick = {
                                    globalRulesSaving = true
                                    bridgeScope.launch {
                                        com.mbta.app.data.AppPrefs.setCachedGlobalRules(context, globalRulesDraft)
                                        val ok = GitBridgeClient.saveGlobalRules(globalRulesDraft)
                                        globalRulesSaving = false
                                        android.widget.Toast.makeText(
                                            context,
                                            if (ok) "전역 지침 저장됨 (CLAUDE.md · GEMINI.md 동기화)" else "앱 캐시에만 저장됨 (브릿지 미연결)",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        if (ok) showGlobalRulesDialog = false
                                    }
                                }
                            ) {
                                Text(if (globalRulesSaving) "저장 중..." else "저장")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !globalRulesSaving,
                                onClick = { showGlobalRulesDialog = false }
                            ) { Text("닫기") }
                        }
                    )
                }
            }

            // 3. 데이터 · 지식 · 사용량 (토큰 + LLM Wiki)
            item {
                SettingsSectionHeader("데이터 · 지식 · 사용량")
                var wikiRag by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isWikiRagEnabled(context)) }
                var llmWikiStatus by remember { mutableStateOf<GitBridgeClient.LlmWikiStatus?>(null) }
                var llmWikiGraph by remember { mutableStateOf("") }
                var llmWikiDoc by remember { mutableStateOf<Pair<String, String>?>(null) }
                var llmWikiTab by remember { mutableStateOf(0) } // 0: 관계도, 1: 검색, 2: 로그·목차
                var llmWikiQuery by remember { mutableStateOf("") }
                var llmWikiResults by remember { mutableStateOf<List<GitBridgeClient.KnowledgeItem>>(emptyList()) }
                var llmWikiLoading by remember { mutableStateOf(false) }
                var llmWikiModel by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getLlmWikiModel(context)) }
                var showLlmWikiDialog by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    val fetched = GitBridgeClient.fetchLlmWikiStatus()
                    llmWikiStatus = fetched
                    if (fetched != null && fetched.model.isNotBlank() && fetched.model != llmWikiModel) {
                        val oa = connections.firstOrNull {
                            it.kind == com.mbta.app.model.ConnectionKind.OPENAI_API && it.apiKey.isNotBlank()
                        }
                        GitBridgeClient.saveLlmWikiConfig(
                            model = llmWikiModel,
                            openaiApiKey = oa?.apiKey.orEmpty(),
                            openaiEndpoint = oa?.endpointUrl.orEmpty(),
                            openaiModel = oa?.model.orEmpty()
                        )
                    }
                }
                // 정리 실행 중일 때 2초마다 상태를 자동 폴링해 설정창 안에서도 완료 즉시 반영
                LaunchedEffect(llmWikiStatus?.running) {
                    while (llmWikiStatus?.running == true) {
                        kotlinx.coroutines.delay(2000)
                        val updated = GitBridgeClient.fetchLlmWikiStatus()
                        llmWikiStatus = updated
                        if (updated?.running != true) {
                            llmWikiGraph = GitBridgeClient.fetchLlmWikiGraph()
                            break
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("토큰 사용량", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                SettingsStatusBadge(com.mbta.app.model.formatTokens(totalTokens), ok = true)
                            }
                            OutlinedButton(
                                onClick = onOpenTokenDashboard,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("대시보드", fontSize = 11.sp)
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("LLM Wiki (카파시 위키)", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton(
                                        onClick = {
                                            llmWikiDoc = null
                                            showLlmWikiDialog = true
                                            bridgeScope.launch {
                                                llmWikiStatus = GitBridgeClient.fetchLlmWikiStatus()
                                                llmWikiGraph = GitBridgeClient.fetchLlmWikiGraph()
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("관계도 · 검색", fontSize = 11.sp)
                                    }
                                    OutlinedButton(
                                        enabled = !llmWikiLoading && llmWikiStatus?.running != true,
                                        onClick = {
                                            llmWikiLoading = true
                                            val oa = connections.firstOrNull {
                                                it.kind == com.mbta.app.model.ConnectionKind.OPENAI_API && it.apiKey.isNotBlank()
                                            }
                                            bridgeScope.launch {
                                                GitBridgeClient.saveLlmWikiConfig(
                                                    model = llmWikiModel,
                                                    openaiApiKey = oa?.apiKey.orEmpty(),
                                                    openaiEndpoint = oa?.endpointUrl.orEmpty(),
                                                    openaiModel = oa?.model.orEmpty()
                                                )
                                                GitBridgeClient.runLlmWikiNow(force = true)
                                                llmWikiStatus = GitBridgeClient.fetchLlmWikiStatus()
                                                llmWikiLoading = false
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text(
                                            if (llmWikiLoading || llmWikiStatus?.running == true) "정리 중…" else "수동 정리",
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                            val st = llmWikiStatus
                            Text(
                                text = when {
                                    st == null -> "브릿지 재시작 후 상태 표시 (하루 1회 자동 정리)"
                                    st.running -> "문서 ${st.docCount}개 · 정리 실행 중…"
                                    else -> "문서 ${st.docCount}개 · 마지막 정리 ${st.lastRun} (하루 1회 자동)"
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text("정리 모델", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "claude-haiku" to "Claude Haiku",
                                    "gemini-hydrogen" to "Gemini Hydrogen",
                                    "chatgpt-default" to "ChatGPT 기본"
                                ).forEach { (key, label) ->
                                    FilterChip(
                                        selected = llmWikiModel == key,
                                        onClick = {
                                            llmWikiModel = key
                                            com.mbta.app.data.AppPrefs.setLlmWikiModel(context, key)
                                            val oa = connections.firstOrNull {
                                                it.kind == com.mbta.app.model.ConnectionKind.OPENAI_API && it.apiKey.isNotBlank()
                                            }
                                            bridgeScope.launch {
                                                GitBridgeClient.saveLlmWikiConfig(
                                                    model = key,
                                                    openaiApiKey = oa?.apiKey.orEmpty(),
                                                    openaiEndpoint = oa?.endpointUrl.orEmpty(),
                                                    openaiModel = oa?.model.orEmpty()
                                                )
                                                llmWikiStatus = GitBridgeClient.fetchLlmWikiStatus()
                                            }
                                        },
                                        label = { Text(label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("요청마다 위키 자동 참고", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Switch(
                                    checked = wikiRag,
                                    onCheckedChange = {
                                        wikiRag = it
                                        com.mbta.app.data.AppPrefs.setWikiRagEnabled(context, it)
                                    }
                                )
                            }
                        }

                        if (showLlmWikiDialog) {
                            val st = llmWikiStatus
                            AlertDialog(
                                onDismissRequest = {
                                    llmWikiDoc = null
                                    showLlmWikiDialog = false
                                },
                                title = {
                                    Text(
                                        llmWikiDoc?.first ?: "LLM Wiki",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                text = {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (llmWikiDoc != null) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(max = 400.dp)
                                                    .verticalScroll(rememberScrollState())
                                            ) {
                                                Text(llmWikiDoc!!.second, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                                            }
                                        } else {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                FilterChip(
                                                    selected = llmWikiTab == 0,
                                                    onClick = { llmWikiTab = 0 },
                                                    label = { Text("관계도", fontSize = 11.sp) }
                                                )
                                                FilterChip(
                                                    selected = llmWikiTab == 1,
                                                    onClick = { llmWikiTab = 1 },
                                                    label = { Text("검색", fontSize = 11.sp) }
                                                )
                                                FilterChip(
                                                    selected = llmWikiTab == 2,
                                                    onClick = { llmWikiTab = 2 },
                                                    label = { Text("로그 · 목차", fontSize = 11.sp) }
                                                )
                                            }
                                            when (llmWikiTab) {
                                                0 -> {
                                                    if (llmWikiGraph.isNotBlank()) {
                                                        Text(
                                                            "노드를 누르면 해당 위키 문서를 바로 열람합니다.",
                                                            fontSize = 11.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                        WikiGraphView(
                                                            graphJson = llmWikiGraph,
                                                            onOpen = { docId ->
                                                                bridgeScope.launch {
                                                                    llmWikiDoc = GitBridgeClient.fetchLlmWikiDoc(docId)
                                                                }
                                                            },
                                                            height = 320.dp
                                                        )
                                                    } else {
                                                        Text(
                                                            "관계도 불러오는 중… (브릿지 재시작 후 표시됩니다)",
                                                            fontSize = 12.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                                1 -> {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        OutlinedTextField(
                                                            value = llmWikiQuery,
                                                            onValueChange = { llmWikiQuery = it },
                                                            placeholder = { Text("키워드 검색", fontSize = 12.sp) },
                                                            singleLine = true,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                        OutlinedButton(
                                                            onClick = {
                                                                bridgeScope.launch {
                                                                    llmWikiResults = GitBridgeClient.searchKnowledge(llmWikiQuery.trim(), limit = 10)
                                                                }
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                        ) { Text("검색", fontSize = 11.sp) }
                                                    }
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .heightIn(max = 300.dp)
                                                            .verticalScroll(rememberScrollState()),
                                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        if (llmWikiResults.isEmpty()) {
                                                            Text(
                                                                if (llmWikiQuery.isBlank()) "검색어를 입력하고 검색을 누르세요." else "검색 결과가 없습니다.",
                                                                fontSize = 12.sp,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        } else {
                                                            llmWikiResults.forEach { item ->
                                                                Surface(
                                                                    shape = RoundedCornerShape(8.dp),
                                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .clickable {
                                                                            bridgeScope.launch {
                                                                                llmWikiDoc = GitBridgeClient.fetchLlmWikiDoc(item.sessionId)
                                                                            }
                                                                        }
                                                                ) {
                                                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                                        Text(item.title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                                                        Text(item.summary, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                else -> {
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .heightIn(max = 380.dp)
                                                            .verticalScroll(rememberScrollState()),
                                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                                    ) {
                                                        if (st == null) {
                                                            Text("브릿지 응답 없음. 브릿지를 재시작한 뒤 다시 확인해 주세요.", fontSize = 12.sp)
                                                        } else {
                                                            Text(
                                                                "문서 ${st.docCount}개 · 마지막 정리 ${st.lastRun}" + if (st.running) " (실행 중)" else "",
                                                                fontSize = 12.sp,
                                                                fontWeight = FontWeight.Medium,
                                                                color = MaterialTheme.colorScheme.primary
                                                            )
                                                            if (st.dailyLog.isNotBlank()) {
                                                                Text("최근 자동 실행 로그", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                                Text(st.dailyLog, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                            }
                                                            if (st.logMd.isNotBlank()) {
                                                                Text("위키 변경 이력 (log.md)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                                Text(st.logMd, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                            }
                                                            if (st.indexMd.isNotBlank()) {
                                                                Text("문서 목차 (index.md)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                                Text(st.indexMd, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    if (llmWikiDoc != null) {
                                        TextButton(onClick = { llmWikiDoc = null }) { Text("돌아가기") }
                                    } else {
                                        TextButton(onClick = {
                                            bridgeScope.launch {
                                                llmWikiStatus = GitBridgeClient.fetchLlmWikiStatus()
                                                llmWikiGraph = GitBridgeClient.fetchLlmWikiGraph()
                                            }
                                        }) { Text("새로고침") }
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = {
                                        llmWikiDoc = null
                                        showLlmWikiDialog = false
                                    }) { Text("닫기") }
                                }
                            )
                        }
                    }
                }
            }

            // 4. 실행 환경 · 기기 권한 (Termux 브릿지 상시 노출 + 기기 권한 3종은 모두 정상 시 1줄 접힘)
            item {
                SettingsSectionHeader("실행 환경 · 기기 권한")
                val pm = remember(context) { context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager }
                var isIgnoringBatteryOpt by remember {
                    mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
                }
                var a11yEnabled by remember { mutableStateOf(com.mbta.app.service.MbtAAccessibilityService.isRunning()) }
                var adbWifiEnabled by remember { mutableStateOf(com.mbta.app.util.SystemSettings.isAdbWifiEnabled(context)) }
                val okPermCount = listOf(isIgnoringBatteryOpt, a11yEnabled, adbWifiEnabled).count { it }
                var showPermissions by remember { mutableStateOf(okPermCount < 3) }
                val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                androidx.compose.runtime.DisposableEffect(lifecycleOwner, pm) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            isIgnoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                            a11yEnabled = com.mbta.app.service.MbtAAccessibilityService.isRunning()
                            adbWifiEnabled = com.mbta.app.util.SystemSettings.isAdbWifiEnabled(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                var bridgeVersion by remember { mutableStateOf<Int?>(null) }
                var bridgeChecked by remember { mutableStateOf(false) }
                var bridgeVersions by remember { mutableStateOf<TermuxRemote.BridgeVersions?>(null) }
                var bridgeUpdating by remember { mutableStateOf(false) }
                var confirmBridgeUpdate by remember { mutableStateOf(false) }
                var bridgeUpdateMessage by remember { mutableStateOf<String?>(null) }
                suspend fun refreshBridgeInfo() {
                    bridgeVersion = GitBridgeClient.fetchBridgeVersion()
                    bridgeChecked = true
                    bridgeVersions = if (TermuxRemote.hasPermission(context)) TermuxRemote.bridgeVersions(context).getOrNull() else null
                }
                LaunchedEffect(Unit) { refreshBridgeInfo() }
                if (confirmBridgeUpdate) {
                    AlertDialog(
                        onDismissRequest = { confirmBridgeUpdate = false },
                        title = { Text("브릿지 재실행") },
                        text = {
                            val v = bridgeVersions
                            val change = if (v != null && v.updatable) "v${v.running} → v${v.disk} 로 " else ""
                            Text("브릿지를 ${change}다시 시작합니다.\n지금 실행 중인 Claude Code·agy 작업은 끊깁니다. 작업이 없을 때 진행하세요.")
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmBridgeUpdate = false
                                bridgeUpdating = true
                                bridgeUpdateMessage = null
                                bridgeScope.launch {
                                    val failure = TermuxRemote.restartBridge(context).exceptionOrNull()
                                    bridgeUpdateMessage = failure?.message ?: "브릿지를 다시 시작했습니다"
                                    android.widget.Toast.makeText(context, bridgeUpdateMessage, android.widget.Toast.LENGTH_LONG).show()
                                    refreshBridgeInfo()
                                    bridgeUpdating = false
                                }
                            }) { Text("다시 시작") }
                        },
                        dismissButton = { TextButton(onClick = { confirmBridgeUpdate = false }) { Text("취소") } }
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val v = bridgeVersion
                            val ok = bridgeChecked && v != null && v >= GitBridgeClient.MIN_BRIDGE_VERSION
                            val badgeText = when {
                                !bridgeChecked -> "확인 중"
                                v == null -> "미실행"
                                v < GitBridgeClient.MIN_BRIDGE_VERSION -> "v$v (구버전)"
                                bridgeVersions?.updatable == true -> "v$v → v${bridgeVersions?.disk} 업데이트 가능"
                                else -> "v$v"
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                Text("Termux 브릿지", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                SettingsStatusBadge(badgeText, ok = ok)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { confirmBridgeUpdate = true },
                                    enabled = !bridgeUpdating,
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.RestartAlt, contentDescription = "브릿지 재실행", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(TERMUX_BRIDGE_CMD))
                                        copiedBanner = true
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "명령 복사", modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showPermissions = !showPermissions },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("기기 권한", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                SettingsStatusBadge(
                                    text = if (okPermCount == 3) "3/3 정상" else "${okPermCount}/3 켜짐",
                                    ok = okPermCount == 3
                                )
                            }
                            Text(
                                if (showPermissions) "접기 ▴" else "열기 ▾",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        androidx.compose.animation.AnimatedVisibility(visible = showPermissions) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                        Text("백그라운드 실행 유지", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                        SettingsStatusBadge(if (isIgnoringBatteryOpt) "해제됨" else "제한됨", ok = isIgnoringBatteryOpt)
                                    }
                                    OutlinedButton(
                                        onClick = { com.mbta.app.util.SystemSettings.openBatteryOptimization(context, isIgnoringBatteryOpt) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(if (isIgnoringBatteryOpt) "설정" else "해제", fontSize = 11.sp)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                        Text("접근성 폰 조작", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                        SettingsStatusBadge(if (a11yEnabled) "켜짐" else "꺼짐", ok = a11yEnabled)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = { com.mbta.app.util.SystemSettings.openAppDetails(context) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("제한 해제", fontSize = 11.sp)
                                        }
                                        OutlinedButton(
                                            onClick = { com.mbta.app.util.SystemSettings.openAccessibilitySettings(context) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text(if (a11yEnabled) "설정" else "켜기", fontSize = 11.sp)
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                        Text("무선 디버깅", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                        SettingsStatusBadge(if (adbWifiEnabled) "켜짐" else "꺼짐", ok = adbWifiEnabled)
                                    }
                                    OutlinedButton(
                                        onClick = { com.mbta.app.util.SystemSettings.openDevelopmentSettings(context) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(if (adbWifiEnabled) "설정" else "켜기", fontSize = 11.sp)
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                                var rawViewOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isRawViewEnabled(context)) }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("대화 원문(RAW) 보기", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                        Text(
                                            "주고받는 말풍선에 가공 전 원문 확인 버튼 표시",
                                            fontSize = 10.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = rawViewOn,
                                        onCheckedChange = { enabled ->
                                            rawViewOn = enabled
                                            com.mbta.app.data.AppPrefs.setRawViewEnabled(context, enabled)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. 최하단: 앱 테마 · 버전 · 진단 (가끔 쓰는 항목)
            item {
                SettingsSectionHeader("앱 테마 · 정보")
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("앱 테마", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    AppThemeMode.DARK to "다크",
                                    AppThemeMode.LIGHT to "라이트",
                                    AppThemeMode.SYSTEM to "시스템"
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = themeMode == mode,
                                        onClick = { onThemeModeChanged(mode) },
                                        label = { Text(label, fontSize = 11.sp) }
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("v${AppUpdater.getCurrentVersionName(context)}", fontWeight = FontWeight.Medium, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = onCopyDiagnostics,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("진단 로그", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = onCheckUpdate,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("업데이트 확인", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val initialForDialog = editingConnection ?: addingKind?.let { kind ->
        AiConnection(
            id = "conn_${UUID.randomUUID()}",
            name = kind.displayLabel(),
            kind = kind,
            model = defaultModelFor(kind),
            endpointUrl = defaultEndpointFor(kind),
            enabled = true
        )
    }

    if (initialForDialog != null) {
        ConnectionEditorDialog(
            initial = initialForDialog,
            isNew = editingConnection == null,
            onDismiss = {
                editingConnection = null
                addingKind = null
            },
            onSave = { saved ->
                onSaveConnection(saved)
                editingConnection = null
                addingKind = null
            }
        )
    }

    if (showSmartAdd) {
        SmartAddConnectionDialog(
            onDismiss = { showSmartAdd = false },
            onAdd = { conn, openLogin ->
                onSaveConnection(conn)
                showSmartAdd = false
                if (openLogin && conn.kind.isHiddenWebBridge()) {
                    onLoginConnection(conn)
                }
            }
        )
    }
    if (showAddSkill || editingLocalSkill != null) {
        LocalSkillEditorDialog(
            initial = editingLocalSkill,
            onDismiss = {
                showAddSkill = false
                editingLocalSkill = null
            },
            onSave = { name, desc, body ->
                skillsScope.launch {
                    val ok = GitBridgeClient.saveGlobalSkill(name, desc, body)
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "스킬 저장 완료 (모든 AI 동기화)" else "스킬 저장 실패 (브릿지 확인 필요)",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    if (ok) {
                        showAddSkill = false
                        editingLocalSkill = null
                        reloadLocalSkills()
                    }
                }
            }
        )
    }
    deletingLocalSkill?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingLocalSkill = null },
            title = { Text("스킬 삭제") },
            text = { Text("'/${target.name}' 스킬을 삭제할까요?\n원본은 ~/.trash/ 로 안전 이동되고 모든 AI 링크가 해제됩니다.") },
            confirmButton = {
                Button(
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        val name = target.name
                        deletingLocalSkill = null
                        skillsScope.launch {
                            val ok = GitBridgeClient.deleteGlobalSkill(name)
                            android.widget.Toast.makeText(
                                context,
                                if (ok) "'/$name' 삭제 완료 (~/.trash 이동)" else "삭제 실패 (브릿지 확인 필요)",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                            if (ok) reloadLocalSkills()
                        }
                    }
                ) { Text("삭제") }
            },
            dismissButton = {
                TextButton(onClick = { deletingLocalSkill = null }) { Text("취소") }
            }
        )
    }
}

@Composable
private fun LocalSkillEditorDialog(
    initial: GitBridgeClient.LocalSkill?,
    onDismiss: () -> Unit,
    onSave: (name: String, description: String, content: String) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var description by remember(initial) { mutableStateOf(initial?.description ?: "") }
    var content by remember(initial) { mutableStateOf(initial?.content ?: "") }
    val isNew = initial == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "통합 스킬 추가" else "/${initial?.name} 편집") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isNew) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("스킬 이름 (예: my-blog)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("짧은 설명 (선택)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("SKILL.md 지침 본문") },
                    minLines = 6,
                    maxLines = 14,
                    textStyle = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.trim().removePrefix("/").isNotBlank() && content.isNotBlank(),
                onClick = { onSave(name.trim().removePrefix("/"), description.trim(), content) }
            ) {
                Text("저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        }
    )
}

@Composable
private fun SmartAddConnectionDialog(
    onDismiss: () -> Unit,
    onAdd: (AiConnection, Boolean) -> Unit
) {
    var rawInput by remember { mutableStateOf("") }
    val detected = remember(rawInput) {
        if (rawInput.isBlank()) null else autoDetectConnection(rawInput)
    }
    var customName by remember(detected?.suggestedName) {
        mutableStateOf(detected?.suggestedName ?: "")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("스마트 연결 추가") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "URL·API 키 붙여넣기 → 자동 분류",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = { rawInput = it },
                    label = { Text("URL 또는 API 키") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (detected != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "자동 분류: ${detected.kind.displayLabel()}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = if (detected.apiKey.isNotEmpty()) "API 키 감지됨" else detected.endpointUrl,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("표시 이름") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            val canSave = detected != null
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (detected != null && detected.kind.isHiddenWebBridge()) {
                    Button(
                        onClick = {
                            val conn = AiConnection(
                                id = "conn_${UUID.randomUUID()}",
                                name = customName.trim().ifEmpty { detected.suggestedName },
                                kind = detected.kind,
                                apiKey = detected.apiKey,
                                model = defaultModelFor(AiConnection(id = "", name = "", kind = detected.kind, endpointUrl = detected.endpointUrl)),
                                endpointUrl = detected.endpointUrl,
                                enabled = true
                            )
                            onAdd(conn, true)
                        }
                    ) {
                        Text("추가 후 로그인")
                    }
                } else {
                    Button(
                        enabled = canSave,
                        onClick = {
                            detected?.let { d ->
                                val conn = AiConnection(
                                    id = "conn_${UUID.randomUUID()}",
                                    name = customName.trim().ifEmpty { d.suggestedName },
                                    kind = d.kind,
                                    apiKey = d.apiKey,
                                    model = defaultModelFor(AiConnection(id = "", name = "", kind = d.kind, endpointUrl = d.endpointUrl)),
                                    endpointUrl = d.endpointUrl,
                                    enabled = true
                                )
                                onAdd(conn, false)
                            }
                        }
                    ) {
                        Text("추가")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        }
    )
}

@Composable
private fun ConnectionEditorDialog(
    initial: AiConnection,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (AiConnection) -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var accountName by remember { mutableStateOf(initial.accountName) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var endpointUrl by remember { mutableStateOf(initial.endpointUrl) }
    var remoteMode by remember { mutableStateOf(initial.remoteMode) }
    var permissionMode by remember { mutableStateOf(initial.permissionMode.ifBlank { "acceptEdits" }) }
    var showKey by remember { mutableStateOf(false) }

    val isApiKind = initial.kind == ConnectionKind.CLAUDE_API ||
        initial.kind == ConnectionKind.OPENAI_API ||
        initial.kind == ConnectionKind.GEMINI_API
    val isRemoteKind = initial.kind == ConnectionKind.REMOTE_CONTROL
    val isWebBridge = initial.kind.isHiddenWebBridge()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "${initial.kind.displayLabel()} 추가" else "${initial.name} 편집") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("표시 이름") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = accountName,
                    onValueChange = { accountName = it },
                    label = { Text("계정명 (선택 · 계정이 여러 개일 때 구분)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isWebBridge) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(if (isApiKind) "API Key" else "인증 토큰 (선택)") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "키 보기"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (isApiKind) {
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("모델명") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val presets = availableModelsFor(initial.copy(endpointUrl = endpointUrl))
                    if (presets.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            presets.take(3).forEach { m ->
                                FilterChip(
                                    selected = model == m,
                                    onClick = { model = m },
                                    label = { Text(m, fontSize = 10.sp) }
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = { endpointUrl = it },
                    label = { Text(if (isApiKind) "엔드포인트 URL (기본값 사용 가능)" else "서버 / 원격 URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isRemoteKind) {
                    Text(
                        "로컬 브릿지",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            name = "Antigravity"
                            endpointUrl = "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/agy"
                            model = "Gemini 4 Neon (Medium)"
                            remoteMode = RemoteMode.BRIDGE_API
                        }) { Text("Agy 로컬", fontSize = 11.sp) }
                        TextButton(onClick = {
                            name = "Claude Code"
                            endpointUrl = "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/claude"
                            model = "sonnet"
                            remoteMode = RemoteMode.BRIDGE_API
                        }) { Text("Claude 로컬", fontSize = 11.sp) }
                        TextButton(onClick = {
                            name = "OpenCode"
                            endpointUrl = "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/opencode"
                            model = ""
                            remoteMode = RemoteMode.BRIDGE_API
                        }) { Text("OpenCode", fontSize = 11.sp) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            RemoteMode.BRIDGE_API to "네이티브 브릿지",
                            RemoteMode.WEB_EMBED to "웹 원격"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = remoteMode == mode,
                                onClick = { remoteMode = mode },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                    Text(
                        "Claude Code 권한 모드",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("plan", "acceptEdits", "auto").forEach { mode ->
                            FilterChip(
                                selected = permissionMode == mode,
                                onClick = { permissionMode = mode },
                                label = { Text(mode, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim().ifEmpty { initial.kind.displayLabel() },
                            accountName = accountName.trim(),
                            apiKey = apiKey.trim(),
                            model = model.trim(),
                            endpointUrl = endpointUrl.trim().ifEmpty { defaultEndpointFor(initial.kind) },
                            remoteMode = remoteMode,
                            permissionMode = permissionMode
                        )
                    )
                }
            ) {
                Text("저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        }
    )
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingsStatusBadge(text: String, ok: Boolean) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (ok) Color(0xFF22C55E).copy(alpha = 0.16f) else MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (ok) Color(0xFF22C55E) else MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
