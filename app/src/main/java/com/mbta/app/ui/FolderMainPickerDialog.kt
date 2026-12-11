package com.mbta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.ui.common.ModelDropdownMenu
import com.mbta.app.ui.common.rememberDynamicModels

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
    var menuOpen by remember { mutableStateOf(false) }
    val conn = picked
    val dyn = conn?.let { rememberDynamicModels(it, sessionId, menuOpen) }
    val models = conn?.let { c -> dyn?.models.orEmpty().ifEmpty { availableModelsFor(c) } }.orEmpty()
    // 웹 연결은 '웹 기본'을 고를 수 있어 목록이 비어도 메뉴를 보여줌
    val needsModel = conn != null && (models.isNotEmpty() || conn.usesHiddenWebBridge())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // AI 목록만 스크롤. 모델 버튼은 목록 밖에 두어 항상 보임
                Column(
                    modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    connections.forEach { c ->
                        FilterChip(
                            selected = c.id == conn?.id,
                            onClick = { picked = c; model = null },
                            label = { Text(c.labelIn(connections), fontSize = 12.sp) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (conn != null && needsModel) {
                    Box {
                        OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                            val label = when (model) {
                                null -> "모델 선택 (필수)"
                                "" -> "웹 기본"
                                else -> model.orEmpty()
                            }
                            Text("$label ▾", fontSize = 12.sp)
                        }
                        ModelDropdownMenu(
                            expanded = menuOpen,
                            onDismiss = { menuOpen = false },
                            connection = conn,
                            sessionId = sessionId,
                            models = models,
                            activeModel = model.orEmpty(),
                            loading = dyn?.loading == true,
                            stale = dyn?.stale == true,
                            onSelectModel = { model = it }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = conn != null && (!needsModel || model != null),
                onClick = { conn?.let { onConfirm(it, model ?: initialModelFor(it)) } }
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                if (extraLabel != null) TextButton(onClick = onExtra) { Text(extraLabel) }
                TextButton(onClick = onDismiss) { Text(dismissLabel) }
            }
        }
    )
}

/** 새 서브 하나의 AI·모델 선택 요청 (폴더 오케가 서브를 만들기 전에 기다림) */
internal class WorkerPickRequest(
    val specs: List<com.mbta.app.orch.NewWorkerSpec>,
    val mainConn: AiConnection,
    val mainModel: String,
    val result: kotlinx.coroutines.CompletableDeferred<List<Pair<AiConnection, String>>>
)

/** 새 서브마다 하나씩 AI·모델을 고르는 창. 기본은 메인 것, 첫 창의 '모두 기본값'으로 남은 서브를 모두 기본으로 */
@Composable
internal fun WorkerModelPickerDialogs(request: WorkerPickRequest, connections: List<AiConnection>) {
    var index by remember(request) { mutableStateOf(0) }
    val picks = remember(request) { mutableListOf<Pair<AiConnection, String>>() }
    val defaultPick = request.mainConn to request.mainModel
    fun next(pick: Pair<AiConnection, String>) {
        picks += pick
        if (picks.size >= request.specs.size) request.result.complete(picks.toList()) else index = picks.size
    }
    val spec = request.specs.getOrNull(index) ?: return
    androidx.compose.runtime.key(request, index) {
        FolderMainPickerDialog(
            folderLabel = spec.title,
            sessionId = "new_worker_${spec.key}",
            connections = connections,
            title = "새 서브 ${index + 1}/${request.specs.size}: ${spec.title.ifBlank { spec.role }}" + if (spec.role.isNotBlank() && spec.title.isNotBlank()) " · ${spec.role}" else "",
            initialConn = connections.find { it.id == request.mainConn.id } ?: request.mainConn,
            initialModel = request.mainModel,
            confirmLabel = "만들기",
            dismissLabel = "기본값",
            extraLabel = if (index == 0 && request.specs.size > 1) "모두 기본값" else null,
            onExtra = { while (picks.size < request.specs.size) picks += defaultPick; request.result.complete(picks.toList()) },
            onConfirm = { c, m -> next(c to m) },
            // 바깥을 누르거나 '기본값': 이 서브는 메인과 같은 AI·모델
            onDismiss = { next(defaultPick) }
        )
    }
}
