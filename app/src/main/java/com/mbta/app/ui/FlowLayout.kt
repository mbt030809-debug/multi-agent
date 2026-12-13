package com.mbta.app.ui

import androidx.compose.ui.graphics.Color
import com.mbta.app.model.AiConnection
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 흐름 차트 배치 계산 (화면과 무관한 순수 함수). 길이 단위는 dp */

/** [sub]/[subs]: 예전 줄바꿈 배치의 조각 번호(지금은 늘 0/1) */
internal data class FlowPlace(val band: Int, val col: Int, val row: Int, val colSize: Int, val sub: Int = 0, val subs: Int = 1)

/** [perBand]: 칸(깊이) 수, [bandRows]: 줄 수 한 개(나무 배치는 한 덩어리) */
internal data class FlowLayout(val places: Map<String, FlowPlace>, val perBand: Int, val bandRows: List<Int>, val split: Boolean = false)

/**
 * 손그림 방식 나무 배치. 칸 = 깊이(왼→오). 앞 단계의 첫 뒤 단계는 같은 줄로 이어가고,
 * 나머지 갈래는 그 갈래가 이어질 칸들이 비어 있는 가장 위 아래 줄로 내려감. 합류 단계는 첫 앞 단계를 따라가고 나머지는 선만 이어짐
 */
internal fun flowTreeLayout(columns: List<List<FlowStep>>): FlowLayout {
    val depth = HashMap<String, Int>()
    columns.forEachIndexed { d, c -> c.forEach { depth[it.id] = d } }
    val all = columns.flatten()
    val order = all.withIndex().associate { it.value.id to it.index }
    val parent = all.associate { s -> s.id to s.after.firstOrNull { p -> (depth[p] ?: Int.MAX_VALUE) < depth.getValue(s.id) } }
    val kids = all.groupBy { parent[it.id] }.mapValues { (_, v) -> v.sortedWith(compareBy({ depth.getValue(it.id) }, { order.getValue(it.id) })) }
    fun chainEnd(id: String): Int {
        var k = id
        while (true) k = kids[k]?.firstOrNull()?.id ?: break
        return depth.getValue(k)
    }
    val used = mutableListOf<MutableSet<Int>>()
    fun freeRow(id: String, above: Int): Int {
        val need = depth.getValue(id)..chainEnd(id)
        for (r in above + 1 until used.size) if (need.none { it in used[r] }) return r
        used += mutableSetOf<Int>()
        return used.size - 1
    }
    val row = HashMap<String, Int>()
    fun place(id: String, r: Int) {
        row[id] = r
        used[r].addAll(depth.getValue(id)..chainEnd(id))
        kids[id].orEmpty().forEachIndexed { i, k -> place(k.id, if (i == 0) r else freeRow(k.id, r)) }
    }
    kids[null].orEmpty().forEach { place(it.id, freeRow(it.id, -1)) }
    val rows = used.size.coerceAtLeast(1)
    return FlowLayout(row.mapValues { (id, r) -> FlowPlace(0, depth.getValue(id), r, rows) }, columns.size, listOf(rows))
}

/** 줄(밴드)마다의 위쪽 y. 줄 사이에 [bandGap] */
internal fun flowBandTops(bandRows: List<Int>, nodeH: Float, gapY: Float, bandGap: Float): List<Float> {
    var y = 0f
    return bandRows.map { rows -> y.also { y += rows * nodeH + (rows - 1) * gapY + bandGap } }
}

/** 차트 전체 높이 */
internal fun flowTotalHeight(bandRows: List<Int>, nodeH: Float, gapY: Float, bandGap: Float): Float {
    if (bandRows.isEmpty()) return 0f
    val last = bandRows.last()
    return flowBandTops(bandRows, nodeH, gapY, bandGap).last() + last * nodeH + (last - 1) * gapY
}

/** 맨 위·아래 여백: 선이 노드 가장자리에서 띄워 지날 자리 */
internal fun flowPad(gapY: Float): Float = gapY * 0.625f

