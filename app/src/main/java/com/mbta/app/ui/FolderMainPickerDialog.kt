package com.mbta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.ui.common.ModelDropdownMenu
import com.mbta.app.ui.common.rememberDynamicModels

@Composable
private fun AiModelPickerBody(
    sessionId: String,
    connections: List<AiConnection>,
    selectedConn: AiConnection?,
    selectedModel: String?,
    onSelectConn: (AiConnection) -> Unit,
    onSelectModel: (String) -> Unit,
    maxListHeightDp: Int = 280
) {
    var menuOpen by remember(selectedConn?.id, sessionId) { mutableStateOf(false) }
    val dyn = selectedConn?.let { rememberDynamicModels(it, sessionId, menuOpen) }
    val models = selectedConn?.let { c -> dyn?.models.orEmpty().ifEmpty { availableModelsFor(c) } }.orEmpty()
    val needsModel = selectedConn != null && (models.isNotEmpty() || selectedConn.usesHiddenWebBridge())
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // AI 목록만 스크롤. 모델 버튼은 목록 밖에 두어 항상 보임
        Column(
            modifier = Modifier.heightIn(max = maxListHeightDp.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            connections.forEach { c ->
                FilterChip(
                    selected = c.id == selectedConn?.id,
                    onClick = { onSelectConn(c) },
                    label = { Text(c.labelIn(connections), fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (selectedConn != null && needsModel) {
            Box {
                OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    val label = when (selectedModel) {
                        null -> "모델 선택 (필수)"
                        "" -> "웹 기본"
                        else -> selectedModel
                    }
                    Text("$label ▾", fontSize = 12.sp)
                }
                ModelDropdownMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    connection = selectedConn,
                    sessionId = sessionId,
                    models = models,
                    activeModel = selectedModel.orEmpty(),
                    loading = dyn?.loading == true,
                    stale = dyn?.stale == true,
                    onSelectModel = onSelectModel
                )
            }
        }
    }
}

private fun isPickerSelectionReady(conn: AiConnection?, model: String?): Boolean {
    if (conn == null) return false
    val needsModel = availableModelsFor(conn).isNotEmpty() || conn.usesHiddenWebBridge()
    return !needsModel || model != null
}

private fun pickerSummaryLabel(conn: AiConnection?, model: String?, connections: List<AiConnection>): String {
    if (conn == null) return "미선택"
    val ai = conn.labelIn(connections)
    val m = when (model) {
        null -> "모델 미선택"
        "" -> "웹 기본"
        else -> model
    }
    return "$ai · $m"
}

/**
 * 폴더 메인창의 AI 와 모델을 고름. 메인은 미리 골라 두지 않음.
 * 새 서브를 고를 때는 [initialConn]·[initialModel](메인 것)이 미리 골라져 있고, [extraLabel] 버튼(예: 모두 기본값)을 더 둘 수 있음
 */
@Composable
internal fun FolderMainPickerDialog(
    folderLabel: String,
    sessionId: String,
    connections: List<AiConnection>,
    onConfirm: (AiConnection, String) -> Unit,
    onDismiss: () -> Unit,
    title: String = "$folderLabel 메인창 AI 선택",
    initialConn: AiConnection? = null,
    initialModel: String? = null,
    confirmLabel: String = "시작",
    dismissLabel: String = "취소",
    extraLabel: String? = null,
    onExtra: () -> Unit = {}
) {
    var picked by remember { mutableStateOf(initialConn) }
    var model by remember { mutableStateOf(initialModel) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 15.sp) },
        text = {
            AiModelPickerBody(
                sessionId = sessionId,
                connections = connections,
                selectedConn = picked,
                selectedModel = model,
                onSelectConn = { picked = it; model = null },
                onSelectModel = { model = it }
            )
        },
        confirmButton = {
            TextButton(
                enabled = isPickerSelectionReady(picked, model),
                onClick = { picked?.let { onConfirm(it, model ?: initialModelFor(it)) } }
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            Row {
                if (extraLabel != null) TextButton(onClick = onExtra) { Text(extraLabel) }
                TextButton(onClick = onDismiss) { Text(dismissLabel) }
            }
        }
    )
}

/**
 * [폴더 메인창 ▼] 통합 다이얼로그: '메인 AI·모델'과 '서브 AI·모델'을 함께 설정한다.
 * 서브를 따로 고르지 않으면 메인 선택을 자동으로 따르며, 확인 시 유휴 서브 세션에 일괄 반영한다.
 */
@Composable
internal fun FolderMainAndSubPickerDialog(
    folderLabel: String,
    sessionId: String,
    connections: List<AiConnection>,
    initialMainConn: AiConnection? = null,
    initialMainModel: String? = null,
    initialSubConn: AiConnection? = null,
    initialSubModel: String? = null,
    idleSubCount: Int = 0,
    busySubCount: Int = 0,
    onConfirm: (mainConn: AiConnection, mainModel: String, subConn: AiConnection, subModel: String) -> Unit,
    onDismiss: () -> Unit
) {
    var activeTab by remember { mutableStateOf(0) }
    var mainConn by remember { mutableStateOf(initialMainConn) }
    var mainModel by remember { mutableStateOf(initialMainModel) }
    var subCustomized by remember { mutableStateOf(initialSubConn != null) }
    var subConn by remember { mutableStateOf(initialSubConn ?: initialMainConn) }
    var subModel by remember { mutableStateOf(if (initialSubConn != null) initialSubModel else initialMainModel) }

    val mainReady = isPickerSelectionReady(mainConn, mainModel)
    val subReady = isPickerSelectionReady(subConn, subModel)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$folderLabel 메인·서브 AI", fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        label = { Text("메인 AI·모델", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        label = { Text("서브 AI·모델", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "메인: ${pickerSummaryLabel(mainConn, mainModel, connections)}\n서브: ${pickerSummaryLabel(subConn, subModel, connections)}",
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (idleSubCount > 0 || busySubCount > 0) {
                    val note = buildString {
                        append("서브 변경 시 유휴 ${idleSubCount}개 일괄 반영")
                        if (busySubCount > 0) append(" (실행 중 ${busySubCount}개 제외)")
                    }
                    Text(note, fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (activeTab == 0) {
                    AiModelPickerBody(
                        sessionId = sessionId,
                        connections = connections,
                        selectedConn = mainConn,
                        selectedModel = mainModel,
                        onSelectConn = { c ->
                            mainConn = c
                            mainModel = null
                            if (!subCustomized) {
                                subConn = c
                                subModel = null
                            }
                        },
                        onSelectModel = { m ->
                            mainModel = m
                            if (!subCustomized) subModel = m
                        },
                        maxListHeightDp = 220
                    )
                } else {
                    AiModelPickerBody(
                        sessionId = "${sessionId}_sub",
                        connections = connections,
                        selectedConn = subConn,
                        selectedModel = subModel,
                        onSelectConn = { c ->
                            subCustomized = true
                            subConn = c
                            subModel = null
                        },
                        onSelectModel = { m ->
                            subCustomized = true
                            subModel = m
                        },
                        maxListHeightDp = 220
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = mainReady && subReady,
                onClick = {
                    val mc = mainConn ?: return@TextButton
                    val sc = subConn ?: mc
                    val mm = mainModel ?: initialModelFor(mc)
                    val sm = subModel ?: initialModelFor(sc)
                    onConfirm(mc, mm, sc, sm)
                }
            ) { Text(if (initialMainConn == null) "시작" else "적용") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        }
    )
}

/** 새 서브 하나의 AI·모델 선택 요청 (폴더 오케가 서브를 만들기 전에 기다림) */
internal class WorkerPickRequest(
    val specs: List<com.mbta.app.orch.NewWorkerSpec>,
    /** 서브마다 미리 골라 둘 연결·모델 (specs 와 같은 순서) */
    val defaults: List<Pair<AiConnection, String>>,
    val result: kotlinx.coroutines.CompletableDeferred<List<Pair<AiConnection, String>>>
)

/** 새 서브마다 하나씩 AI·모델을 고르는 창. 기본은 메인이 지정한 AI(없으면 폴더 기본), 첫 창의 '모두 기본값'으로 남은 서브를 모두 기본으로 */
@Composable
internal fun WorkerModelPickerDialogs(request: WorkerPickRequest, connections: List<AiConnection>) {
    var index by remember(request) { mutableStateOf(0) }
    val picks = remember(request) { mutableListOf<Pair<AiConnection, String>>() }
    fun next(pick: Pair<AiConnection, String>) {
        picks += pick
        if (picks.size >= request.specs.size) request.result.complete(picks.toList()) else index = picks.size
    }
    val spec = request.specs.getOrNull(index) ?: return
    val defaultPick = request.defaults[index]
    androidx.compose.runtime.key(request, index) {
        FolderMainPickerDialog(
            folderLabel = spec.title,
            sessionId = "new_worker_${spec.key}",
            connections = connections,
            title = "새 서브 ${index + 1}/${request.specs.size}: ${spec.title.ifBlank { spec.role }}" + if (spec.role.isNotBlank() && spec.title.isNotBlank()) " · ${spec.role}" else "",
            initialConn = connections.find { it.id == defaultPick.first.id } ?: defaultPick.first,
            initialModel = defaultPick.second,
            confirmLabel = "만들기",
            dismissLabel = "기본값",
            extraLabel = if (index == 0 && request.specs.size > 1) "모두 기본값" else null,
            onExtra = { while (picks.size < request.specs.size) picks += request.defaults[picks.size]; request.result.complete(picks.toList()) },
            onConfirm = { c, m -> next(c to m) },
            // 바깥을 누르거나 '기본값': 이 서브의 기본 AI·모델
            onDismiss = { next(defaultPick) }
        )
    }
}
