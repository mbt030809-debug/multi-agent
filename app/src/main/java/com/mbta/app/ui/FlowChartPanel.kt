package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStatus
import com.mbta.app.model.FlowStep

private val NODE_W = 132.dp
private val NODE_H = 58.dp
private val GAP_X = 20.dp
private val GAP_Y = 8.dp

@Composable
private fun statusStyle(status: FlowStatus): Pair<String, Color> = when (status) {
    FlowStatus.WAITING -> "○ 대기" to MaterialTheme.colorScheme.onSurfaceVariant
    FlowStatus.RUNNING -> "● 진행" to MaterialTheme.colorScheme.primary
    FlowStatus.DONE -> "✓ 완료" to Color(0xFF4CAF76)
    FlowStatus.ATTENTION -> "! 확인 필요" to MaterialTheme.colorScheme.error
}

/** 프로젝트 전체 흐름. 왼쪽에서 오른쪽으로 이어지며, 머리줄을 눌러 접고 폄 */
@Composable
internal fun FlowChartPanel(
    chart: FlowChart,
    sessionTitles: Map<String, String>,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onOpenSession: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onClearAttention: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var openedId by remember { mutableStateOf<String?>(null) }
    val running = chart.steps.firstOrNull { it.status() == FlowStatus.RUNNING }
    val attention = chart.steps.firstOrNull { it.status() == FlowStatus.ATTENTION }
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggle() }.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val done = chart.steps.count { it.status() == FlowStatus.DONE }
                Text(
                    "${if (collapsed) "▶" else "▼"} 프로젝트 흐름  $done/${chart.steps.size}",
                    fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                val note = running?.let { "진행: ${it.title}" } ?: attention?.let { "확인 필요: ${it.title}" }
                if (note != null) {
                    Text(
                        note, fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (running != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
            if (!collapsed) FlowGraph(chart, sessionTitles, focusId = (running ?: attention)?.id) { openedId = it }
        }
    }
    openedId?.let { id ->
        val step = chart.step(id)
        if (step == null) openedId = null
        else FlowStepDialog(
            step = step,
            sessionTitles = sessionTitles,
            onOpenSession = { openedId = null; onOpenSession(it) },
            onRename = { onRename(id, it) },
            onDelete = { openedId = null; onDelete(id) },
            onClearAttention = { onClearAttention(id) },
            onDismiss = { openedId = null }
        )
    }
}

@Composable
private fun FlowGraph(chart: FlowChart, sessionTitles: Map<String, String>, focusId: String?, onOpen: (String) -> Unit) {
    val columns = remember(chart) { chart.columns() }
    val rows = columns.maxOfOrNull { it.size } ?: return
    // 칸마다 세로 가운데에 놓음
    val places = remember(columns) {
        columns.flatMapIndexed { col, steps ->
            steps.mapIndexed { row, step ->
                step.id to ((NODE_W + GAP_X) * col to (NODE_H + GAP_Y) * (row + (rows - steps.size) / 2f))
            }
        }.toMap()
    }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(focusId) {
        val x = places[focusId]?.first ?: return@LaunchedEffect
        scroll.animateScrollTo(with(density) { (x - GAP_X * 2).roundToPx() }.coerceAtLeast(0))
    }
    val line = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    Box(
        modifier = Modifier
            .heightIn(max = 200.dp)
            .verticalScroll(rememberScrollState())
            .horizontalScroll(scroll)
            .padding(8.dp)
    ) {
        val width = (NODE_W + GAP_X) * columns.size - GAP_X
        val height = (NODE_H + GAP_Y) * rows - GAP_Y
        Box(modifier = Modifier.size(width, height)) {
            Canvas(modifier = Modifier.size(width, height)) {
                chart.steps.forEach { step ->
                    val to = places[step.id] ?: return@forEach
                    step.after.forEach { fromId ->
                        val from = places[fromId]
                        if (from != null) {
                            val start = Offset((from.first + NODE_W).toPx(), (from.second + NODE_H / 2).toPx())
                            val end = Offset(to.first.toPx(), (to.second + NODE_H / 2).toPx())
                            val mid = end.x - (GAP_X / 2).toPx()
                            val stroke = 1.5.dp.toPx()
                            drawLine(line, start, Offset(mid, start.y), stroke)
                            drawLine(line, Offset(mid, start.y), Offset(mid, end.y), stroke)
                            drawLine(line, Offset(mid, end.y), end, stroke)
                        }
                    }
                }
            }
            chart.steps.forEach { step ->
                val place = places[step.id]
                if (place != null) FlowNode(step, sessionTitles, Modifier.offset(place.first, place.second)) { onOpen(step.id) }
            }
        }
    }
}

@Composable
private fun FlowNode(step: FlowStep, sessionTitles: Map<String, String>, modifier: Modifier, onClick: () -> Unit) {
    val (label, color) = statusStyle(step.status())
    val who = step.tasks.map { sessionTitles[it.sessionId] ?: "닫힌 세션" }.distinct()
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (step.status() == FlowStatus.RUNNING) 2.dp else 1.dp, color.copy(alpha = 0.8f)),
        modifier = modifier.size(NODE_W, NODE_H)
    ) {
        Column(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(step.title, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (who.isEmpty()) "담당 없음" else who.take(2).joinToString(", ") + if (who.size > 2) " +${who.size - 2}" else "",
                fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary
            )
            Text(label, fontSize = 9.sp, lineHeight = 11.sp, color = color)
        }
    }
}

@Composable
private fun FlowStepDialog(
    step: FlowStep,
    sessionTitles: Map<String, String>,
    onOpenSession: (String) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onClearAttention: () -> Unit,
    onDismiss: () -> Unit
) {
    var renaming by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(step.title) }
    var confirmDelete by remember { mutableStateOf(false) }
    val (label, color) = statusStyle(step.status())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(step.title, fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(label, fontSize = 12.sp, color = color)
                // 중단·실패 기록만 남아 풀리지 않는 '확인 필요'를 사용자가 직접 정리
                if (step.status() == FlowStatus.ATTENTION) {
                    TextButton(onClick = onClearAttention) { Text("확인 완료 (중단·실패 기록 지우기)", fontSize = 12.sp) }
                }
                if (renaming) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true, label = { Text("단계 이름") })
                }
                if (step.tasks.isEmpty()) Text("맡긴 지시가 없습니다", fontSize = 12.sp)
                step.tasks.forEach { task ->
                    val known = task.sessionId in sessionTitles
                    val mark = when (task.status) {
                        FLOW_RUNNING -> "●"
                        FLOW_DONE -> "✓"
                        FLOW_FAILED -> "! 실패"
                        FLOW_ASKING -> "? 질문 대기"
                        else -> "– 중단"
                    }
                    Text(
                        "$mark ${sessionTitles[task.sessionId] ?: "닫힌 세션"} · ${task.summary}" + if (known) "  (열기)" else "",
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth()
                            .clickable(enabled = known) { onOpenSession(task.sessionId) }
                            .padding(vertical = 3.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (renaming) onRename(title)
                renaming = !renaming
            }) { Text(if (renaming) "저장" else "이름 바꾸기") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { if (confirmDelete) onDelete() else confirmDelete = true }) {
                    Text(if (confirmDelete) "한 번 더 눌러 삭제" else "단계 삭제", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("닫기") }
            }
        }
    )
}