/** 차트 높이: 노드 영역 + 위·아래 선 길 여백 */
internal fun flowHeight(layout: FlowLayout, nodeH: Float, gapY: Float, bandGap: Float): Float =
    flowTotalHeight(layout.bandRows, nodeH, gapY, bandGap) + 2 * flowPad(gapY)

/** 배치 좌표 계산에 쓰는 치수 (dp). [pad]: 맨 위 여백 */
internal data class FlowGeom(
    val nodeW: Float, val nodeH: Float, val gapX: Float, val gapY: Float, val bandGap: Float,
    val lane: Float, val pad: Float, val bandTops: List<Float>, val bandRows: List<Int>
) {
    fun x(p: FlowPlace) = lane + p.col * (nodeW + gapX)
    fun y(p: FlowPlace) = bandTops[p.band] + pad + (p.row + (bandRows[p.band] - p.colSize) / 2f) * (nodeH + gapY)
    fun midY(p: FlowPlace) = y(p) + nodeH / 2
}

internal typealias FlowPath = List<Pair<Float, Float>>

private class Seg(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val from: String, val to: String)

/** 서로 다른 관계(앞·뒤 단계가 모두 다름)의 두 선분이 같은 직선 위에서 겹치는가 */
private fun clash(a: Seg, b: Seg): Boolean {
    if (a.from == b.from || a.to == b.to) return false
    val e = 0.01f
    fun len(a1: Float, a2: Float, b1: Float, b2: Float) = minOf(maxOf(a1, a2), maxOf(b1, b2)) - maxOf(minOf(a1, a2), minOf(b1, b2))
    val aV = Math.abs(a.x1 - a.x2) < e; val bV = Math.abs(b.x1 - b.x2) < e
    if (aV && bV && Math.abs(a.x1 - b.x1) < e && len(a.y1, a.y2, b.y1, b.y2) > e) return true
    val aH = Math.abs(a.y1 - a.y2) < e; val bH = Math.abs(b.y1 - b.y2) < e
    return aH && bH && Math.abs(a.y1 - b.y1) < e && len(a.x1, a.x2, b.x1, b.x2) > e
}

private fun segsOf(path: FlowPath, from: String, to: String): List<Seg> =
    path.zipWithNext().map { (p, q) -> Seg(p.first, p.second, q.first, q.second, from, to) }

private fun lengthOf(path: FlowPath): Float = path.zipWithNext().sumOf { (p, q) -> (Math.abs(p.first - q.first) + Math.abs(p.second - q.second)).toDouble() }.toFloat()

/**
 * 앞 단계 → 뒤 단계 연결선 경로(dp 꺾임 좌표). 시작은 앞 단계 오른쪽 가운데, 끝은 뒤 단계 왼쪽 가운데.
 * 칸 사이 틈에는 세로선 통로를 두 줄(틈의 1/3·2/3 지점) 두고, 가로로 길게 가는 선은 노드에서 [FlowGeom.gapY]/2 이상 띄운 틈으로만 지나며,
 * 서로 다른 관계의 선이 같은 선분을 쓰지 않도록 겹침이 적은 통로를 고름(한 앞 단계의 갈래·한 뒤 단계로의 합류는 겹쳐도 됨)
 */
