package com.mbta.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.mbta.app.network.WorkspaceClient
import com.mbta.app.network.WikiGraph
import com.mbta.app.network.WikiGraphNode
import com.mbta.app.network.WikiHit
import com.mbta.app.network.WikiLine
import com.mbta.app.network.WikiPage
import com.mbta.app.network.WikiPageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 위키 읽기 전용 화면: 검색, 페이지 목록, 관계도(옵시디언 스타일 그래프), 페이지(끝난 사실은 취소선), 연결·역링크로 이동 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WikiDialog(onDismiss: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") } // git 백업 실패, UTF-8 이 아닌 페이지
    var pages by remember { mutableStateOf<List<WikiPageInfo>>(emptyList()) }
    var graph by remember { mutableStateOf<WikiGraph?>(null) }
    var graphLoading by remember { mutableStateOf(false) }
    var graphError by remember { mutableStateOf<String?>(null) }
    var activeTab by remember { mutableIntStateOf(0) } // 0: 목록, 1: 관계도
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<WikiHit>>(emptyList()) }
    var page by remember { mutableStateOf<WikiPage?>(null) }
    var pageLoading by remember { mutableStateOf(false) }
    // 지나온 페이지 (뒤로 가기용)
    val trail = remember { mutableStateListOf<String>() }
    var openName by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val loaded = WorkspaceClient.wikiPages()
        pages = loaded.orEmpty()
        error = if (loaded == null) "위키를 읽지 못했습니다. ${com.mbta.app.terminal.WikiLocal.NEEDS_PYTHON}" else null
        val broken = pages.filter { it.broken }.joinToString { it.name }
        notice = listOf(WorkspaceClient.wikiSyncFailure, if (broken.isEmpty()) "" else "UTF-8 이 아닌 페이지: $broken")
            .filter { it.isNotEmpty() }.joinToString("\n")
    }
    LaunchedEffect(activeTab, error) {
        if (activeTab == 1 && error == null && graph == null && !graphLoading) {
            graphLoading = true
            graphError = null
            val loaded = WorkspaceClient.wikiGraph()
            graph = loaded
            if (loaded == null) {
                graphError = "관계도 데이터를 불러오지 못했습니다."
            }
            graphLoading = false
        }
    }
    LaunchedEffect(query) {
        if (query.isBlank()) { hits = emptyList(); return@LaunchedEffect }
        delay(300)
        hits = WorkspaceClient.wikiSearch(query).orEmpty()
    }
    LaunchedEffect(openName) {
        val name = openName ?: run { page = null; pageLoading = false; return@LaunchedEffect }
        page = null
        pageLoading = true
        val loaded = WorkspaceClient.wikiPage(name)
        page = loaded
        pageLoading = false
        if (loaded == null) error = "'$name' 페이지가 없습니다"
    }

    fun open(name: String) {
        openName?.let { trail.add(it) }
        error = null
        openName = name
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.94f),
        title = { Text(openName ?: "위키", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                val current = page
                if (openName != null && pageLoading) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                } else if (openName != null && current != null) {
                    PageView(current, onOpen = ::open)
                } else if (openName == null) {
                    TabRow(selectedTabIndex = activeTab) {
                        Tab(
                            selected = activeTab == 0,
                            onClick = { activeTab = 0 },
                            text = { Text("목록", fontSize = 13.sp) }
                        )
                        Tab(
                            selected = activeTab == 1,
                            onClick = { activeTab = 1 },
                            text = { Text("관계도", fontSize = 13.sp) }
                        )
                    }
                    if (activeTab == 0) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("검색", fontSize = 13.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                            if (query.isNotBlank()) {
                                if (hits.isEmpty()) item { Text("일치하는 사실이 없습니다", fontSize = 12.sp) }
                                items(hits) { h ->
                                    Column(Modifier.fillMaxWidth().clickable(enabled = !h.raw) { open(h.page) }.padding(vertical = 6.dp)) {
                                        Text(if (h.raw) "원문 · ${h.page}" else h.page, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        Text(
                                            h.line.replace("~~", ""), fontSize = 12.sp,
                                            color = if (h.ended) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                            textDecoration = if (h.ended) TextDecoration.LineThrough else null
                                        )
                                    }
                                    HorizontalDivider()
                                }
                            } else {
                                if (notice.isNotEmpty()) item {
                                    Text(notice, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                                }
                                if (pages.isEmpty() && error == null) item { Text("위키가 비어 있습니다", fontSize = 12.sp) }
                                items(pages) { p ->
                                    Row(
                                        Modifier.fillMaxWidth().clickable { open(p.name) }.padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(p.name, fontSize = 13.sp)
                                        Text(
                                            if (p.broken) "UTF-8 아님"
                                            else if (p.current == 0 && p.ended == 0) "문서"
                                            else "사실 ${p.current}" + if (p.ended > 0) " · 끝남 ${p.ended}" else "",
                                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    } else {
                        when {
                            graphLoading -> {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(360.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                }
                            }
                            graphError != null -> {
                                Text(graphError!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                            graph == null || graph!!.nodes.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(260.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("표시할 위키 문서가 없습니다", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            else -> {
                                WikiGraphView(
                                    graph = graph!!,
                                    onOpenPage = { name -> open(name) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
        dismissButton = if (openName != null) {
            {
                TextButton(onClick = {
                    error = null
                    openName = trail.removeLastOrNull()
                }) { Text("뒤로") }
            }
        } else null
    )
}

private val GraphMissingColor = Color(0xFF64748B)
private val GraphGroupPalette = listOf(
    Color(0xFFF472B6),
    Color(0xFF38BDF8),
    Color(0xFFA78BFA),
    Color(0xFFFB923C),
    Color(0xFF2DD4BF)
)

private fun nodeGroupColor(node: WikiGraphNode): Color {
    if (node.missing) return GraphMissingColor
    return when (node.group) {
        "root" -> Color(0xFFF59E0B)
        "projects" -> Color(0xFF818CF8)
        "concepts" -> Color(0xFF34D399)
        else -> {
            val idx = abs(node.group.hashCode()) % GraphGroupPalette.size
            GraphGroupPalette[idx]
        }
    }
}

internal fun nodeBaseRadiusDp(degree: Int): Float = (3.5f + min(degree, 12) * 0.45f)

internal fun computeForceLayout(graph: WikiGraph): Map<String, Offset> {
    val nodes = graph.nodes
    val n = nodes.size
    if (n == 0) return emptyMap()
    if (n == 1) return mapOf(nodes[0].id to Offset.Zero)

    val idToIdx = HashMap<String, Int>(n * 2)
    nodes.forEachIndexed { idx, node -> idToIdx[node.id] = idx }

    val xs = FloatArray(n)
    val ys = FloatArray(n)
    val goldenAngle = 2.3999632f
    for (i in 0 until n) {
        val r = sqrt((i + 1f) / n.toFloat()) * 1.45f
        val theta = i * goldenAngle
        xs[i] = cos(theta) * r
        ys[i] = sin(theta) * r
    }

    val edgeU = IntArray(graph.edges.size)
    val edgeV = IntArray(graph.edges.size)
    val deg = IntArray(n)
    var edgeCount = 0
    for (e in graph.edges) {
        val u = idToIdx[e.source]
        val v = idToIdx[e.target]
        if (u != null && v != null && u != v) {
            edgeU[edgeCount] = u
            edgeV[edgeCount] = v
            deg[u]++
            deg[v]++
            edgeCount++
        }
    }

    val dx = FloatArray(n)
    val dy = FloatArray(n)
    val idealDist = sqrt(9.0f / n.toFloat()) * 1.15f
    val minSep = idealDist * 0.78f
    val iterations = if (n > 150) 90 else 160
    var temp = 0.85f

    for (iter in 0 until iterations) {
        dx.fill(0f)
        dy.fill(0f)

        // 반발력 (충분한 간격 확보 + 근접 시 추가 밀어내기)
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val vx = xs[i] - xs[j]
                val vy = ys[i] - ys[j]
                val dist = max(0.015f, hypot(vx, vy))
                var force = (idealDist * idealDist * 1.6f) / dist
                if (dist < minSep) {
                    force += (minSep - dist) * 2.5f
                }
                val fx = (vx / dist) * force
                val fy = (vy / dist) * force
                dx[i] += fx
                dy[i] += fy
                dx[j] -= fx
                dy[j] -= fy
            }
        }

        // 목표 엣지 길이 기반 스프링 (길면 당기고 너무 짧으면 살짝 밀어 선 길이 확보)
        for (e in 0 until edgeCount) {
            val u = edgeU[e]
            val v = edgeV[e]
            val vx = xs[u] - xs[v]
            val vy = ys[u] - ys[v]
            val dist = max(0.015f, hypot(vx, vy))
            val force = if (dist > idealDist) {
                (dist - idealDist) * 0.55f
            } else {
                -(idealDist - dist) * 0.35f
            }
            val fx = (vx / dist) * force
            val fy = (vy / dist) * force
            dx[u] -= fx
            dy[u] -= fy
            dx[v] += fx
            dy[v] += fy
        }

        // 중앙 중력 (고립 노드가 멀리 밀려 정규화 스케일을 축소시키지 않도록 차등 적용)
        for (i in 0 until n) {
            val gravity = if (deg[i] == 0) 0.45f else 0.06f
            dx[i] -= xs[i] * gravity
            dy[i] -= ys[i] * gravity
        }

        for (i in 0 until n) {
            val disp = hypot(dx[i], dy[i])
            if (disp > 0.0001f) {
                val step = min(disp, temp)
                xs[i] += (dx[i] / disp) * step
                ys[i] += (dy[i] / disp) * step
            }
        }
        temp *= 0.965f
    }

    var sumX = 0f
    var sumY = 0f
    for (i in 0 until n) {
        sumX += xs[i]
        sumY += ys[i]
    }
    val cx = sumX / n
    val cy = sumY / n
    var maxSpan = 0.001f
    for (i in 0 until n) {
        xs[i] -= cx
        ys[i] -= cy
        maxSpan = max(maxSpan, max(abs(xs[i]), abs(ys[i])))
    }

    val out = HashMap<String, Offset>(n * 2)
    val norm = 0.94f / maxSpan
    for (i in 0 until n) {
        out[nodes[i].id] = Offset(xs[i] * norm, ys[i] * norm)
    }
    return out
}

internal fun graphToScreen(
    normPos: Offset,
    width: Float,
    height: Float,
    scale: Float,
    pan: Offset
): Offset {
    val base = min(width, height) * 0.45f
    return Offset(
        x = width / 2f + normPos.x * base * scale + pan.x,
        y = height / 2f + normPos.y * base * scale + pan.y
    )
}

@Composable
private fun WikiGraphView(
    graph: WikiGraph,
    onOpenPage: (String) -> Unit
) {
    var positions by remember(graph) { mutableStateOf<Map<String, Offset>>(emptyMap()) }
    var scale by remember(graph) { mutableFloatStateOf(1f) }
    var pan by remember(graph) { mutableStateOf(Offset.Zero) }
    var selectedId by remember(graph) { mutableStateOf<String?>(null) }

    LaunchedEffect(graph) {
        positions = withContext(Dispatchers.Default) { computeForceLayout(graph) }
    }

    val adjacency = remember(graph) {
        val map = HashMap<String, MutableSet<String>>()
        for (e in graph.edges) {
            map.getOrPut(e.source) { mutableSetOf() }.add(e.target)
            map.getOrPut(e.target) { mutableSetOf() }.add(e.source)
        }
        map
    }
    val nodesById = remember(graph) { graph.nodes.associateBy { it.id } }
    val selectedNode = selectedId?.let { nodesById[it] }
    val selectedNeighbors = remember(selectedId, adjacency) {
        selectedId?.let { adjacency[it] } ?: emptySet()
    }
    val density = LocalDensity.current
    val labelPaint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = with(density) { 10.sp.toPx() }
            typeface = Typeface.DEFAULT_BOLD
        }
    }

    val graphBg = MaterialTheme.colorScheme.surfaceContainerLowest
    val graphBorder = MaterialTheme.colorScheme.outlineVariant
    val graphEdge = MaterialTheme.colorScheme.outline
    val graphEdgeHighlight = MaterialTheme.colorScheme.primary
    val graphOverlayBg = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f)
    val graphOnSurface = MaterialTheme.colorScheme.onSurface
    val graphOnSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(graphBg)
                .border(1.dp, graphBorder, RoundedCornerShape(12.dp))
                .pointerInput(graph) {
                    detectTransformGestures { centroid, panChange, zoomChange, _ ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        if (w <= 0f || h <= 0f) return@detectTransformGestures
                        val newScale = (scale * zoomChange).coerceIn(0.35f, 4.5f)
                        val ratio = newScale / scale
                        val center = Offset(w / 2f, h / 2f)
                        val deltaCenter = center - centroid
                        pan = (pan + deltaCenter) * ratio - deltaCenter + panChange
                        scale = newScale
                    }
                }
                .pointerInput(graph, positions) {
                    detectTapGestures { tap ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        if (positions.isEmpty() || w <= 0f || h <= 0f) return@detectTapGestures
                        val touchMinPx = 26.dp.toPx()
                        var bestId: String? = null
                        var bestDist = Float.MAX_VALUE
                        for (node in graph.nodes) {
                            val norm = positions[node.id] ?: continue
                            val p = graphToScreen(norm, w, h, scale, pan)
                            val radiusPx = nodeBaseRadiusDp(node.degree).dp.toPx() * scale.coerceIn(0.75f, 1.45f)
                            val hitR = max(radiusPx + 10.dp.toPx(), touchMinPx)
                            val d = hypot(tap.x - p.x, tap.y - p.y)
                            if (d <= hitR && d < bestDist) {
                                bestDist = d
                                bestId = node.id
                            }
                        }
                        selectedId = bestId
                    }
                }
        ) {
            if (positions.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = MaterialTheme.colorScheme.primary)
                }
            } else {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val hasSelection = selectedId != null
                    val w = size.width
                    val h = size.height

                    // 1. 간선 그리기
                    for (edge in graph.edges) {
                        val p1 = positions[edge.source]?.let { graphToScreen(it, w, h, scale, pan) } ?: continue
                        val p2 = positions[edge.target]?.let { graphToScreen(it, w, h, scale, pan) } ?: continue
                        val isHighlighted = hasSelection && (edge.source == selectedId || edge.target == selectedId)
                        val strokeColor = when {
                            isHighlighted -> graphEdgeHighlight.copy(alpha = 0.9f)
                            hasSelection -> graphEdge.copy(alpha = 0.14f)
                            else -> graphEdge.copy(alpha = 0.45f)
                        }
                        val strokeWidth = if (isHighlighted) 2.dp.toPx() else 1.dp.toPx()
                        drawLine(
                            color = strokeColor,
                            start = p1,
                            end = p2,
                            strokeWidth = strokeWidth,
                            cap = StrokeCap.Round
                        )
                    }

                    // 2. 노드 및 라벨 그리기
                    val showAllLabels = graph.nodes.size <= 24 || scale >= 1.15f
                    for (node in graph.nodes) {
                        val norm = positions[node.id] ?: continue
                        val pos = graphToScreen(norm, w, h, scale, pan)
                        val isSelected = node.id == selectedId
                        val isNeighbor = node.id in selectedNeighbors
                        val alpha = when {
                            !hasSelection -> 1f
                            isSelected || isNeighbor -> 1f
                            else -> 0.22f
                        }
                        val radiusPx = nodeBaseRadiusDp(node.degree).dp.toPx() * scale.coerceIn(0.75f, 1.45f)
                        val baseColor = nodeGroupColor(node)

                        if (isSelected) {
                            drawCircle(
                                color = graphOnSurface.copy(alpha = 0.25f),
                                radius = radiusPx + 4.5.dp.toPx(),
                                center = pos
                            )
                            drawCircle(
                                color = graphOnSurface.copy(alpha = 0.9f),
                                radius = radiusPx + 2.dp.toPx(),
                                center = pos,
                                style = Stroke(width = 1.6.dp.toPx())
                            )
                        }

                        if (node.missing) {
                            drawCircle(
                                color = graphBg,
                                radius = radiusPx,
                                center = pos
                            )
                            drawCircle(
                                color = baseColor.copy(alpha = alpha),
                                radius = radiusPx,
                                center = pos,
                                style = Stroke(width = 1.5.dp.toPx())
                            )
                        } else {
                            drawCircle(
                                color = baseColor.copy(alpha = alpha),
                                radius = radiusPx,
                                center = pos
                            )
                        }

                        val shouldLabel = isSelected || isNeighbor || (!hasSelection && (showAllLabels || node.degree >= 2))
                        if (shouldLabel) {
                            val shortTitle = node.name.substringAfterLast('/')
                            val label = if (shortTitle.length > 16) shortTitle.take(15) + "…" else shortTitle
                            labelPaint.color = when {
                                isSelected -> graphOnSurface.toArgb()
                                isNeighbor -> graphOnSurface.copy(alpha = 0.92f).toArgb()
                                node.missing -> graphOnSurfaceVariant.copy(alpha = alpha * 0.8f).toArgb()
                                else -> graphOnSurfaceVariant.copy(alpha = alpha * 0.9f).toArgb()
                            }
                            drawContext.canvas.nativeCanvas.drawText(
                                label,
                                pos.x,
                                pos.y + radiusPx + 11.dp.toPx(),
                                labelPaint
                            )
                        }
                    }
                }
            }

            // 좌상단 통계 배지
            Surface(
                color = graphOverlayBg,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            ) {
                Text(
                    "문서 ${graph.nodes.count { !it.missing }} · 연결 ${graph.edges.size}",
                    fontSize = 10.sp,
                    color = graphOnSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            // 우상단 초기화 버튼
            Surface(
                color = graphOverlayBg,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clickable {
                        scale = 1f
                        pan = Offset.Zero
                        selectedId = null
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "초기화",
                        tint = graphOnSurface,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("초기화", fontSize = 10.sp, color = graphOnSurface)
                }
            }
        }

        // 하단 미니 카드 (노드 선택 시) 또는 간단한 안내/범례
        if (selectedNode != null) {
            Surface(
                tonalElevation = 2.dp,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(nodeGroupColor(selectedNode))
                            )
                            Text(
                                selectedNode.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            buildString {
                                append(selectedNode.name)
                                append(" · 연결 ${selectedNode.degree}")
                                if (selectedNode.missing) append(" · 미작성")
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { onOpenPage(selectedNode.name) },
                        enabled = !selectedNode.missing
                    ) {
                        Text(if (selectedNode.missing) "미작성" else "열기", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PageView(page: WikiPage, onOpen: (String) -> Unit) {
    LazyColumn(modifier = Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(page.lines) { line -> WikiLineRow(line) }
        if (page.links.isNotEmpty()) item { LinkRow("연결", page.links, onOpen) }
        if (page.backlinks.isNotEmpty()) item { LinkRow("역링크", page.backlinks, onOpen) }
    }
}

@Composable
private fun WikiLineRow(line: WikiLine) {
    if (line.id.isBlank()) {
        Text(line.text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val ended = line.end.isNotBlank()
    Column {
        Text(
            "${line.id} ${line.text}", fontSize = 13.sp,
            color = if (ended) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            textDecoration = if (ended) TextDecoration.LineThrough else null
        )
        Text(
            "출처: ${line.source} · ${line.start}~${line.end}" + if (line.by.isNotBlank()) " · 대체 ${line.by}" else "",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (line.relation.isNotBlank()) {
            Text(
                "관계: ${line.relation}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkRow(label: String, names: List<String>, onOpen: (String) -> Unit) {
    Column {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEach { n -> AssistChip(onClick = { onOpen(n) }, label = { Text(n, fontSize = 12.sp) }) }
        }
    }
}
