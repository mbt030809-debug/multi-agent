package com.mbta.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.ui.draw.clip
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
import com.mbta.app.model.AiConnection
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStatus
import com.mbta.app.model.FlowStep
import com.mbta.app.model.retryTask

/** 한 번에 보이는 작은 모양과 확대 창의 큰 모양 */
private class FlowSpec(
    val minW: Float, val maxW: Float, val nodeH: Float, val gapX: Float, val gapY: Float, val bandGap: Float
)
/** 작은 보기: 제목 1줄 + 상태·세션 줄(날짜는 확대 창에서만) */
private val SMALL = FlowSpec(minW = 40f, maxW = 72f, nodeH = flowNodeHeight(1, withDate = false), gapX = 12f, gapY = 8f, bandGap = 12f)
/** 확대 창: 제목 3줄 + 날짜 줄, 줄이지 않은 원래 크기(같은 나무 배치) */
private val FULL = FlowSpec(minW = 72f, maxW = 72f, nodeH = flowNodeHeight(), gapX = 12f, gapY = 8f, bandGap = 12f)
/** 확대 창 계산에 쓰는 사실상 무한한 폭·높이 */
private const val UNBOUNDED = 1e6f
/** 작은 보기의 높이 상한(확대 창은 같은 배치를 키워 보여 줌). 내용을 폭·높이 안에 맞춰 아래 한도 없이 줄임 */
private const val SMALL_MAX_H = 160f
private const val LANE = 3f

/**
 * 아직 사용자가 확인하지 않은 완료('✓')로 표시할 단계 id 집합.
 * 같은 서브가 과거에 완료한 단계까지 한꺼번에 '✓'로 부활하지 않도록,
 * unreadDoneIds 에 포함된 서브별로 가장 최근(updatedAt 최대) 완료 단계 1개만 '✓'로 표시한다.
 * 담당 서브가 없거나 이미 읽은 완료 단계는 모두 회색 점('●')으로 표시된다.
 */
internal fun unreadDoneStepIds(
    chart: FlowChart,
    ownerIdOf: (FlowStep) -> String?,
    unreadDoneIds: Set<String>
): Set<String> {
    if (unreadDoneIds.isEmpty()) return emptySet()
    val latestByOwner = mutableMapOf<String, FlowStep>()
    for (step in chart.steps) {
        if (step.status() != FlowStatus.DONE) continue
        val ownerId = ownerIdOf(step) ?: continue
        if (ownerId !in unreadDoneIds) continue
        val prev = latestByOwner[ownerId]
        if (prev == null || step.updatedAt >= prev.updatedAt) {
            latestByOwner[ownerId] = step
        }
    }
    return latestByOwner.values.map { it.id }.toSet()
}