internal fun flowRoutes(g: FlowGeom, places: Map<String, FlowPlace>, edges: List<Pair<String, String>>): Map<Pair<String, String>, FlowPath> {
    val out = LinkedHashMap<Pair<String, String>, FlowPath>()
    val placed = ArrayList<Seg>()
    val clrY = g.gapY / 2
    // 통로 위치(틈에서의 비율). 기본은 1/3·2/3(노드와 gap/3 간격), 겹침을 못 피하면 5줄로 넓힘
    fun fr(ext: Boolean) = if (ext) listOf(0.25f, 1f / 3, 0.5f, 2f / 3, 0.75f) else listOf(1f / 3, 2f / 3)
    fun rightLanes(col: Int, ext: Boolean): List<Float> {
        val base = g.lane + col * (g.nodeW + g.gapX) + g.nodeW
        return fr(ext).map { base + g.gapX * it }
    }
    fun leftLanes(col: Int, ext: Boolean): List<Float> = if (col <= 0) listOf(g.lane / 2) else rightLanes(col - 1, ext)
    for ((a, b) in edges) {
        val f = places[a] ?: continue
        val t = places[b] ?: continue
        val sx = g.x(f) + g.nodeW; val sy = g.midY(f)
        val ex = g.x(t); val ey = g.midY(t)
        val tops = places.values.filter { it.band == f.band && it.col > f.col && it.col < t.col }.map { g.y(it) }
        fun free(y: Float) = tops.all { top -> y <= top - clrY + 0.01f || y >= top + g.nodeH + clrY - 0.01f }
        var best: FlowPath? = null
        for (ext in listOf(false, true)) {
            val ycs: List<Float> = if (f.band != t.band) {
                val rows = g.bandRows[f.band]
                val bottom = g.bandTops[f.band] + g.pad + rows * g.nodeH + (rows - 1) * g.gapY
                fr(ext).map { bottom + g.bandGap * it }
            } else {
                val cand = mutableListOf(sy, ey)
                tops.forEach { cand += it - clrY; cand += it + g.nodeH + clrY }
                cand.filter { it >= 0f && free(it) }.distinct()
            }
            var bestCost = Float.MAX_VALUE
            var bestClash = 0
            for (x1 in rightLanes(f.col, ext)) for (x2 in leftLanes(t.col, ext)) for (yc in ycs.ifEmpty { listOf(sy) }) {
                val path: FlowPath = listOf(sx to sy, x1 to sy, x1 to yc, x2 to yc, x2 to ey, ex to ey)
                val clashes = segsOf(path, a, b).sumOf { s -> placed.count { clash(s, it) } }
                val cost = clashes * 1000f + lengthOf(path)
                if (cost < bestCost) { bestCost = cost; best = path; bestClash = clashes }
            }
            if (bestClash == 0) break
        }
        val path = best ?: listOf(sx to sy, ex to ey)
        placed += segsOf(path, a, b)
        out[a to b] = path
    }
    return out
}

/** 작은 보기·확대 창이 함께 쓰는 배치 결과 (논리 좌표 dp). 확대는 이 그림을 균일 배율로 키울 뿐 */
internal data class FlowPlan(
    val scale: Float, val layout: FlowLayout, val geom: FlowGeom, val totalH: Float, val nodeW: Float,
    val routes: Map<Pair<String, String>, FlowPath>
)

/**
 * 폭 [usable] 에서 한 번만 계산하는 배치. 나무 배치를 그린 뒤 폭 [usable]·높이 [maxH](머리 여백 4dp 포함) 안에 들어가도록
 * 통째로 줄임(아래 한도 없음, 스크롤 없음). 노드 폭은 칸 수로 나눠 [minW]~[maxW]
 */
internal fun flowPlan(
    columns: List<List<FlowStep>>, usable: Float, lane: Float,
    minW: Float, maxW: Float, nodeH: Float, gapX: Float, gapY: Float, bandGap: Float, maxH: Float
): FlowPlan {
    val layout = flowTreeLayout(columns)
    val cols = columns.size.coerceAtLeast(1)
    val w0 = ((usable - 2 * lane - (cols - 1) * gapX) / cols).coerceIn(minW, maxW)
    val natW = flowNaturalWidth(cols, lane, w0, gapX)
    val natH = flowHeight(layout, nodeH, gapY, bandGap)
    val sc = minOf(1f, usable / natW, if (natH > 0f) (maxH - 4f) / natH else 1f)
    val tops = flowBandTops(layout.bandRows, nodeH * sc, gapY * sc, bandGap * sc)
    val geom = FlowGeom(w0 * sc, nodeH * sc, gapX * sc, gapY * sc, bandGap * sc, lane * sc, flowPad(gapY * sc), tops, layout.bandRows)
    val edges = columns.flatten().flatMap { st -> st.after.map { it to st.id } }
    return FlowPlan(sc, layout, geom, flowHeight(layout, nodeH * sc, gapY * sc, bandGap * sc), w0 * sc, flowRoutes(geom, layout.places, edges))
}

