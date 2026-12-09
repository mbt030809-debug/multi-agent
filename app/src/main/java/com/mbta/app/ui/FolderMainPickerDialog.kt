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

/** 폴더 메인창의 AI 와 모델을 고름. 미리 골라 두지 않음 */
@Composable
internal fun FolderMainPickerDialog(
    folderLabel: String,
    sessionId: String,
    connections: List<AiConnection>,
    onConfirm: (AiConnection, String) -> Unit,
    onDismiss: () -> Unit
) {
    var picked by remember { mutableStateOf<AiConnection?>(null) }
    var model by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val conn = picked
    val dyn = conn?.let { rememberDynamicModels(it, sessionId, menuOpen) }
    val models = conn?.let { c -> dyn?.models.orEmpty().ifEmpty { availableModelsFor(c) } }.orEmpty()
    // 웹 연결은 '웹 기본'을 고를 수 있어 목록이 비어도 메뉴를 보여줌
    val needsModel = conn != null && (models.isNotEmpty() || conn.usesHiddenWebBridge())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$folderLabel 메인창 AI 선택", fontSize = 15.sp) },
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
            ) { Text("시작") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}
