package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.mbta.app.model.HookEvents
import com.mbta.app.model.HookTarget
import com.mbta.app.model.LocalHookEntry
import com.mbta.app.network.WorkspaceClient
import kotlinx.coroutines.launch

/** 설정 → 자주 쓰는 도구 → 훅 관리 대화상자 (Claude Code · Antigravity) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HooksDialog(
    onChanged: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hooks by remember { mutableStateOf<List<LocalHookEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filterTarget by remember { mutableStateOf<HookTarget?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingHook by remember { mutableStateOf<LocalHookEntry?>(null) }
    var deletingHook by remember { mutableStateOf<LocalHookEntry?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            hooks = WorkspaceClient.fetchLocalHooks()
            loading = false
            onChanged()
        }
    }

    LaunchedEffect(Unit) { reload() }

    val filtered = remember(hooks, filterTarget) {
        if (filterTarget == null) hooks else hooks.filter { it.target == filterTarget }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("훅", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    val activeCount = hooks.count { it.enabled }
                    Text(
                        "활성 ${activeCount}개 · 전체 ${hooks.size}개",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { reload() },
                        enabled = !loading,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "새로고침", modifier = Modifier.size(17.dp))
                    }
                    Button(
                        onClick = { showCreateDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("추가", fontSize = 11.sp)
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val claudeCount = hooks.count { it.target == HookTarget.CLAUDE }
                    val agyCount = hooks.count { it.target == HookTarget.ANTIGRAVITY }
                    FilterChip(
                        selected = filterTarget == null,
                        onClick = { filterTarget = null },
                        label = { Text("전체 (${hooks.size})", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = filterTarget == HookTarget.CLAUDE,
                        onClick = { filterTarget = HookTarget.CLAUDE },
                        label = { Text("Claude ($claudeCount)", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = filterTarget == HookTarget.ANTIGRAVITY,
                        onClick = { filterTarget = HookTarget.ANTIGRAVITY },
                        label = { Text("Antigravity ($agyCount)", fontSize = 11.sp) }
                    )
                }

                if (loading) {
                    Text(
                        "훅 설정을 불러오는 중...",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else if (filtered.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("등록된 훅이 없습니다.", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "Claude(~/.claude/settings.json)와 Antigravity(~/.gemini/config/hooks.json) 훅을 한곳에서 관리합니다.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 390.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(filtered, key = { idx, item -> "${item.id}#$idx" }) { _, hook ->
                            HookEntryCard(
                                hook = hook,
                                onToggle = { enabled ->
                                    scope.launch {
                                        val ok = WorkspaceClient.toggleLocalHook(hook.id, enabled)
                                        if (!ok) {
                                            android.widget.Toast.makeText(
                                                context,
                                                "훅 상태를 바꾸지 못했습니다.",
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        reload()
                                    }
                                },
                                onEdit = { editingHook = hook },
                                onDelete = { deletingHook = hook }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기")
            }
        }
    )

    if (showCreateDialog) {
        HookEditorDialog(
            initial = null,
            defaultTarget = filterTarget ?: HookTarget.CLAUDE,
            onDismiss = { showCreateDialog = false },
            onSave = { entry ->
                scope.launch {
                    val ok = WorkspaceClient.saveLocalHook(entry)
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "훅을 저장했습니다." else "훅 저장에 실패했습니다.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    showCreateDialog = false
                    reload()
                }
            }
        )
    }

    editingHook?.let { target ->
        HookEditorDialog(
            initial = target,
            defaultTarget = target.target,
            onDismiss = { editingHook = null },
            onSave = { updated ->
                scope.launch {
                    val ok = WorkspaceClient.saveLocalHook(updated)
                    android.widget.Toast.makeText(
                        context,
                        if (ok) "훅을 수정했습니다." else "훅 수정에 실패했습니다.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    editingHook = null
                    reload()
                }
            }
        )
    }

    deletingHook?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingHook = null },
            title = { Text("훅 삭제", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = { Text("'${target.name}' (${target.event}) 훅을 삭제할까요?", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        WorkspaceClient.deleteLocalHook(target.id)
                        deletingHook = null
                        reload()
                    }
                }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingHook = null }) {
                    Text("취소")
                }
            }
        )
    }
}

@Composable
private fun HookEntryCard(
    hook: LocalHookEntry,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val targetLabel = if (hook.target == HookTarget.CLAUDE) "Claude" else "Antigravity"
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$targetLabel · ${hook.event}",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = hook.name,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = hook.enabled,
                    onCheckedChange = onToggle
                )
            }
            val meta = buildList {
                if (hook.matcher.isNotBlank()) add("매처: ${hook.matcher}")
                if (hook.timeoutSec != null && hook.timeoutSec > 0) add("제한 ${hook.timeoutSec}초")
            }
            if (meta.isNotEmpty()) {
                Text(
                    text = meta.joinToString(" · "),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = hook.command,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "편집", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "삭제",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HookEditorDialog(
    initial: LocalHookEntry?,
    defaultTarget: HookTarget,
    onDismiss: () -> Unit,
    onSave: (LocalHookEntry) -> Unit
) {
    var target by remember { mutableStateOf(initial?.target ?: defaultTarget) }
    val events = HookEvents.eventsFor(target)
    var event by remember { mutableStateOf(initial?.event ?: events.first()) }
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var matcher by remember { mutableStateOf(initial?.matcher ?: "") }
    var command by remember { mutableStateOf(initial?.command ?: "") }
    var timeoutText by remember { mutableStateOf(initial?.timeoutSec?.toString() ?: "") }

    val usesMatcher = HookEvents.usesMatcher(event)
    val canSave = command.trim().isNotEmpty() &&
        (target != HookTarget.ANTIGRAVITY || name.trim().isNotEmpty())

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = {
            Text(
                if (initial == null) "훅 추가" else "훅 편집",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (initial == null) {
                    Text("대상 CLI", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = target == HookTarget.CLAUDE,
                            onClick = {
                                target = HookTarget.CLAUDE
                                if (event !in HookEvents.CLAUDE) event = HookEvents.CLAUDE.first()
                            },
                            label = { Text("Claude Code", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = target == HookTarget.ANTIGRAVITY,
                            onClick = {
                                target = HookTarget.ANTIGRAVITY
                                if (event !in HookEvents.ANTIGRAVITY) event = HookEvents.ANTIGRAVITY.first()
                            },
                            label = { Text("Antigravity", fontSize = 11.sp) }
                        )
                    }
                }

                if (target == HookTarget.ANTIGRAVITY) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("훅 이름") },
                        placeholder = { Text("예: auto-lint") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Text("이벤트", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    events.forEach { ev ->
                        FilterChip(
                            selected = event == ev,
                            onClick = { event = ev },
                            label = { Text(ev, fontSize = 11.sp) }
                        )
                    }
                }

                if (usesMatcher) {
                    OutlinedTextField(
                        value = matcher,
                        onValueChange = { matcher = it },
                        label = { Text("매처 정규식 (선택)") },
                        placeholder = {
                            Text(if (target == HookTarget.CLAUDE) "예: Bash|Edit|Write" else "예: run_command")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("실행 명령") },
                    placeholder = { Text("예: python3 ~/.local/bin/my_hook.py") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = timeoutText,
                    onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) timeoutText = it },
                    label = { Text("제한 시간 (초, 선택)") },
                    placeholder = { Text("예: 10") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    val parsedTimeout = timeoutText.toIntOrNull()?.takeIf { it > 0 }
                    val resolvedName = if (target == HookTarget.ANTIGRAVITY) {
                        name.trim()
                    } else {
                        if (usesMatcher && matcher.trim().isNotBlank()) "$event (${matcher.trim()})" else event
                    }
                    onSave(
                        LocalHookEntry(
                            id = initial?.id ?: "",
                            target = target,
                            name = resolvedName,
                            event = event,
                            matcher = if (usesMatcher) matcher.trim() else "",
                            command = command.trim(),
                            timeoutSec = parsedTimeout,
                            enabled = initial?.enabled ?: true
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
