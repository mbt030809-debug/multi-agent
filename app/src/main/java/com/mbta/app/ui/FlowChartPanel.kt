package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

/** 한 번에 보이는 작은 모양과 확대 창의 큰 모양 */
private class FlowSpec(
    val minW: Float, val maxW: Float, val nodeH: Float, val gapX: Float, val gapY: Float, val bandGap: Float, val compact: Boolean
)
private val SMALL = FlowSpec(minW = 64f, maxW = 72f, nodeH = 46f, gapX = 12f, gapY = 4f, bandGap = 8f, compact = true)
/** 작은 보기의 높이 상한. 내용을 이 안에 맞춰 줄이고, 최소 배율로도 넘을 때만 세로 스크롤 + 머리글 '전체 보기' */
private const val SMALL_MAX_H = 160f
private val ZOOM = FlowSpec(minW = 100f, maxW = 150f, nodeH = 72f, gapX = 28f, gapY = 8f, bandGap = 14f, compact = false)
private const val LANE = 3f
/** 작은 보기 최소 배율: 8sp 글자가 6sp 아래로 내려가지 않게. 이보다 더 줄여야 하면 스크롤 */
private const val MIN_SCALE = 0.75f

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
    var zoomed by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    val stamp = formatFlowTime(chart.updatedAt)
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
                modifier = Modifier.fillMaxWidth().clickable { onToggle() }.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val done = chart.steps.count { it.status() == FlowStatus.DONE }
                Text(
                    "${if (collapsed) "▶" else "▼"} 프로젝트 흐름 $done/${chart.steps.size}",
                    fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold
                )
                val note = running?.let { "진행: ${it.title}" } ?: attention?.let { "확인 필요: ${it.title}" }
                Text(
                    note.orEmpty(), fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (running != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                )
                if (stamp.isNotEmpty()) {
                    Text(stamp, fontSize = 9.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!collapsed) {
                    Text(
                        if (overflow) "전체 보기" else "확대", fontSize = 10.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { zoomed = true }.padding(start = 8.dp)
                    )
                }
            }
            if (!collapsed) {
                FlowGraph(
                    chart, sessionTitles, SMALL, focusId = (running ?: attention)?.id,
                    // 차트 위에 두 손가락을 대면 확대 창이 열림 (이벤트를 가로채지 않아 단계 누르기·스크롤은 그대로)
                    modifier = Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                if (e.changes.count { it.pressed } >= 2) { zoomed = true; break }
                                if (e.changes.none { it.pressed }) break
                            }
                        }
                    },
                    onOverflow = { overflow = it }
                ) { openedId = it }
            }
        }
    }
    if (zoomed) {
        FlowZoomDialog(chart, sessionTitles, "프로젝트 흐름", stamp, onOpen = { openedId = it }, onDismiss = { zoomed = false })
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
private fun FlowGraph(
    chart: FlowChart, sessionTitles: Map<String, String>, spec: FlowSpec, focusId: String?,
    modifier: Modifier = Modifier, onOverflow: (Boolean) -> Unit = {}, onOpen: (String) -> Unit
) {
    val columns = remember(chart) { chart.columns() }
    if (columns.isEmpty()) return
    // 연결선은 흰색(사용자 지정). 단 밝은 테마에서는 안 보여 어두운 선 (사용자 지정)
    val line = flowLineColor(MaterialTheme.colorScheme.background.luminance(), MaterialTheme.colorScheme.onBackground)
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val usable = maxWidth.value
        // 작은 보기: 높이 상한에 맞춰 내용 전체를 같은 배율로 줄임 (최소 배율 아래로는 스크롤)
        val sc = if (spec.compact) flowFitScale(columns, usable, LANE, spec.minW, spec.nodeH, spec.gapX, spec.gapY, spec.bandGap, SMALL_MAX_H, MIN_SCALE) else 1f
        val nodeH = spec.nodeH * sc
        val gapX = spec.gapX * sc
        val gapYs = spec.gapY * sc
        val bandGap = spec.bandGap * sc
        val perBand = flowPerBand(columns.size, usable - 2 * LANE, spec.minW * sc, gapX)
        val layout = remember(columns, perBand) { flowLayout(columns, perBand) }
        val nodeW = flowNodeWidth(usable, LANE, gapX, perBand.coerceAtMost(columns.size), spec.maxW * sc)
        val bandTops = remember(layout, sc) { flowBandTops(layout.bandRows, nodeH, gapYs, bandGap) }
        val totalH = flowTotalHeight(layout.bandRows, nodeH, gapYs, bandGap)
        val overflow = spec.compact && totalH + 4f > SMALL_MAX_H
        LaunchedEffect(overflow) { onOverflow(overflow) }
        fun px(p: FlowPlace) = LANE + p.col * (nodeW + gapX)
        fun py(p: FlowPlace) = bandTops[p.band] + (p.row + (layout.bandRows[p.band] - p.colSize) / 2f) * (nodeH + gapYs)
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        LaunchedEffect(focusId, layout) {
            val place = layout.places[focusId] ?: return@LaunchedEffect
            scroll.animateScrollTo(with(density) { (bandTops[place.band] - 4f).dp.roundToPx() }.coerceAtLeast(0))
        }
        // 작은 보기는 기본적으로 전체가 보이고, 상한을 넘을 때만 세로 스크롤. 가로 스크롤은 없음
        val scrollMod = if (spec.compact) Modifier.heightIn(max = SMALL_MAX_H.dp).verticalScroll(scroll) else Modifier
        Box(modifier = scrollMod.padding(horizontal = 2.dp, vertical = 2.dp)) {
            Box(modifier = Modifier.fillMaxWidth().height(totalH.dp)) {
                Canvas(modifier = Modifier.fillMaxWidth().height(totalH.dp)) {
                    val stroke = (1.5f * sc).dp.toPx()
                    fun o(x: Float, y: Float) = Offset(x.dp.toPx(), y.dp.toPx())
                    chart.steps.forEach { step ->
                        val to = layout.places[step.id] ?: return@forEach
                        step.after.forEach { fromId ->
                            val from = layout.places[fromId] ?: return@forEach
                            val sx = px(from) + nodeW
                            val sy = py(from) + nodeH / 2
                            val ex = px(to)
                            val ey = py(to) + nodeH / 2
                            val midX = ex - gapX / 2
                            if (from.band == to.band) {
                                drawLine(line, o(sx, sy), o(midX, sy), stroke)
                                drawLine(line, o(midX, sy), o(midX, ey), stroke)
                                drawLine(line, o(midX, ey), o(ex, ey), stroke)
                            } else {
                                // 다른 줄로 넘어감: 오른쪽 틈으로 내려가 줄 사이 틈을 가로질러 목표 앞 틈으로 내려옴
                                val outX = sx + gapX / 2
                                val gapY = bandTops[from.band] + layout.bandRows[from.band] * nodeH +
                                    (layout.bandRows[from.band] - 1) * gapYs + bandGap / 2
                                drawLine(line, o(sx, sy), o(outX, sy), stroke)
                                drawLine(line, o(outX, sy), o(outX, gapY), stroke)
                                drawLine(line, o(outX, gapY), o(midX, gapY), stroke)
                                drawLine(line, o(midX, gapY), o(midX, ey), stroke)
                                drawLine(line, o(midX, ey), o(ex, ey), stroke)
                            }
                        }
                    }
                }
                chart.steps.forEach { step ->
                    val place = layout.places[step.id] ?: return@forEach
                    FlowNode(
                        step, sessionTitles, spec.compact, sc,
                        Modifier.offset(px(place).dp, py(place).dp).size(nodeW.dp, nodeH.dp)
                    ) { onOpen(step.id) }
                }
            }
        }
    }
}

