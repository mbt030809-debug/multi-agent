package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.AiConnection
import com.mbta.app.model.folderDisplayName
import com.mbta.app.model.labelIn
import com.mbta.app.model.normalizedFolderKey

data class FolderWorkerDraft(
    val role: String,
    val connectionId: String
)

/**
 * 상단 검색(🔍) 옆 오케스트레이션 버튼에서 여는 다이얼로그.
 * 1) 새 폴더에 메인 세션 + 여러 역할 세션을 한 번에 생성하거나
 * 2) 기존 폴더에 역할 세션을 추가해 폴더 단위 오케스트레이션을 구성한다.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderOrchestrationDialog(
    enabledConnections: List<AiConnection>,
    existingFolders: List<String>,
    defaultWorkDir: String,
    onDismiss: () -> Unit,
    onCreateBatch: (workDir: String, mainConn: AiConnection, workers: List<FolderWorkerDraft>) -> Unit,
    onAddToFolder: (workDir: String, role: String, conn: AiConnection) -> Unit
) {
    val defaultConn = enabledConnections.firstOrNull()
    var addMode by remember { mutableStateOf(existingFolders.isNotEmpty() && defaultWorkDir.isNotBlank()) }
    var workDir by remember(defaultWorkDir) {
        mutableStateOf(defaultWorkDir.ifBlank { existingFolders.firstOrNull().orEmpty() })
    }
    var mainConnId by remember { mutableStateOf(defaultConn?.id.orEmpty()) }
    var addRole by remember { mutableStateOf("") }
    var addConnId by remember { mutableStateOf(defaultConn?.id.orEmpty()) }

    val workerDrafts = remember {
        mutableStateListOf(
            FolderWorkerDraft("기획 · 조사", defaultConn?.id.orEmpty()),
            FolderWorkerDraft("구현 · 수정", defaultConn?.id.orEmpty())
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AccountTree, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text("폴더 오케스트레이션", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (enabledConnections.isEmpty()) {
                    Text("설정에서 AI 연결을 먼저 추가해 주세요.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !addMode,
                            onClick = { addMode = false },
                            label = { Text("여러 세션 한번에 만들기", fontSize = 11.5.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = addMode,
                            onClick = { addMode = true },
                            label = { Text("기존 폴더에 추가", fontSize = 11.5.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = workDir,
                        onValueChange = { workDir = it },
                        label = { Text("작업 폴더 (같은 폴더가 하나의 팀)") },
                        placeholder = { Text("~/MbtA") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (existingFolders.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            existingFolders.forEach { folder ->
                                val selected = normalizedFolderKey(workDir) == normalizedFolderKey(folder)
                                FilterChip(
                                    selected = selected,
                                    onClick = { workDir = folder },
                                    label = { Text(folderDisplayName(folder), fontSize = 11.sp) }
                                )
                            }
                        }
                    }

                    if (addMode) {
                        OutlinedTextField(
                            value = addRole,
                            onValueChange = { addRole = it },
                            label = { Text("세션 역할 (비우면 대화 중 자동 입력)") },
                            placeholder = { Text("예: UI 수정, 테스트 검증") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        ConnPickerRow(
                            label = "세션 AI",
                            connections = enabledConnections,
                            selectedId = addConnId,
                            onSelect = { addConnId = it }
                        )
                        Text(
                            "해당 폴더에 메인(지휘) 세션이 없으면 폴더 메인 세션도 함께 생성됩니다.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        ConnPickerRow(
                            label = "폴더 메인(지휘자) AI",
                            connections = enabledConnections,
                            selectedId = mainConnId,
                            onSelect = { mainConnId = it }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("팀 세션 목록 (${workerDrafts.size})", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            TextButton(
                                onClick = {
                                    workerDrafts.add(FolderWorkerDraft("역할 ${workerDrafts.size + 1}", defaultConn?.id.orEmpty()))
                                }
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.size(3.dp))
                                Text("세션 추가", fontSize = 11.5.sp)
                            }
                        }
                        workerDrafts.forEachIndexed { idx, draft ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedTextField(
                                            value = draft.role,
                                            onValueChange = { workerDrafts[idx] = draft.copy(role = it) },
                                            label = { Text("역할 ${idx + 1}", fontSize = 11.sp) },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (workerDrafts.size > 1) {
                                            IconButton(onClick = { workerDrafts.removeAt(idx) }, modifier = Modifier.size(28.dp)) {
                                                Icon(Icons.Default.Close, contentDescription = "삭제", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                    ConnPickerRow(
                                        label = "AI",
                                        connections = enabledConnections,
                                        selectedId = draft.connectionId,
                                        onSelect = { workerDrafts[idx] = draft.copy(connectionId = it) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val normDir = normalizedFolderKey(workDir)
            Button(
                enabled = enabledConnections.isNotEmpty() && normDir.isNotBlank(),
                onClick = {
                    if (addMode) {
                        val conn = enabledConnections.find { it.id == addConnId } ?: enabledConnections.first()
                        onAddToFolder(normDir, addRole.trim(), conn)
                    } else {
                        val mConn = enabledConnections.find { it.id == mainConnId } ?: enabledConnections.first()
                        onCreateBatch(normDir, mConn, workerDrafts.toList())
                    }
                    onDismiss()
                }
            ) {
                Text(if (addMode) "폴더에 추가" else "팀 생성 (${workerDrafts.size + 1}개)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        }
    )
}

@Composable
private fun ConnPickerRow(
    label: String,
    connections: List<AiConnection>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = connections.find { it.id == selectedId } ?: connections.firstOrNull()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                modifier = Modifier.clickable { expanded = true }
            ) {
                Text(
                    text = "${selected?.labelIn(connections) ?: "선택"} ▾",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                connections.forEach { c ->
                    DropdownMenuItem(
                        text = { Text(c.labelIn(connections), fontSize = 12.sp) },
                        onClick = {
                            onSelect(c.id)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}