internal fun isFlowStepDoneRead(step: FlowStep, unreadStepIds: Set<String>): Boolean =
    step.status() == FlowStatus.DONE && step.id !in unreadStepIds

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
    /** 폴더 서브 id → 연결. 단계 노드에 담당 서브의 회사 마크를 그림 */
    subConnections: Map<String, AiConnection?>,
    unreadDoneIds: Set<String> = emptySet(),
    collapsed: Boolean,
    onToggle: () -> Unit,
    onOpenSession: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onClearAttention: (String) -> Unit = {},
    onToggleArchive: (String) -> Unit = {},
    onCompactFolder: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var openedId by remember { mutableStateOf<String?>(null) }
    /** 단계를 누르면 담당 서브로 이동 (한 단계는 한 서브). 아직 담당이 없으면(대기) 반응 없음 */
    fun tapStep(id: String) {
        val step = chart.step(id) ?: return
        flowStepOwner(step, sessionTitles.keys)?.let(onOpenSession)
    }
    val ownerNumbers = remember(chart, sessionTitles.keys, subConnections) {
        flowOwnerNumbers(chart, sessionTitles.keys, subConnections)
    }
    val ownerLabel = { step: FlowStep -> flowOwner(step, sessionTitles.keys, subConnections, ownerNumbers) }
    val ownerIdOf = { step: FlowStep -> flowStepOwner(step, sessionTitles.keys) }
    var zoomed by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    val visibleChart = chart.activeChart().takeIf { it.steps.isNotEmpty() } ?: chart
    val stamp = formatFlowTime(chart.updatedAt)
    val running = visibleChart.steps.firstOrNull { it.status() == FlowStatus.RUNNING }
    val attention = visibleChart.steps.firstOrNull { it.status() == FlowStatus.ATTENTION }
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        modifier = modifier.fillMaxWidth()
    ) {
        val done = visibleChart.steps.count { it.status() == FlowStatus.DONE }
        val note = running?.let { "진행: ${it.title}" } ?: attention?.let { "확인 필요: ${it.title}" }
        if (collapsed) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggle() }.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "▶ Flowchart $done/${visibleChart.steps.size}",
                    fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold
                )
                Text(
                    note.orEmpty(), fontSize = 10.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (running != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                )
                if (stamp.isNotEmpty()) {
                    Text(stamp, fontSize = 9.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onCompactFolder != null) {
                    Text(
                        "팀 압축",
                        fontSize = 10.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { onCompactFolder() }.padding(start = 8.dp)
                    )
                }
            }
        } else {
            val overlayBg = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f)
            Box(modifier = Modifier.fillMaxWidth()) {
                FlowGraph(
                    visibleChart, ownerLabel, ownerIdOf, unreadDoneIds, focusId = (running ?: attention)?.id, capped = true,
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
                    onOverflow = { overflow = it },
                    onLongPress = { openedId = it }
                ) { tapStep(it) }
                // 열림 시 상단 헤더 행을 없애고 좌하단(접기·이름) / 우하단(수정시간·팀 압축·확대)에 반투명 오버레이로 배치
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = overlayBg,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 6.dp, bottom = 4.dp)
                        .clickable { onToggle() }
                ) {
                    Text(
                        "▲ Flowchart $done/${visibleChart.steps.size}",
                        fontSize = 10.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = overlayBg,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 6.dp, bottom = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (stamp.isNotEmpty()) {
                            Text(stamp, fontSize = 9.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (onCompactFolder != null) {
                            Text(
                                "팀 압축",
                                fontSize = 10.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { onCompactFolder() }
                            )
                        }
                        Text(
                            if (overflow) "전체 보기" else "확대",
                            fontSize = 10.sp, lineHeight = 13.sp,
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { zoomed = true }
                        )
                    }
                }
            }
        }
    }
    if (zoomed) {
        FlowZoomDialog(
            chart, ownerLabel, ownerIdOf, unreadDoneIds, "Flowchart", stamp,
            onOpen = { id ->
                if (chart.step(id)?.let { flowStepOwner(it, sessionTitles.keys) } != null) zoomed = false
                tapStep(id)
            },
            onLongPress = { openedId = it },
            onDismiss = { zoomed = false }
        )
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
            onToggleArchive = { openedId = null; onToggleArchive(id) },
            onDismiss = { openedId = null }
        )
    }
}