@Composable
private fun FlowNode(step: FlowStep, sessionTitles: Map<String, String>, compact: Boolean, sc: Float, modifier: Modifier, onClick: () -> Unit) {
    val (label, color) = statusStyle(step.status())
    val who = step.tasks.map { sessionTitles[it.sessionId] ?: "닫힌 세션" }.distinct()
    val stamp = formatFlowTime(step.updatedAt)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(if (compact) 6.dp else 8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (step.status() == FlowStatus.RUNNING) 2.dp else 1.dp, color.copy(alpha = 0.8f)),
        modifier = modifier
    ) {
        if (compact) {
            // 작은 보기: 제목 최대 2줄 + 아래 한 줄(상태 기호·첫 담당 세션)
            Column(modifier = Modifier.padding(horizontal = (4f * sc).dp, vertical = (2f * sc).dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(step.title, fontSize = (9f * sc).sp, lineHeight = (10f * sc).sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label.substringBefore(' '), fontSize = (9f * sc).sp, lineHeight = (10f * sc).sp, color = color, fontWeight = FontWeight.Bold)
                    if (who.isNotEmpty()) {
                        Text(
                            " " + who.first() + if (who.size > 1) " +${who.size - 1}" else "",
                            fontSize = (8f * sc).sp, lineHeight = (10f * sc).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
                if (stamp.isNotEmpty()) {
                    Text(stamp, fontSize = (8f * sc).sp, lineHeight = (9f * sc).sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            Column(modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(step.title, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (who.isEmpty()) "담당 없음" else who.take(2).joinToString(", ") + if (who.size > 2) " +${who.size - 2}" else "",
                    fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(label, fontSize = 9.sp, lineHeight = 11.sp, color = color)
                if (stamp.isNotEmpty()) {
                    Text(stamp, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 전체 화면 확대 창: 한 손가락 이동, 두 손가락 확대·이동. 단계를 누르면 같은 단계 창이 열림 */
@Composable
private fun FlowZoomDialog(
    chart: FlowChart, sessionTitles: Map<String, String>, title: String, stamp: String,
    onOpen: (String) -> Unit, onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            var scale by remember { mutableStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            Column {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (stamp.isNotEmpty()) Text("최종 수정 $stamp", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("원래대로", fontSize = 12.sp) }
                    TextButton(onClick = onDismiss) { Text("닫기", fontSize = 12.sp) }
                }
                Text("두 손가락으로 확대·이동, 한 손가락으로 끌어 이동", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
                Box(
                    modifier = Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val next = (scale * zoom).coerceIn(0.6f, 4f)
                            offset = (offset - centroid) * (next / scale) + centroid + pan
                            scale = next
                        }
                    }
                ) {
                    FlowGraph(
                        chart, sessionTitles, ZOOM, focusId = null,
                        modifier = Modifier.padding(8.dp).graphicsLayer(
                            scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y,
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        ),
                        onOpen = onOpen
                    )
                }
            }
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
