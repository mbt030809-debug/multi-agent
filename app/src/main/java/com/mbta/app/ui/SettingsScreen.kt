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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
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
import com.mbta.app.network.WorkspaceClient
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
import androidx.compose.ui.text.input.KeyboardType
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
import com.mbta.app.model.bridgeKind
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
import kotlin.math.roundToInt
import com.mbta.app.model.TextSpacing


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
    tokenUsageMap: Map<String, com.mbta.app.model.AgentTokenUsage> = emptyMap(),
    onOpenTokenDashboard: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onRunTerminalCommand: (String) -> Unit = {},
    onOpenWiki: () -> Unit = {},
    orchV2StatusSummary: String? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var editingConnection by remember { mutableStateOf<AiConnection?>(null) }
    var expandedConnId by remember { mutableStateOf<String?>(null) }
    var addingKind by remember { mutableStateOf<ConnectionKind?>(null) }
    var showSmartAdd by remember { mutableStateOf(false) }
    var localSkills by remember { mutableStateOf<List<WorkspaceClient.LocalSkill>>(emptyList()) }
    var localSkillsLoading by remember { mutableStateOf(false) }
    var localSkillsOffline by remember { mutableStateOf(false) }
    var editingLocalSkill by remember { mutableStateOf<WorkspaceClient.LocalSkill?>(null) }
    var deletingLocalSkill by remember { mutableStateOf<WorkspaceClient.LocalSkill?>(null) }
    var showAddSkill by remember { mutableStateOf(false) }
    var showSchedulerDialog by remember { mutableStateOf(false) }
    var showHooksDialog by remember { mutableStateOf(false) }
    var showSessionDebugDialog by remember { mutableStateOf(false) }
    var scheduledTaskSummary by remember { mutableStateOf("") }
    var hooksSummary by remember { mutableStateOf("") }
    val skillsScope = rememberCoroutineScope()
    fun reloadQuickToolCounts() {
        val tasks = com.mbta.app.data.ScheduleStore.load(context)
        scheduledTaskSummary = if (tasks.isEmpty()) "없음" else "활성 ${tasks.count { it.enabled }}/${tasks.size}"
        skillsScope.launch {
            val hooks = WorkspaceClient.fetchLocalHooks()
            hooksSummary = if (hooks.isEmpty()) "없음" else "활성 ${hooks.count { it.enabled }}/${hooks.size}"
        }
    }
    fun reloadLocalSkills() {
        skillsScope.launch {
            localSkillsLoading = true
            val fetched = WorkspaceClient.fetchGlobalSkills()
            if (fetched != null) {
                localSkillsOffline = false
                // 기존 앱 전용 커스텀 스킬이 남아 있으면 통합 로컬 스킬(SKILL.md)로 자동 이관
                if (customSkills.isNotEmpty()) {
                    var migratedAny = false
                    customSkills.forEach { cs ->
                        val slug = cs.command.removePrefix("/").trim()
                        if (slug.isNotBlank() && WorkspaceClient.saveGlobalSkill(slug, cs.description.ifBlank { cs.title }, cs.promptTemplate)) {
                            onDeleteSkill(cs.id)
                            migratedAny = true
                        }
                    }
                    localSkills = if (migratedAny) WorkspaceClient.fetchGlobalSkills() ?: fetched else fetched
                } else {
                    localSkills = fetched
                }
            } else {
                localSkillsOffline = true
            }
            localSkillsLoading = false
        }
    }
    LaunchedEffect(Unit) {
        reloadLocalSkills()
        reloadQuickToolCounts()
    }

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
        var showQuickTools by remember { mutableStateOf(true) }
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
            // 1. 최상단: 자주 쓰는 도구 (위키 · AI 사용량 · 55분 자동 컴팩트 · 스케줄러 · 훅)
            item {
                val wikiIngestScope = rememberCoroutineScope()
                var wikiIngestBusy by remember { mutableStateOf(false) }
                var wikiIngestStatus by remember { mutableStateOf<String?>(null) }
                var wikiAutoSaveOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isWikiAutoSaveEnabled(context)) }
                var wikiIngestModel by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getWikiIngestModel(context)) }
                val wikiDocPicker = androidx.activity.compose.rememberLauncherForActivityResult(
                    contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri == null || wikiIngestBusy) return@rememberLauncherForActivityResult
                    wikiIngestBusy = true
                    wikiIngestStatus = "Claude 가 문서를 읽고 위키에 저장 중..."
                    wikiIngestScope.launch {
                        val (ok, msg) = try {
                            val name = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                context.contentResolver.query(
                                    uri,
                                    arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                                    null, null, null
                                )?.use { c ->
                                    if (c.moveToFirst()) c.getString(0) else null
                                }
                            } ?: "document.txt"
                            val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            }
                            when {
                                bytes == null || bytes.isEmpty() -> false to "파일을 읽지 못했습니다"
                                bytes.size > 25 * 1024 * 1024 -> false to "25MB 이하 문서만 업로드할 수 있습니다"
                                else -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.mbta.app.terminal.WikiIngest.ingest(name, bytes, wikiIngestModel)
                                }
                            }
                        } catch (e: Exception) {
                            false to "문서 읽기 오류: ${e.message ?: "알 수 없음"}"
                        }
                        wikiIngestBusy = false
                        wikiIngestStatus = msg
                        android.widget.Toast.makeText(
                            context,
                            msg,
                            if (ok) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                var idleCompactOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isIdleCompactEnabled(context)) }
                var idleCompactMinK by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getIdleCompactMinTokensK(context)) }
                var idleCompactMinKText by remember { mutableStateOf(idleCompactMinK.toString()) }
                var cliAutoUpdateOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isCliAutoUpdateEnabled(context)) }
                var cliAutoUpdateStatus by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getCliAutoUpdateStatus(context)) }
                var autoSkillOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isAutoSkillEnabled(context)) }

                SettingsSectionCard(
                    title = "자주 쓰는 도구",
                    expanded = showQuickTools,
                    onToggle = { showQuickTools = !showQuickTools }
                ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("위키", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = { wikiDocPicker.launch(arrayOf("*/*")) },
                                        enabled = !wikiIngestBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text(if (wikiIngestBusy) "저장 중..." else "문서 저장", fontSize = 11.sp)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenWiki,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("열기", fontSize = 11.sp)
                                    }
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("문서 저장 모델", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                listOf("" to "기본", "haiku" to "Haiku", "sonnet" to "Sonnet", "opus" to "Opus").forEach { (id, label) ->
                                    FilterChip(
                                        selected = wikiIngestModel == id,
                                        onClick = {
                                            wikiIngestModel = id
                                            com.mbta.app.data.AppPrefs.setWikiIngestModel(context, id)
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
                                Text("웹 답 자동 저장", fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = wikiAutoSaveOn,
                                    onCheckedChange = { enabled ->
                                        wikiAutoSaveOn = enabled
                                        com.mbta.app.data.AppPrefs.setWikiAutoSaveEnabled(context, enabled)
                                    }
                                )
                            }
                            wikiIngestStatus?.let { st ->
                                Text(st, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("AI 사용량", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                OutlinedButton(
                                    onClick = onOpenTokenDashboard,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text("상세", fontSize = 11.sp)
                                }
                            }
                            val aiConns = connections.filter { it.enabled && it.kind != ConnectionKind.TERMUX_CLI }
                            if (aiConns.isEmpty()) {
                                Text(
                                    text = "연결된 AI가 없습니다.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                val nowMs = System.currentTimeMillis()
                                aiConns.forEach { conn ->
                                    val u = tokenUsageMap[conn.id]
                                    val reset5h = u?.quotaResetFiveHourMs ?: 0L
                                    val resetWeek = u?.quotaResetWeekMs ?: 0L
                                    val rem5h: Int? = u?.quotaPercent?.let { p ->
                                        if (reset5h > 0L && nowMs >= reset5h) 100 else p.coerceIn(0, 100)
                                    }
                                    val used5h: Int? = rem5h?.let { (100 - it).coerceIn(0, 100) }
                                    val remWeek: Int? = u?.quotaLabel?.let { lbl ->
                                        Regex("주간\\s*(\\d{1,3})%").find(lbl)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100)
                                    }?.let { p ->
                                        if (resetWeek > 0L && nowMs >= resetWeek) 100 else p
                                    }
                                    val usedWeek: Int? = remWeek?.let { (100 - it).coerceIn(0, 100) }

                                    val color5h = when {
                                        used5h != null && used5h >= 85 -> MaterialTheme.colorScheme.error
                                        used5h != null && used5h >= 65 -> com.mbta.app.ui.common.AppStatusColors.Warning
                                        else -> MaterialTheme.colorScheme.primary
                                    }
                                    val colorWeek = when {
                                        usedWeek != null && usedWeek >= 85 -> MaterialTheme.colorScheme.error
                                        usedWeek != null && usedWeek >= 65 -> com.mbta.app.ui.common.AppStatusColors.Warning
                                        else -> MaterialTheme.colorScheme.secondary
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = conn.labelIn(connections),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(104.dp)
                                        )
                                        Text("5h", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        androidx.compose.material3.LinearProgressIndicator(
                                            progress = { (used5h ?: 0) / 100f },
                                            color = color5h,
                                            trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(5.dp)
                                        )
                                        Text(
                                            text = used5h?.let { "${it}%" } ?: "-",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (used5h != null) color5h else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.width(28.dp)
                                        )
                                        Text("w", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        androidx.compose.material3.LinearProgressIndicator(
                                            progress = { (usedWeek ?: 0) / 100f },
                                            color = colorWeek,
                                            trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(5.dp)
                                        )
                                        Text(
                                            text = usedWeek?.let { "${it}%" } ?: "-",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (usedWeek != null) colorWeek else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.width(28.dp)
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("55분 자동 컴팩트", fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (idleCompactOn) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            androidx.compose.foundation.text.BasicTextField(
                                                value = idleCompactMinKText,
                                                onValueChange = { next ->
                                                    if (next.length <= 4 && next.all { it.isDigit() }) {
                                                        idleCompactMinKText = next
                                                        val parsed = next.toIntOrNull()?.coerceIn(0, 1000)
                                                        if (parsed != null) {
                                                            idleCompactMinK = parsed
                                                            com.mbta.app.data.AppPrefs.setIdleCompactMinTokensK(context, parsed)
                                                        }
                                                    }
                                                },
                                                singleLine = true,
                                                textStyle = androidx.compose.ui.text.TextStyle(
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.End
                                                ),
                                                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                modifier = Modifier.width(34.dp)
                                            )
                                            Text("K", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                Switch(
                                    checked = idleCompactOn,
                                    onCheckedChange = { enabled ->
                                        idleCompactOn = enabled
                                        com.mbta.app.data.AppPrefs.setIdleCompactMinutes(context, 55)
                                        com.mbta.app.data.AppPrefs.setIdleCompactEnabled(context, enabled)
                                        if (!enabled) com.mbta.app.service.IdleCompactScheduler.cancel(context)
                                    }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("CLI 자동 업데이트", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text(
                                    text = cliAutoUpdateStatus.ifBlank { "Claude · Antigravity (24시간마다 자동 확인)" },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = cliAutoUpdateOn,
                                onCheckedChange = { enabled ->
                                    cliAutoUpdateOn = enabled
                                    com.mbta.app.data.AppPrefs.setCliAutoUpdateEnabled(context, enabled)
                                    if (enabled) {
                                        bridgeScope.launch {
                                            val summary = com.mbta.app.terminal.CliAutoUpdater.runIfDue(context)
                                            if (summary != null) {
                                                cliAutoUpdateStatus = summary.message
                                                if (summary.updatedAny) {
                                                    android.widget.Toast.makeText(context, summary.message, android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("자동 스킬", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text(
                                    text = if (autoSkillOn) "매주 월 09:00 핫한 스킬·삭제 점검 활성" else "Claude · Antigravity 주간 스킬 점검 (꺼짐)",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = autoSkillOn,
                                onCheckedChange = { enabled ->
                                    autoSkillOn = enabled
                                    com.mbta.app.data.AppPrefs.setAutoSkillEnabled(context, enabled)
                                    com.mbta.app.service.TaskScheduler.setAutoSkillWeeklyEnabled(context, enabled)
                                }
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("스케줄러", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                if (scheduledTaskSummary.isNotBlank()) {
                                    Text(
                                        scheduledTaskSummary,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { showSchedulerDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("열기", fontSize = 11.sp)
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("훅", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                if (hooksSummary.isNotBlank()) {
                                    Text(
                                        hooksSummary,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { showHooksDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("열기", fontSize = 11.sp)
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("세션 진단", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text(
                                    "무-adb 보고 · mbta-ctl",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = { showSessionDebugDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("열기", fontSize = 11.sp)
                            }
                        }
                }
            }

            // 2. AI 연결 관리 (단일 접이식 카드 — 추가 버튼 + 브랜드별 연결 통합)
            item {
                SettingsSectionCard(
                    title = "AI 연결",
                    subtitle = "${connections.size}개",
                    expanded = showConnections,
                    onToggle = { showConnections = !showConnections }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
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
                    androidx.compose.animation.AnimatedVisibility(visible = showManualAdd || connections.isEmpty()) {
                        val groups = listOf(
                            "웹" to listOf(ConnectionKind.CLAUDE_WEB, ConnectionKind.CHATGPT_WEB, ConnectionKind.GEMINI_WEB),
                            "로컬 CLI" to listOf(ConnectionKind.TERMUX_CLI),
                            "API" to listOf(ConnectionKind.CLAUDE_API, ConnectionKind.OPENAI_API, ConnectionKind.GEMINI_API)
                        )
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                            modifier = Modifier.fillMaxWidth()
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
                                        if (groupName == "로컬 CLI") {
                                            listOf(
                                                Triple("Claude Code", "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/claude", "sonnet"),
                                                Triple("Antigravity", "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/agy", "gemini-4-neon-medium"),
                                                Triple("OpenCode", "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/opencode", "")
                                            ).forEach { (cliName, cliUrl, cliModel) ->
                                                OutlinedButton(
                                                    onClick = {
                                                        editingConnection = AiConnection(
                                                            id = "conn_${UUID.randomUUID()}",
                                                            name = cliName,
                                                            kind = ConnectionKind.REMOTE_CONTROL,
                                                            endpointUrl = cliUrl,
                                                            model = cliModel,
                                                            remoteMode = RemoteMode.BRIDGE_API,
                                                            enabled = true
                                                        )
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(32.dp)
                                                ) {
                                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                                    Spacer(modifier = Modifier.size(3.dp))
                                                    Text(cliName, fontSize = 11.sp, maxLines = 1)
                                                }
                                            }
                                        }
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
                                    }
                                }
                            }
                        }
                    }
                    }

                    if (connections.isEmpty()) {
                        Text(
                            text = "위 버튼으로 AI 연결을 추가해 주세요",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    } else {
                        connections.groupedByBrand().forEach { (brand, conns) ->
                            val activeConn = conns.find { it.id == expandedConnId }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                                border = BorderStroke(
                                    1.dp,
                                    if (activeConn != null) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "$brand · ${conns.size}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    conns.forEach { conn ->
                                        val isSelected = conn.id == expandedConnId
                                        val chipText = conn.labelIn(connections)
                                        val needsLogin = conn.kind.isHiddenWebBridge() && loginStatusMap[conn.id] != true
                                        val needsCliInstall = conn.kind == ConnectionKind.REMOTE_CONTROL &&
                                            !com.mbta.app.terminal.DirectCliClient.isCliInstalled(conn.bridgeKind())
                                        val dotColor = when {
                                            !conn.enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                            needsLogin || needsCliInstall -> MaterialTheme.colorScheme.error
                                            else -> com.mbta.app.ui.common.AppStatusColors.Success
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
                                                ProviderMarkIcon(connection = conn, size = 14.dp)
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
                                                } else if (conn.kind == ConnectionKind.REMOTE_CONTROL) {
                                                    val cliKind = conn.bridgeKind()
                                                    val cliInstalled = com.mbta.app.terminal.DirectCliClient.isCliInstalled(cliKind)
                                                    if (cliInstalled) {
                                                        TextButton(onClick = {
                                                            onRunTerminalCommand(
                                                                com.mbta.app.terminal.DirectCliClient.updateCommandFor(cliKind)
                                                            )
                                                        }) {
                                                            Text(
                                                                text = "● 최신 업데이트",
                                                                fontSize = 11.sp,
                                                                maxLines = 1,
                                                                color = MaterialTheme.colorScheme.primary
                                                            )
                                                        }
                                                        TextButton(onClick = {
                                                            onRunTerminalCommand(
                                                                com.mbta.app.terminal.DirectCliClient.installCommandFor(cliKind)
                                                            )
                                                        }) {
                                                            Text(
                                                                text = "재설치",
                                                                fontSize = 11.sp,
                                                                maxLines = 1,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        }
                                                    } else {
                                                        TextButton(onClick = {
                                                            onRunTerminalCommand(
                                                                com.mbta.app.terminal.DirectCliClient.installCommandFor(cliKind)
                                                            )
                                                        }) {
                                                            Text(
                                                                text = "○ CLI 설치",
                                                                fontSize = 11.sp,
                                                                maxLines = 1,
                                                                color = MaterialTheme.colorScheme.error
                                                            )
                                                        }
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
            }

            // 3. AI 규칙 · 스킬 (기본 접힘)
            item {
                var showRulesAndSkills by remember { mutableStateOf(false) }
                var globalRulesOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isGlobalRulesEnabled(context)) }
                var showGlobalRulesDialog by remember { mutableStateOf(false) }
                var globalRulesDraft by remember { mutableStateOf("") }
                var globalRulesLoading by remember { mutableStateOf(false) }
                var globalRulesSaving by remember { mutableStateOf(false) }
                var globalRulesStatus by remember { mutableStateOf("") }

                SettingsSectionCard(
                    title = "AI 규칙 · 스킬",
                    subtitle = "전역 지침 ${if (globalRulesOn) "켜짐" else "꺼짐"} · 스킬 ${localSkills.size}개",
                    expanded = showRulesAndSkills,
                    onToggle = { showRulesAndSkills = !showRulesAndSkills }
                ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("전역 지침", fontWeight = FontWeight.Medium, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                showGlobalRulesDialog = true
                                                globalRulesLoading = true
                                                globalRulesStatus = ""
                                                bridgeScope.launch {
                                                    val fresh = WorkspaceClient.fetchGlobalRules()
                                                    if (fresh != null) {
                                                        com.mbta.app.data.AppPrefs.setCachedGlobalRules(context, fresh)
                                                        globalRulesDraft = fresh
                                                        globalRulesStatus = "로컬 파일 최신본 불러옴 (${fresh.length}자)"
                                                    } else {
                                                        globalRulesDraft = com.mbta.app.data.AppPrefs.getCachedGlobalRules(context)
                                                        globalRulesStatus = "로컬 파일 미확인 — 앱 캐시 표시 중"
                                                    }
                                                    globalRulesLoading = false
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(28.dp)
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

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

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
                                            fontSize = 12.5.sp
                                        )
                                        if (localSkillsOffline) {
                                            Text(
                                                "터미널 초기화 필요",
                                                fontSize = 10.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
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
                                            modifier = Modifier.height(28.dp)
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
                                                text = if (localSkillsOffline) "내장 터미널 초기화 후 스킬 목록을 볼 수 있습니다." else "등록된 스킬이 없습니다.",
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
                                        val ok = WorkspaceClient.saveGlobalRules(globalRulesDraft)
                                        globalRulesSaving = false
                                        android.widget.Toast.makeText(
                                            context,
                                            if (ok) "전역 지침 저장됨 (CLAUDE.md · GEMINI.md 동기화)" else "앱 캐시에만 저장됨",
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

            // 4. 화면 · 대화 표시 (기본 접힘: 테마 · 세션 정렬 · 줄 간격 · 자간 · A2UI · RAW 보기)
            item {
                var showDisplaySettings by remember { mutableStateOf(false) }
                var autoTrustOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isAutoTrustFolderEnabled(context)) }
                var a2uiRenderOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isA2UiRenderEnabled(context)) }
                var a2uiAutoPromptOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isA2UiAutoPromptEnabled(context)) }
                var a2uiDensity by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getA2UiDensity(context)) }
                var rawViewOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isRawViewEnabled(context)) }
                var chatSpacing by remember { mutableStateOf(com.mbta.app.data.AppPrefs.getChatSpacing(context)) }
                fun changeSpacing(next: TextSpacing) {
                    if (next == chatSpacing) return
                    chatSpacing = next
                    com.mbta.app.data.AppPrefs.setChatSpacing(context, next)
                }
                val themeLabel = when (themeMode) {
                    AppThemeMode.DARK -> "다크"
                    AppThemeMode.LIGHT -> "라이트"
                    AppThemeMode.SYSTEM -> "시스템"
                }
                val sortLabel = when (sessionSortMode) {
                    com.mbta.app.model.SessionSortMode.RECENT -> "시간순"
                    com.mbta.app.model.SessionSortMode.NAME -> "이름순"
                    com.mbta.app.model.SessionSortMode.MANUAL -> "유저 자유"
                }

                SettingsSectionCard(
                    title = "화면 · 대화 표시",
                    subtitle = "$themeLabel · $sortLabel",
                    expanded = showDisplaySettings,
                    onToggle = { showDisplaySettings = !showDisplaySettings }
                ) {

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("앱 테마", fontWeight = FontWeight.Medium, fontSize = 12.5.sp)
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

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("세션 정렬", fontWeight = FontWeight.Medium, fontSize = 12.5.sp)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf(
                                            com.mbta.app.model.SessionSortMode.RECENT to "최근순",
                                            com.mbta.app.model.SessionSortMode.NAME to "이름순",
                                            com.mbta.app.model.SessionSortMode.MANUAL to "유저 자유"
                                        ).forEach { (mode, label) ->
                                            FilterChip(
                                                selected = sessionSortMode == mode,
                                                onClick = { onSessionSortModeChanged(mode) },
                                                label = { Text(label, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

                                SpacingSlider(
                                    label = "줄 간격", valueText = "${chatSpacing.linePercent}%", value = chatSpacing.linePercent,
                                    min = TextSpacing.LINE_MIN, max = TextSpacing.LINE_MAX, step = TextSpacing.LINE_STEP
                                ) { changeSpacing(chatSpacing.copy(linePercent = it)) }
                                SpacingSlider(
                                    label = "자간", valueText = chatSpacing.letterLabel, value = chatSpacing.letterStep,
                                    min = -TextSpacing.LETTER_MAX, max = TextSpacing.LETTER_MAX, step = 1
                                ) { changeSpacing(chatSpacing.copy(letterStep = it)) }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("폴더 신뢰 자동 허용", fontWeight = FontWeight.Medium, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = autoTrustOn,
                                        onCheckedChange = { enabled ->
                                            autoTrustOn = enabled
                                            com.mbta.app.data.AppPrefs.setAutoTrustFolderEnabled(context, enabled)
                                        }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("A2UI 렌더링", fontWeight = FontWeight.Medium, fontSize = 12.sp, modifier = Modifier.weight(1f))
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
                                    Text("A2UI 자동 안내", fontWeight = FontWeight.Medium, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = a2uiAutoPromptOn,
                                        onCheckedChange = { enabled ->
                                            a2uiAutoPromptOn = enabled
                                            com.mbta.app.data.AppPrefs.setA2UiAutoPromptEnabled(context, enabled)
                                        }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("A2UI 여백", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf(
                                            com.mbta.app.model.A2UiDensity.COMPACT to "좁게",
                                            com.mbta.app.model.A2UiDensity.NORMAL to "보통",
                                            com.mbta.app.model.A2UiDensity.RELAXED to "넓게"
                                        ).forEach { (density, label) ->
                                            FilterChip(
                                                selected = a2uiDensity == density,
                                                onClick = {
                                                    a2uiDensity = density
                                                    com.mbta.app.data.AppPrefs.setA2UiDensity(context, density)
                                                },
                                                label = { Text(label, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("대화 원문(RAW) 보기", fontWeight = FontWeight.Medium, fontSize = 12.sp, modifier = Modifier.weight(1f))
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

            // 5. 시스템 · 고급 (기본 접힘: 기기 권한 3종 · 개발자 진단 · 오케 v2 · 버전/업데이트)
            item {
                val pm = remember(context) { context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager }
                var isIgnoringBatteryOpt by remember {
                    mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
                }
                var a11yEnabled by remember { mutableStateOf(com.mbta.app.service.MbtAAccessibilityService.isRunning()) }
                var adbWifiEnabled by remember { mutableStateOf(com.mbta.app.util.SystemSettings.isAdbWifiEnabled(context)) }
                val okPermCount = listOf(isIgnoringBatteryOpt, a11yEnabled, adbWifiEnabled).count { it }
                var showSystemSettings by remember { mutableStateOf(false) }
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

                SettingsSectionCard(
                    title = "시스템 · 고급",
                    subtitle = "v${AppUpdater.getCurrentVersionName(context)}",
                    headerExtra = {
                        SettingsStatusBadge(
                            text = if (okPermCount == 3) "권한 3/3" else "권한 ${okPermCount}/3",
                            ok = okPermCount == 3
                        )
                    },
                    expanded = showSystemSettings,
                    onToggle = { showSystemSettings = !showSystemSettings }
                ) {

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

                                var debugDiagOn by remember { mutableStateOf(com.mbta.app.data.AppPrefs.isDebugDiagEnabled(context)) }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("개발자 · adb 진단", fontWeight = FontWeight.Medium, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = debugDiagOn,
                                        onCheckedChange = { enabled ->
                                            debugDiagOn = enabled
                                            com.mbta.app.data.AppPrefs.setDebugDiagEnabled(context, enabled)
                                        }
                                    )
                                }

                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("오케스트레이터 v2", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                    run {
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                        ) {
                                            Text(
                                                text = orchV2StatusSummary ?: "대기 중",
                                                fontSize = 10.5.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        var showWorkerModels by remember { mutableStateOf(false) }
                                        var workerPrefsTick by remember { mutableStateOf(0) }
                                        val enabledConns = remember(connections) { connections.filter { it.enabled } }
                                        val slotDefs = remember {
                                            listOf(
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER, "라우터", "메시지 분류 전용"),
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FAST, "Track A", "단건·소형 작업 기본"),
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_TRACK_FULL, "Track B", "병렬·계약 작업 기본"),
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL, "구현(impl)", "코드 작성·수정 워커"),
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_VERIFY, "검증(verify)", "테스트·디버깅 워커"),
                                                Triple(com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_RESEARCH, "리서치", "분석·조회 워커"),
                                            )
                                        }
                                        var activeSlotIdx by remember { mutableStateOf(0) }
                                        val customizedCount = remember(workerPrefsTick) {
                                            com.mbta.app.data.AppPrefs.ORCH_V2_ALL_SLOTS.count { slot ->
                                                com.mbta.app.data.AppPrefs.getOrchV2WorkerConnectionId(context, slot).isNotBlank() ||
                                                    com.mbta.app.data.AppPrefs.getOrchV2WorkerModel(context, slot).isNotBlank() ||
                                                    com.mbta.app.data.AppPrefs.getOrchV2WorkerEffort(context, slot).isNotBlank()
                                            }
                                        }
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { showWorkerModels = !showWorkerModels },
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("워커 모델 설정", fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                                    Text(
                                                        if (customizedCount == 0) "기본값" else "${customizedCount}개 지정",
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                Text(
                                                    if (showWorkerModels) "접기 ▲" else "설정 ▼",
                                                    fontSize = 10.5.sp,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                        }
                                        if (showWorkerModels) {
                                            val (slot, _, _) = slotDefs[activeSlotIdx.coerceIn(slotDefs.indices)]
                                            val curConnId = remember(slot, workerPrefsTick) {
                                                com.mbta.app.data.AppPrefs.getOrchV2WorkerConnectionId(context, slot)
                                            }
                                            val curConn = enabledConns.find { it.id == curConnId }
                                            val curModel = remember(slot, workerPrefsTick) {
                                                com.mbta.app.data.AppPrefs.getOrchV2WorkerModel(context, slot).ifBlank { null }
                                            }
                                            val curEffort = remember(slot, workerPrefsTick) {
                                                com.mbta.app.data.AppPrefs.getOrchV2WorkerEffort(context, slot)
                                            }
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 4.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .horizontalScroll(rememberScrollState()),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    slotDefs.forEachIndexed { idx, (_, lbl, _) ->
                                                        FilterChip(
                                                            selected = activeSlotIdx == idx,
                                                            onClick = { activeSlotIdx = idx },
                                                            label = { Text(lbl, fontSize = 10.5.sp, maxLines = 1) },
                                                        )
                                                    }
                                                }
                                                if (curConn != null) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            com.mbta.app.data.AppPrefs.setOrchV2WorkerConnectionId(context, slot, "")
                                                            com.mbta.app.data.AppPrefs.setOrchV2WorkerModel(context, slot, "")
                                                            com.mbta.app.data.AppPrefs.setOrchV2WorkerEffort(context, slot, "")
                                                            workerPrefsTick++
                                                        },
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) {
                                                        Text("기본값 사용", fontSize = 11.sp)
                                                    }
                                                }
                                                AiModelPickerBody(
                                                    sessionId = "settings_orch_$slot",
                                                    connections = enabledConns,
                                                    selectedConn = curConn,
                                                    selectedModel = curModel,
                                                    onSelectConn = { c ->
                                                        com.mbta.app.data.AppPrefs.setOrchV2WorkerConnectionId(context, slot, c.id)
                                                        com.mbta.app.data.AppPrefs.setOrchV2WorkerModel(context, slot, com.mbta.app.model.initialModelFor(c))
                                                        com.mbta.app.data.AppPrefs.setOrchV2WorkerEffort(context, slot, "")
                                                        workerPrefsTick++
                                                    },
                                                    onSelectModel = { m ->
                                                        com.mbta.app.data.AppPrefs.setOrchV2WorkerModel(context, slot, m)
                                                        workerPrefsTick++
                                                    },
                                                    selectedEffort = curEffort,
                                                    onSelectEffort = { ef ->
                                                        com.mbta.app.data.AppPrefs.setOrchV2WorkerEffort(context, slot, ef)
                                                        workerPrefsTick++
                                                    },
                                                    maxListHeightDp = 180
                                                )
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.End,
                                                ) {
                                                    TextButton(
                                                        onClick = {
                                                            com.mbta.app.data.AppPrefs.clearOrchV2WorkerOverrides(context)
                                                            workerPrefsTick++
                                                        }
                                                    ) {
                                                        Text("전체 기본값", fontSize = 11.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "v${AppUpdater.getCurrentVersionName(context)}",
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = onCopyDiagnostics,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("진단 로그", fontSize = 11.sp)
                                        }
                                        OutlinedButton(
                                            onClick = onCheckUpdate,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("업데이트 확인", fontSize = 11.sp)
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
                    val ok = WorkspaceClient.saveGlobalSkill(name, desc, body)
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "스킬 저장 완료 (모든 AI 동기화)" else "스킬 저장 실패",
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
                            val ok = WorkspaceClient.deleteGlobalSkill(name)
                            android.widget.Toast.makeText(
                                context,
                                if (ok) "'/$name' 삭제 완료 (~/.trash 이동)" else "삭제 실패",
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
    if (showSchedulerDialog) {
        SchedulerDialog(
            onChanged = { reloadQuickToolCounts() },
            onDismiss = {
                showSchedulerDialog = false
                reloadQuickToolCounts()
            }
        )
    }
    if (showHooksDialog) {
        HooksDialog(
            onChanged = { reloadQuickToolCounts() },
            onDismiss = {
                showHooksDialog = false
                reloadQuickToolCounts()
            }
        )
    }
    if (showSessionDebugDialog) {
        SessionDebugDialog(
            onOpenSessionAndClose = { sid ->
                showSessionDebugDialog = false
                AppProbe.handle?.openSession?.invoke(sid)
                onBack()
            },
            onDismiss = { showSessionDebugDialog = false }
        )
    }
}

@Composable
private fun LocalSkillEditorDialog(
    initial: WorkspaceClient.LocalSkill?,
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
                    label = { Text("계정명 (선택)") },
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
                        "로컬 CLI",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            name = "Antigravity"
                            endpointUrl = "${com.mbta.app.model.LOCAL_BRIDGE_BASE}/agy"
                            model = "gemini-4-neon-medium"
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
private fun SettingsSectionCard(
    title: String,
    subtitle: String? = null,
    expanded: Boolean,
    onToggle: () -> Unit,
    headerExtra: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (headerExtra != null) {
                            headerExtra()
                        }
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = if (expanded) "접기 ▴" else "열기 ▾",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            androidx.compose.animation.AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    content()
                }
            }
        }
    }
}

@Composable
private fun SettingsStatusBadge(text: String, ok: Boolean) {
    com.mbta.app.ui.common.StatusChip(
        text = text,
        fg = if (ok) com.mbta.app.ui.common.AppStatusColors.Success else MaterialTheme.colorScheme.error,
    )
}

/** 이름 · 막대 · 지금 값을 한 줄에. [step] 단위로만 움직임 */
@Composable
private fun SpacingSlider(label: String, valueText: String, value: Int, min: Int, max: Int, step: Int, onChange: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontWeight = FontWeight.Medium, fontSize = 12.5.sp, modifier = Modifier.width(52.dp))
        androidx.compose.material3.Slider(
            value = value.toFloat(),
            onValueChange = { onChange((it / step).roundToInt() * step) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = (max - min) / step - 1,
            modifier = Modifier.weight(1f)
        )
        Text(valueText, fontSize = 12.sp, modifier = Modifier.width(40.dp))
    }
}