/** 차트 머리글의 최종 수정 시각. 값이 없으면(예전 저장분) 빈 글 */
internal fun formatFlowTime(ms: Long, zone: TimeZone = TimeZone.getDefault()): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).apply { timeZone = zone }.format(Date(ms))
}

/** 연결선 색: 밝은 테마(배경 밝기 > 0.5)는 테마 본문색, 다크 테마는 흰색 */
internal fun flowLineColor(backgroundLuminance: Float, onBackground: Color): Color =
    if (backgroundLuminance > 0.5f) onBackground else Color.White

/** 노드 안 제목을 보이는 최대 줄 수. 넘으면 줄임표, 전체 제목은 확대 창·단계 창에서 봄 */
internal const val FLOW_TITLE_LINES = 3

/** 노드 높이: 제목 줄 + 상태 줄 + 날짜 줄([withDate], 모든 노드에 같은 높이로 확보) + 위·아래 여백. 작은 보기는 제목 1줄·날짜 없음, 확대 창은 기본값 */
internal fun flowNodeHeight(titleLines: Int = FLOW_TITLE_LINES, withDate: Boolean = true): Float =
    titleLines * 10f + 10f + (if (withDate) 9f else 0f) + 5f + 2f

/** 줄이기 전 나무 그림의 폭(노드 폭 [nodeW] 고정) */
internal fun flowNaturalWidth(columnCount: Int, lane: Float, nodeW: Float, gapX: Float): Float {
    val c = columnCount.coerceAtLeast(1)
    return 2 * lane + c * nodeW + (c - 1) * gapX
}

/** 노드의 수정 날짜 글: 값이 없으면 '-' (숨기지 않음) */
internal fun flowStampLabel(ms: Long, zone: TimeZone = TimeZone.getDefault()): String = formatFlowTime(ms, zone).ifEmpty { "-" }

/** 단계를 눌렀을 때 열 담당 서브: 마지막 담당 기록(한 단계는 한 서브). 지금은 없는 세션([known] 밖)이면 null */
internal fun flowStepOwner(step: FlowStep, known: Set<String>): String? =
    step.tasks.lastOrNull()?.sessionId?.takeIf { it in known }

/** 단계 노드의 담당 표시. [Sub] 는 담당 서브의 연결(회사 마크)과 AI 모델별 순번([number], 1부터), [Closed] 는 없어진 세션 */
internal sealed interface FlowOwner {
    data class Sub(val connection: AiConnection?, val number: Int = 0) : FlowOwner
    data object Closed : FlowOwner
}

/**
 * 흐름 차트에 등장하는 담당 서브 세션들에게 AI 브랜드(회사 마크)별로 1부터 순번을 매긴다.
 * 같은 서브 세션이 여러 단계를 맡으면 모든 단계에 같은 번호가 부여된다.
 */
internal fun flowOwnerNumbers(
    chart: FlowChart,
    known: Set<String>,
    subs: Map<String, AiConnection?>
): Map<String, Int> {
    val assigned = LinkedHashMap<String, Int>()
    val countByBrand = mutableMapOf<ProviderBrand, Int>()
    for (step in chart.steps) {
        val owner = step.tasks.lastOrNull()?.sessionId ?: continue
        if (owner !in known || owner !in subs) continue
        if (owner in assigned) continue
        val brand = detectProviderBrand(subs[owner])
        val next = (countByBrand[brand] ?: 0) + 1
        countByBrand[brand] = next
        assigned[owner] = next
    }
    return assigned
}

/** 단계 노드에 보일 담당: 마지막 담당 서브의 연결([subs] = 폴더 서브 id → 연결). 담당 없음·폴더 서브 아님은 null, 없어진 세션은 [FlowOwner.Closed] */
internal fun flowOwner(
    step: FlowStep,
    known: Set<String>,
    subs: Map<String, AiConnection?>,
    numbers: Map<String, Int> = emptyMap()
): FlowOwner? {
    val owner = step.tasks.lastOrNull()?.sessionId ?: return null
    if (owner !in known) return FlowOwner.Closed
    if (owner !in subs) return null
    return FlowOwner.Sub(subs[owner], numbers[owner] ?: 0)
}