@Composable
private fun FlowGraph(
    chart: FlowChart, ownerLabel: (FlowStep) -> FlowOwner?, ownerIdOf: (FlowStep) -> String?, unreadDoneIds: Set<String>,
    focusId: String?, capped: Boolean,
    modifier: Modifier = Modifier, onOverflow: (Boolean) -> Unit = {}, onLongPress: (String) -> Unit = {}, onOpen: (String) -> Unit
) {
    val columns = remember(chart) { chart.columns() }
    if (columns.isEmpty()) return
    // 연결선은 흰색(사용자 지정). 단 밝은 테마에서는 안 보여 어두운 선 (사용자 지정)
    val line = flowLineColor(MaterialTheme.colorScheme.background.luminance(), MaterialTheme.colorScheme.onBackground)
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val usable = maxWidth.value
        // 작은 보기는 칸에 맞춰 줄이고, 확대 창(capped=false)은 같은 나무 배치를 원래 크기·날짜 포함 노드로 그림
        val spec = if (capped) SMALL else FULL
        val plan = remember(columns, usable, capped) {
            if (capped) flowPlan(columns, usable, LANE, spec.minW, spec.maxW, spec.nodeH, spec.gapX, spec.gapY, spec.bandGap, SMALL_MAX_H)
            else flowPlan(columns, UNBOUNDED, LANE, spec.minW, spec.maxW, spec.nodeH, spec.gapX, spec.gapY, spec.bandGap, UNBOUNDED)
        }
        val boxW = if (capped) Modifier.fillMaxWidth() else Modifier.width(flowNaturalWidth(columns.size, LANE, spec.maxW, spec.gapX).dp)
        val sc = plan.scale
        val layout = plan.layout
        val geom = plan.geom
        val totalH = plan.totalH
        val overflow = capped && totalH + 4f > SMALL_MAX_H + 0.5f
        LaunchedEffect(overflow) { onOverflow(overflow) }
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        LaunchedEffect(focusId, layout) {
            val place = layout.places[focusId] ?: return@LaunchedEffect
            scroll.animateScrollTo(with(density) { (geom.bandTops[place.band] - 4f).dp.roundToPx() }.coerceAtLeast(0))
        }
        // 작은 보기는 기본적으로 전체가 보이고, 최소 배율로도 상한을 넘을 때만 세로 스크롤. 가로 스크롤은 없음
        val scrollMod = if (capped) Modifier.heightIn(max = SMALL_MAX_H.dp).verticalScroll(scroll) else Modifier
        Box(modifier = scrollMod.padding(horizontal = 2.dp, vertical = 2.dp)) {
            Box(modifier = boxW.height(totalH.dp)) {
                Canvas(modifier = boxW.height(totalH.dp)) {
                    val stroke = (1.5f * sc).dp.toPx()
                    fun o(x: Float, y: Float) = Offset(x.dp.toPx(), y.dp.toPx())
                    plan.routes.values.forEach { pts ->
                        for (i in 0 until pts.size - 1) drawLine(line, o(pts[i].first, pts[i].second), o(pts[i + 1].first, pts[i + 1].second), stroke)
                    }
                }
                val unreadStepIds = remember(chart, unreadDoneIds) {
                    unreadDoneStepIds(chart, ownerIdOf, unreadDoneIds)
                }
                chart.steps.forEach { step ->
                    val place = layout.places[step.id] ?: return@forEach
                    FlowNode(
                        step, ownerLabel(step), isFlowStepDoneRead(step, unreadStepIds), sc, full = !capped,
                        Modifier.offset(geom.x(place).dp, geom.y(place).dp).size(plan.nodeW.dp, geom.nodeH.dp),
                        onLongClick = { onLongPress(step.id) }
                    ) { onOpen(step.id) }
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun FlowNode(
    step: FlowStep, who: FlowOwner?, doneRead: Boolean, sc: Float, full: Boolean, modifier: Modifier,
    onLongClick: () -> Unit, onClick: () -> Unit
) {
    val (rawLabel, rawColor) = statusStyle(step.status())
    val markText = if (doneRead) "●" else rawLabel.substringBefore(' ')
    val color = if (doneRead) MaterialTheme.colorScheme.onSurfaceVariant else rawColor
    // 한 단계는 한 서브: 마지막 담당의 회사 마크만 보임 (세션 이름은 안 보임)
    val stamp = formatFlowTime(step.updatedAt)
    // 누르면 담당 서브로 이동, 길게 누르면 단계 창(이름 바꾸기·삭제 등)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (step.status() == FlowStatus.RUNNING) 2.dp else 1.dp, color.copy(alpha = 0.8f)),
        modifier = modifier.clip(RoundedCornerShape(6.dp)).combinedClickable(onLongClick = onLongClick, onClick = onClick)
    ) {
        // 작은 보기: 제목 1줄 + 상태 기호·담당 마크 줄. 확대 창: 제목 최대 3줄 + 같은 줄 + 날짜 줄(값이 없으면 '-')
        Column(
            modifier = Modifier.padding(start = (4f * sc).dp, top = (2f * sc).dp, end = (4f * sc).dp, bottom = (3f * sc).dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(step.title, fontSize = (9f * sc).sp, lineHeight = (10f * sc).sp, fontWeight = FontWeight.SemiBold, maxLines = if (full) FLOW_TITLE_LINES else 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(markText, fontSize = (9f * sc).sp, lineHeight = (10f * sc).sp, color = color, fontWeight = FontWeight.Bold)
                when (who) {
                    is FlowOwner.Sub -> {
                        Spacer(Modifier.width((3f * sc).dp))
                        ProviderMarkIcon(connection = who.connection, size = (9f * sc).dp)
                        if (who.number > 0) {
                            Spacer(Modifier.width((2f * sc).dp))
                            Text(
                                text = who.number.toString(),
                                fontSize = (8.5f * sc).sp,
                                lineHeight = (10f * sc).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                    FlowOwner.Closed -> Text(
                        " 닫힌 세션",
                        fontSize = (8f * sc).sp, lineHeight = (10f * sc).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    null -> {}
                }
            }
            if (full) Text(
                flowStampLabel(step.updatedAt), fontSize = (8f * sc).sp, lineHeight = (9f * sc).sp, maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (stamp.isEmpty()) 0.45f else 1f)
            )
        }
    }
}

/** 전체 화면 확대 창: 한 손가락 이동, 두 손가락 확대·이동. 단계를 누르면 같은 단계 창이 열림 */
@Composable
private fun FlowZoomDialog(
    chart: FlowChart, ownerLabel: (FlowStep) -> FlowOwner?, ownerIdOf: (FlowStep) -> String?, unreadDoneIds: Set<String>,
    title: String, stamp: String,
    onOpen: (String) -> Unit, onLongPress: (String) -> Unit, onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // 처음엔 원래 크기 그림이 화면 폭에 들어가게
            val natW = remember(chart) { flowNaturalWidth(chart.columns().size, LANE, FULL.maxW, FULL.gapX) }
            val fit = ((androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp - 8f) / natW).coerceAtMost(1f)
            var scale by remember { mutableStateOf(fit) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            Column {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (stamp.isNotEmpty()) Text("최종 수정 $stamp", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { scale = fit; offset = Offset.Zero }) { Text("원래대로", fontSize = 12.sp) }
                    TextButton(onClick = onDismiss) { Text("닫기", fontSize = 12.sp) }
                }
                Text("두 손가락으로 확대·이동, 한 손가락으로 끌어 이동", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
                // 범례: 작은 보기에는 자리를 쓰지 않고 확대 창에서만 보임
                Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                    listOf(FlowStatus.WAITING, FlowStatus.RUNNING, FlowStatus.DONE, FlowStatus.ATTENTION).forEach { st ->
                        val (text, c) = statusStyle(st)
                        Text(text, fontSize = 10.sp, color = c, modifier = Modifier.padding(end = 10.dp))
                    }
                }
                Text("'? 질문 대기'는 서브 세션이 질문에 답을 기다리는 중(단계는 ! 확인 필요). 날짜 - 는 수정 기록 없음", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
                Box(
                    modifier = Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val next = (scale * zoom).coerceIn(minOf(0.6f, fit), 4f)
                            offset = (offset - centroid) * (next / scale) + centroid + pan
                            scale = next
                        }
                    }
                ) {
                    // 작은 보기와 같은 나무 배치를 원래 크기(날짜 포함)로 그리고 배율만 곱함
                    FlowGraph(
                        chart, ownerLabel, ownerIdOf, unreadDoneIds, focusId = null, capped = false,
                        modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).graphicsLayer(
                            scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y,
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        ),
                        onLongPress = onLongPress,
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
    onToggleArchive: () -> Unit = {},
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
                if (step.status() == FlowStatus.DONE || step.archived) {
                    TextButton(onClick = onToggleArchive) {
                        Text(if (step.archived) "보관 해제 (흐름도에 다시 표시)" else "완료 보관 (흐름도에서 접기)", fontSize = 12.sp)
                    }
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

/** 폴더 내 '!' 오류 서브가 1개 이상일 때 흐름도 아래에 띄우는 1줄 경고 배너 */
@Composable
internal fun FolderErrorBanner(
    errorCount: Int,
    onRetryAll: () -> Unit,
    onDismissAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (errorCount <= 0) return
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "! 오류 서브 ${errorCount}개",
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                modifier = Modifier.clickable { onRetryAll() }
            ) {
                Text(
                    text = "모두 재시도",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(5.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                modifier = Modifier.clickable { onDismissAll() }
            ) {
                Text(
                    text = "모두 ! 해제",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}
