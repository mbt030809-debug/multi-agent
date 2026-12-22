package com.mbta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import com.mbta.app.model.availableEffortsFor
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.defaultModelFor
import com.mbta.app.model.extractEffortSuffix
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.stripEffortSuffix
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.ui.common.ModelDropdownMenu
import com.mbta.app.ui.common.rememberDynamicModels

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiModelPickerBody(
    sessionId: String,
    connections: List<AiConnection>,
    selectedConn: AiConnection?,
    selectedModel: String?,
    onSelectConn: (AiConnection) -> Unit,
    onSelectModel: (String) -> Unit,
    selectedEffort: String = "",
    onSelectEffort: ((String) -> Unit)? = null,
    maxListHeightDp: Int = 280
) {
    var menuOpen by remember(selectedConn?.id, sessionId) { mutableStateOf(false) }
    val dyn = selectedConn?.let { rememberDynamicModels(it, sessionId, menuOpen) }
    val models = selectedConn?.let { c -> dyn?.models.orEmpty().ifEmpty { availableModelsFor(c) } }.orEmpty()
    val needsModel = selectedConn != null && (models.isNotEmpty() || selectedConn.usesHiddenWebBridge())
    val effectiveModel = selectedConn?.let { c ->
        selectedModel?.ifBlank { c.model.ifBlank { defaultModelFor(c) } }
            ?: c.model.ifBlank { defaultModelFor(c) }
    }.orEmpty()
    val efforts = if (selectedConn != null && onSelectEffort != null) {
        availableEffortsFor(selectedConn, effectiveModel, models)
    } else {
        emptyList()
    }
    val modelVariantsEfforts = if (selectedConn != null) {
        availableEffortsFor(selectedConn, effectiveModel, models)
    } else {
        emptyList()
    }
    val embeddedEffort = if (modelVariantsEfforts.isNotEmpty()) extractEffortSuffix(selectedModel.orEmpty()) else ""
    val activeEffort = when {
        selectedEffort.isNotBlank() -> selectedEffort
        embeddedEffort.isNotBlank() -> embeddedEffort
        else -> ""
    }
    val displayModelLabel = when (selectedModel) {
        null -> "모델 선택 (필수)"
        "" -> "웹 기본"
        else -> if (embeddedEffort.isNotBlank()) stripEffortSuffix(selectedModel) else selectedModel
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // AI 목록만 스크롤. 모델·Effort 선택은 목록 밖에 두어 항상 보임
        Column(
            modifier = Modifier.heightIn(max = maxListHeightDp.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            connections.forEach { c ->
                FilterChip(
                    selected = c.id == selectedConn?.id,
                    onClick = { onSelectConn(c) },
                    leadingIcon = { ProviderMarkIcon(connection = c, size = 15.dp) },
                    label = { Text(c.labelIn(connections), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (selectedConn != null && needsModel) {
            Box {
                OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("$displayModelLabel ▾", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ModelDropdownMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    connection = selectedConn,
                    sessionId = sessionId,
                    models = models,
                    activeModel = selectedModel.orEmpty(),
                    activeBadgeLabel = if (selectedModel.isNullOrBlank()) "" else displayModelLabel,
                    loading = dyn?.loading == true,
                    stale = dyn?.stale == true,
                    onSelectModel = onSelectModel
                )
            }
        }
        if (onSelectEffort != null && efforts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Effort",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 2.dp)
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    FilterChip(
                        selected = activeEffort.isBlank(),
                        onClick = {
                            if (embeddedEffort.isNotBlank() && !selectedModel.isNullOrBlank()) {
                                onSelectModel(stripEffortSuffix(selectedModel))
                            }
                            onSelectEffort("")
                        },
                        label = { Text("기본", fontSize = 11.sp, maxLines = 1) }
                    )
                    efforts.forEach { ef ->
                        FilterChip(
                            selected = activeEffort.equals(ef, ignoreCase = true),
                            onClick = {
                                if (embeddedEffort.isNotBlank() && !selectedModel.isNullOrBlank()) {
                                    onSelectModel(stripEffortSuffix(selectedModel))
                                }
                                onSelectEffort(ef)
                            },
                            label = { Text(ef, fontSize = 11.sp, maxLines = 1) }
                        )
                    }
                }
            }
        }
    }
}

private fun isPickerSelectionReady(conn: AiConnection?, model: String?): Boolean {
    if (conn == null) return false
    val needsModel = availableModelsFor(conn).isNotEmpty() || conn.usesHiddenWebBridge()
    return !needsModel || model != null
}

/** 오케 v2 3역할(라우터 / 팀장·디버거 / 워커) 선택 결과 */
internal data class OrchRoleModelsSelection(
    val mainConn: AiConnection,
    val mainModel: String,
    val mainEffort: String = "",
    val routerConnId: String,
    val routerModel: String,
    val routerEffort: String = "",
    val workerConnId: String,
    val workerModel: String,
    val workerEffort: String = "",
)

private enum class OrchRoleTab(val label: String) {
    MAIN("팀장·디버거"),
    ROUTER("라우터"),
    WORKER("워커"),
}

/**
 * 오케 세션 전용 3역할(라우터 / 팀장·디버거 / 워커) 모델·Effort 선택창.
 * 각 역할마다 일반 AI 바꾸기와 동일한 통합 AiModelPickerBody 를 사용한다.
 */
@Composable
internal fun OrchRoleModelPickerDialog(
    folderLabel: String,
    sessionId: String,
    connections: List<AiConnection>,
    initialMainConn: AiConnection?,
    initialMainModel: String?,
    initialMainEffort: String = "",
    initialRouterConn: AiConnection?,
    initialRouterModel: String?,
    initialRouterEffort: String = "",
    initialWorkerConn: AiConnection?,
    initialWorkerModel: String?,
    initialWorkerEffort: String = "",
    onConfirm: (OrchRoleModelsSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeTab by remember(sessionId) { mutableStateOf(OrchRoleTab.MAIN) }
    var mainConn by remember(sessionId) { mutableStateOf(initialMainConn) }
    var mainModel by remember(sessionId) { mutableStateOf(initialMainModel) }
    var mainEffort by remember(sessionId) { mutableStateOf(initialMainEffort) }
    var routerConn by remember(sessionId) { mutableStateOf(initialRouterConn) }
    var routerModel by remember(sessionId) { mutableStateOf(initialRouterModel) }
    var routerEffort by remember(sessionId) { mutableStateOf(initialRouterEffort) }
    var workerConn by remember(sessionId) { mutableStateOf(initialWorkerConn) }
    var workerModel by remember(sessionId) { mutableStateOf(initialWorkerModel) }
    var workerEffort by remember(sessionId) { mutableStateOf(initialWorkerEffort) }

    val mainReady = isPickerSelectionReady(mainConn, mainModel)
    val routerReady = routerConn == null || isPickerSelectionReady(routerConn, routerModel)
    val workerReady = workerConn == null || isPickerSelectionReady(workerConn, workerModel)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "$folderLabel 오케 모델 설정",
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OrchRoleTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = {
                                Text(
                                    text = tab.label,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                when (activeTab) {
                    OrchRoleTab.MAIN -> AiModelPickerBody(
                        sessionId = "$sessionId#main",
                        connections = connections,
                        selectedConn = mainConn,
                        selectedModel = mainModel,
                        onSelectConn = { mainConn = it; mainModel = null; mainEffort = "" },
                        onSelectModel = { mainModel = it },
                        selectedEffort = mainEffort,
                        onSelectEffort = { mainEffort = it },
                        maxListHeightDp = 200
                    )
                    OrchRoleTab.ROUTER -> {
                        if (routerConn != null) {
                            OutlinedButton(
                                onClick = { routerConn = null; routerModel = null; routerEffort = "" },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("기본값 사용", fontSize = 11.sp)
                            }
                        }
                        AiModelPickerBody(
                            sessionId = "$sessionId#router",
                            connections = connections,
                            selectedConn = routerConn,
                            selectedModel = routerModel,
                            onSelectConn = { routerConn = it; routerModel = null; routerEffort = "" },
                            onSelectModel = { routerModel = it },
                            selectedEffort = routerEffort,
                            onSelectEffort = { routerEffort = it },
                            maxListHeightDp = 180
                        )
                    }
                    OrchRoleTab.WORKER -> {
                        if (workerConn != null) {
                            OutlinedButton(
                                onClick = { workerConn = null; workerModel = null; workerEffort = "" },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("기본값 사용", fontSize = 11.sp)
                            }
                        }
                        AiModelPickerBody(
                            sessionId = "$sessionId#worker",
                            connections = connections,
                            selectedConn = workerConn,
                            selectedModel = workerModel,
                            onSelectConn = { workerConn = it; workerModel = null; workerEffort = "" },
                            onSelectModel = { workerModel = it },
                            selectedEffort = workerEffort,
                            onSelectEffort = { workerEffort = it },
                            maxListHeightDp = 180
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = mainReady && routerReady && workerReady,
                onClick = {
                    val mc = mainConn ?: return@TextButton
                    onConfirm(
                        OrchRoleModelsSelection(
                            mainConn = mc,
                            mainModel = mainModel ?: initialModelFor(mc),
                            mainEffort = mainEffort,
                            routerConnId = routerConn?.id.orEmpty(),
                            routerModel = routerConn?.let { routerModel ?: initialModelFor(it) }.orEmpty(),
                            routerEffort = if (routerConn != null) routerEffort else "",
                            workerConnId = workerConn?.id.orEmpty(),
                            workerModel = workerConn?.let { workerModel ?: initialModelFor(it) }.orEmpty(),
                            workerEffort = if (workerConn != null) workerEffort else "",
                        )
                    )
                }
            ) { Text("저장") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        }
    )
}

/**
 * 폴더 메인창 또는 일반 세션의 AI 와 모델을 1개 고름.
 */
@Composable
internal fun FolderMainPickerDialog(
    folderLabel: String,
    sessionId: String,
    connections: List<AiConnection>,
    onConfirm: (AiConnection, String, String) -> Unit,
    onDismiss: () -> Unit,
    title: String = "$folderLabel 메인창 AI 선택",
    initialConn: AiConnection? = null,
    initialModel: String? = null,
    initialEffort: String = "",
    confirmLabel: String = "시작",
    dismissLabel: String = "취소",
    extraLabel: String? = null,
    onExtra: () -> Unit = {}
) {
    var picked by remember { mutableStateOf(initialConn) }
    var model by remember { mutableStateOf(initialModel) }
    var effort by remember { mutableStateOf(initialEffort) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontSize = 15.sp) },
        text = {
            AiModelPickerBody(
                sessionId = sessionId,
                connections = connections,
                selectedConn = picked,
                selectedModel = model,
                onSelectConn = { picked = it; model = null; effort = "" },
                onSelectModel = { model = it },
                selectedEffort = effort,
                onSelectEffort = { effort = it }
            )
        },
        confirmButton = {
            TextButton(
                enabled = isPickerSelectionReady(picked, model),
                onClick = { picked?.let { onConfirm(it, model ?: initialModelFor(it), effort) } }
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
