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
import com.mbta.app.ui.common.PaneHost
import com.mbta.app.orch.OrchEnv
import com.mbta.app.orch.OrchRunner
import com.mbta.app.orch.OrchWorktree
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewSessionDialog(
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
