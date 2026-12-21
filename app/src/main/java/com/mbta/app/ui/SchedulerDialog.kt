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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.mbta.app.data.ScheduleStore
import com.mbta.app.model.ScheduleActionKind
import com.mbta.app.model.ScheduleCalculator
import com.mbta.app.model.ScheduleRepeat
import com.mbta.app.model.ScheduledTask
import com.mbta.app.service.TaskScheduler
import java.util.UUID

/** 설정 → 자주 쓰는 도구 → 스케줄러 관리 대화상자 */
@Composable
fun SchedulerDialog(
    onChanged: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(ScheduleStore.load(context)) }
    var editingTask by remember { mutableStateOf<ScheduledTask?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deletingTask by remember { mutableStateOf<ScheduledTask?>(null) }
    var viewingOutputTask by remember { mutableStateOf<ScheduledTask?>(null) }

    fun refresh() {
        tasks = ScheduleStore.load(context)
        onChanged()
    }

    DisposableEffect(Unit) {
        val listener: () -> Unit = {
            tasks = ScheduleStore.load(context)
            onChanged()
        }
        TaskScheduler.addListener(listener)
        onDispose { TaskScheduler.removeListener(listener) }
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
                    Text("스케줄러", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    val activeCount = tasks.count { it.enabled }
                    Text(
                        "활성 ${activeCount}개 · 전체 ${tasks.size}개",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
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
        },
        text = {
            if (tasks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "등록된 예약 작업이 없습니다.",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "정해진 시각이나 주기로 AI 프롬프트 또는 셸 명령을 자동 실행합니다.",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(tasks, key = { it.id }) { task ->
                        ScheduledTaskCard(
                            task = task,
                            onToggle = { enabled ->
                                val updated = task.copy(enabled = enabled)
                                ScheduleStore.upsert(context, updated)
                                TaskScheduler.syncAlarms(context)
                                refresh()
                            },
                            onRunNow = {
                                TaskScheduler.runNowAsync(context, task.id)
                                android.widget.Toast.makeText(
                                    context,
                                    "'${task.title}' 실행을 시작했습니다.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            onEdit = { editingTask = task },
                            onDelete = { deletingTask = task },
                            onViewOutput = { viewingOutputTask = task }
                        )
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
        ScheduledTaskEditorDialog(
            initial = null,
            onDismiss = { showCreateDialog = false },
            onSave = { created ->
                ScheduleStore.upsert(context, created)
                TaskScheduler.syncAlarms(context)
                refresh()
                showCreateDialog = false
            }
        )
    }

    editingTask?.let { target ->
        ScheduledTaskEditorDialog(
            initial = target,
            onDismiss = { editingTask = null },
            onSave = { updated ->
                ScheduleStore.upsert(context, updated)
                TaskScheduler.syncAlarms(context)
                refresh()
                editingTask = null
            }
        )
    }

    deletingTask?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingTask = null },
            title = { Text("예약 작업 삭제", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = { Text("'${target.title}' 작업을 삭제할까요?", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    ScheduleStore.delete(context, target.id)
                    TaskScheduler.syncAlarms(context)
                    refresh()
                    deletingTask = null
                }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTask = null }) {
                    Text("취소")
                }
            }
        )
    }

    viewingOutputTask?.let { target ->
        AlertDialog(
            onDismissRequest = { viewingOutputTask = null },
            title = { Text(target.title, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "최근 실행: ${ScheduleCalculator.formatRunTimeShort(target.lastRunAtMs)} · ${target.lastStatus}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    Text(
                        text = target.lastOutput.ifBlank { "(출력 없음)" },
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingOutputTask = null }) {
                    Text("닫기")
                }
            }
        )
    }
}

@Composable
private fun ScheduledTaskCard(
    task: ScheduledTask,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onViewOutput: () -> Unit
) {
    val actionLabel = when (task.actionKind) {
        ScheduleActionKind.AI_PROMPT -> "AI · ${task.cliKind.ifBlank { "agy" }}"
        ScheduleActionKind.SHELL_COMMAND -> "셸 명령"
    }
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
                        text = task.title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${ScheduleCalculator.formatScheduleSummary(task)} · $actionLabel",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Switch(
                    checked = task.enabled,
                    onCheckedChange = onToggle
                )
            }
            if (task.payload.isNotBlank()) {
                Text(
                    text = task.payload,
                    fontSize = 11.sp,
                    fontFamily = if (task.actionKind == ScheduleActionKind.SHELL_COMMAND) FontFamily.Monospace else FontFamily.Default,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val metaParts = buildList {
                if (task.enabled && task.nextRunAtMs > 0L) {
                    add("다음 ${ScheduleCalculator.formatRunTimeShort(task.nextRunAtMs)}")
                }
                if (task.lastStatus.isNotBlank()) {
                    add("최근 ${task.lastStatus}")
                }
            }
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts.joinToString(" · "),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (task.lastOutput.isNotBlank()) {
                    TextButton(
                        onClick = onViewOutput,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text("결과", fontSize = 11.sp)
                    }
                }
                OutlinedButton(
                    onClick = onRunNow,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("실행", fontSize = 11.sp)
                }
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
private fun ScheduledTaskEditorDialog(
    initial: ScheduledTask?,
    onDismiss: () -> Unit,
    onSave: (ScheduledTask) -> Unit
) {
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var repeat by remember { mutableStateOf(initial?.repeat ?: ScheduleRepeat.DAILY) }
    var hourText by remember { mutableStateOf((initial?.hour ?: 9).toString()) }
    var minuteText by remember { mutableStateOf((initial?.minute ?: 0).toString()) }
    var dayOfWeek by remember { mutableIntStateOf(initial?.dayOfWeek ?: 2) }
    var intervalHoursText by remember { mutableStateOf((initial?.intervalHours ?: 6).toString()) }
    var actionKind by remember { mutableStateOf(initial?.actionKind ?: ScheduleActionKind.AI_PROMPT) }
    var cliKind by remember { mutableStateOf(initial?.cliKind?.ifBlank { "agy" } ?: "agy") }
    var cwd by remember { mutableStateOf(initial?.cwd ?: "") }
    var payload by remember { mutableStateOf(initial?.payload ?: "") }

    val canSave = title.trim().isNotEmpty() && payload.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = {
            Text(
                if (initial == null) "예약 작업 추가" else "예약 작업 편집",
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
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("제목") },
                    placeholder = { Text("예: 주간 스킬 점검") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("반복 주기", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ScheduleRepeat.DAILY to "매일",
                        ScheduleRepeat.WEEKLY to "매주",
                        ScheduleRepeat.INTERVAL_HOURS to "시간 간격",
                        ScheduleRepeat.ONCE to "1회"
                    ).forEach { (kind, label) ->
                        FilterChip(
                            selected = repeat == kind,
                            onClick = { repeat = kind },
                            label = { Text(label, fontSize = 11.sp) }
                        )
                    }
                }

                if (repeat == ScheduleRepeat.WEEKLY) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (1..7).forEach { dow ->
                            FilterChip(
                                selected = dayOfWeek == dow,
                                onClick = { dayOfWeek = dow },
                                label = { Text(ScheduleCalculator.dayOfWeekKo(dow), fontSize = 11.sp) }
                            )
                        }
                    }
                }

                if (repeat == ScheduleRepeat.INTERVAL_HOURS) {
                    OutlinedTextField(
                        value = intervalHoursText,
                        onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) intervalHoursText = it },
                        label = { Text("간격 (시간, 1~168)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hourText,
                            onValueChange = { if (it.length <= 2 && it.all(Char::isDigit)) hourText = it },
                            label = { Text("시 (0~23)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = minuteText,
                            onValueChange = { if (it.length <= 2 && it.all(Char::isDigit)) minuteText = it },
                            label = { Text("분 (0~59)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Text("실행 방식", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = actionKind == ScheduleActionKind.AI_PROMPT,
                        onClick = { actionKind = ScheduleActionKind.AI_PROMPT },
                        label = { Text("AI 프롬프트", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = actionKind == ScheduleActionKind.SHELL_COMMAND,
                        onClick = { actionKind = ScheduleActionKind.SHELL_COMMAND },
                        label = { Text("셸 명령", fontSize = 11.sp) }
                    )
                }

                if (actionKind == ScheduleActionKind.AI_PROMPT) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "agy" to "Antigravity",
                            "claude" to "Claude Code",
                            "opencode" to "OpenCode"
                        ).forEach { (id, label) ->
                            FilterChip(
                                selected = cliKind == id,
                                onClick = { cliKind = id },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = cwd,
                    onValueChange = { cwd = it },
                    label = { Text("작업 폴더 (선택)") },
                    placeholder = { Text("비우면 홈(~)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text(if (actionKind == ScheduleActionKind.AI_PROMPT) "프롬프트" else "셸 명령") },
                    placeholder = {
                        Text(
                            if (actionKind == ScheduleActionKind.AI_PROMPT) {
                                "예: 오늘 알림과 저장소 상태를 요약해 줘"
                            } else {
                                "예: git -C ~/mbta/multi-agent status -sb"
                            }
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    val h = (hourText.toIntOrNull() ?: 9).coerceIn(0, 23)
                    val m = (minuteText.toIntOrNull() ?: 0).coerceIn(0, 59)
                    val iv = (intervalHoursText.toIntOrNull() ?: 6).coerceIn(1, 168)
                    val base = initial ?: ScheduledTask(
                        id = "sched_${UUID.randomUUID().toString().take(8)}",
                        title = title.trim()
                    )
                    onSave(
                        base.copy(
                            title = title.trim(),
                            repeat = repeat,
                            hour = h,
                            minute = m,
                            dayOfWeek = dayOfWeek.coerceIn(1, 7),
                            intervalHours = iv,
                            actionKind = actionKind,
                            cliKind = cliKind,
                            cwd = cwd.trim(),
                            payload = payload.trim()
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
