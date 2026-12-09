package com.mbta.app.ui

import androidx.compose.ui.graphics.Color
import com.mbta.app.model.FlowStep
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 흐름 차트 배치 계산 (화면과 무관한 순수 함수). 길이 단위는 dp */

/** 한 열(같은 깊이)에 세로로 쌓는 단계의 최대 개수. 넘으면 오른쪽 열로 보냄 */
internal const val FLOW_MAX_STACK = 3

/** 화면 열 하나: 같은 깊이 [group] 의 [sub] 번째 조각 */
private data class FlowDisp(val steps: List<FlowStep>, val group: Int, val sub: Int, val subs: Int)

private fun flowDisp(columns: List<List<FlowStep>>, maxStack: Int): List<FlowDisp> =
    columns.flatMapIndexed { g, c -> c.chunked(maxStack).let { ch -> ch.mapIndexed { j, st -> FlowDisp(st, g, j, ch.size) } } }

/** 쌓기 제한을 적용한 화면 열 개수 */
internal fun flowDisplayCount(columns: List<List<FlowStep>>, maxStack: Int = FLOW_MAX_STACK): Int = flowDisp(columns, maxStack).size

/** [sub]/[subs]: 줄 안에서 같은 깊이가 옆으로 나뉜 조각 번호·개수(나뉘지 않으면 0/1) */
internal data class FlowPlace(val band: Int, val col: Int, val row: Int, val colSize: Int, val sub: Int = 0, val subs: Int = 1)

/** [split]: 나뉜 깊이가 하나라도 있음(위·아래에 선이 지날 여백이 필요) */
internal data class FlowLayout(val places: Map<String, FlowPlace>, val perBand: Int, val bandRows: List<Int>, val split: Boolean = false)

/** 폭 [usable] 안에 한 줄(밴드)로 놓을 수 있는 칸 수. 최소 1, 최대 [columnCount] */
internal fun flowPerBand(columnCount: Int, usable: Float, minW: Float, gap: Float): Int {
    if (columnCount <= 0) return 1
    return ((usable + gap) / (minW + gap)).toInt().coerceIn(1, columnCount)
}

/** 열을 [maxStack] 개씩 쌓도록 나눈 뒤 [perBand] 개씩 끊어 줄(밴드)로 놓음. 한 열 안의 단계는 세로로 쌓음 */
internal fun flowLayout(columns: List<List<FlowStep>>, perBand: Int, maxStack: Int = FLOW_MAX_STACK): FlowLayout {
    val k = perBand.coerceAtLeast(1)
    val places = mutableMapOf<String, FlowPlace>()
    var split = false
    val bandRows = flowDisp(columns, maxStack).chunked(k).mapIndexed { band, cols ->
        cols.forEachIndexed { c, d ->
            val inBand = cols.filter { it.group == d.group }
            val subs = inBand.size
            val sub = inBand.indexOf(d)
            if (subs > 1) split = true
            d.steps.forEachIndexed { r, st -> places[st.id] = FlowPlace(band, c, r, d.steps.size, sub, subs) }
        }
        cols.maxOf { it.steps.size }
    }
    return FlowLayout(places, k, bandRows, split)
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

/** 나뉜 깊이가 있으면 위·아래에 [gapY] 의 절반씩 선 길 여백을 더한 높이 */
internal fun flowHeight(layout: FlowLayout, nodeH: Float, gapY: Float, bandGap: Float): Float =
    flowTotalHeight(layout.bandRows, nodeH, gapY, bandGap) + if (layout.split) gapY else 0f

/** 배치 좌표 계산에 쓰는 치수 (dp). [pad]: 맨 위 여백 */
internal data class FlowGeom(
    val nodeW: Float, val nodeH: Float, val gapX: Float, val gapY: Float, val bandGap: Float,
    val lane: Float, val pad: Float, val bandTops: List<Float>, val bandRows: List<Int>
) {
    fun x(p: FlowPlace) = lane + p.col * (nodeW + gapX)
    /** 나뉜 깊이는 위부터 쌓아 줄 칸을 맞추고, 아니면 줄 안에서 가운데 */
    fun y(p: FlowPlace) = bandTops[p.band] + pad +
        (if (p.subs > 1) p.row.toFloat() else p.row + (bandRows[p.band] - p.colSize) / 2f) * (nodeH + gapY)
    fun midY(p: FlowPlace) = y(p) + nodeH / 2
}

/**
 * 앞 단계 [from] → 뒤 단계 [to] 연결선의 꺾임 좌표(dp). 시작은 [from] 오른쪽 가장자리, 끝은 [to] 왼쪽 가장자리.
 * 같은 깊이가 옆으로 나뉜 경우 사이 열의 노드를 가로지르지 않고 칸 사이 길(행 사이 틈)로 지남
 */
internal fun flowRoute(g: FlowGeom, from: FlowPlace, to: FlowPlace): List<Pair<Float, Float>> {
    val sx = g.x(from) + g.nodeW; val sy = g.midY(from)
    val ex = g.x(to); val ey = g.midY(to)
    val x1 = sx + g.gapX / 2
    val midX = ex - g.gapX / 2
    if (from.band != to.band) {
        val rows = g.bandRows[from.band]
        val gapY = g.bandTops[from.band] + g.pad + rows * g.nodeH + (rows - 1) * g.gapY + g.bandGap / 2
        return listOf(sx to sy, x1 to sy, x1 to gapY, midX to gapY, midX to ey, ex to ey)
    }
    val moreRight = from.subs - 1 - from.sub
    val xg = if (moreRight > 0) x1 + moreRight * (g.nodeW + g.gapX) else x1
    val yA = if (moreRight > 0) g.y(from) + g.nodeH + g.gapY / 2 else sy
    val yB = if (to.sub > 0) g.y(to) - g.gapY / 2 else ey
    return listOf(sx to sy, x1 to sy, x1 to yA, xg to yA, xg to yB, midX to yB, midX to ey, ex to ey)
}

/** 노드 폭: 줄 안의 칸 수 [k] 로 [usable] 을 나누되 [maxW] 를 넘지 않음 */
internal fun flowNodeWidth(usable: Float, lane: Float, gap: Float, k: Int, maxW: Float): Float =
    minOf(maxW, (usable - 2 * lane - (k - 1) * gap) / k.coerceAtLeast(1))

/**
 * 높이 상한 [maxH] 안에 맞추는 배율(<= 1). 노드 크기·간격은 배율만큼 줄고, 줄어든 폭 기준으로 줄 수를 다시 계산함.
 * 이미 들어가면 1, [minScale] 에서도 못 들어가면 [minScale] (그때만 스크롤)
 */
internal fun flowFitScale(
    columns: List<List<FlowStep>>, usable: Float, lane: Float,
    minW: Float, nodeH: Float, gapX: Float, gapY: Float, bandGap: Float,
    maxH: Float, minScale: Float, pad: Float = 4f
): Float {
    if (columns.isEmpty()) return 1f
    var s = 1f
    while (s > minScale) {
        val k = flowPerBand(flowDisplayCount(columns), usable - 2 * lane, minW * s, gapX * s)
        if (flowHeight(flowLayout(columns, k), nodeH * s, gapY * s, bandGap * s) + pad <= maxH) return s
        s = Math.round((s - 0.01f) * 100f) / 100f
    }
    return minScale
}

/** 작은 보기·확대 창이 함께 쓰는 배치 결과 (논리 좌표 dp). 확대는 이 그림을 균일 배율로 키울 뿐 */
internal data class FlowPlan(val scale: Float, val layout: FlowLayout, val geom: FlowGeom, val totalH: Float, val nodeW: Float)

/** 폭 [usable] 에서 한 번만 계산하는 배치. 배율·열·줄바꿈·좌표가 모두 여기서 정해짐 */
internal fun flowPlan(
    columns: List<List<FlowStep>>, usable: Float, lane: Float,
    minW: Float, maxW: Float, nodeH: Float, gapX: Float, gapY: Float, bandGap: Float, maxH: Float, minScale: Float
): FlowPlan {
    val sc = flowFitScale(columns, usable, lane, minW, nodeH, gapX, gapY, bandGap, maxH, minScale)
    val perBand = flowPerBand(flowDisplayCount(columns), usable - 2 * lane, minW * sc, gapX * sc)
    val layout = flowLayout(columns, perBand)
    val nodeW = flowNodeWidth(usable, lane, gapX * sc, flowDisplayCount(columns).coerceAtMost(perBand), maxW * sc)
    val tops = flowBandTops(layout.bandRows, nodeH * sc, gapY * sc, bandGap * sc)
    val geom = FlowGeom(nodeW, nodeH * sc, gapX * sc, gapY * sc, bandGap * sc, lane, if (layout.split) gapY * sc / 2 else 0f, tops, layout.bandRows)
    return FlowPlan(sc, layout, geom, flowHeight(layout, nodeH * sc, gapY * sc, bandGap * sc), nodeW)
}

/** 차트 머리글의 최종 수정 시각. 값이 없으면(예전 저장분) 빈 글 */
internal fun formatFlowTime(ms: Long, zone: TimeZone = TimeZone.getDefault()): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).apply { timeZone = zone }.format(Date(ms))
}

/** 연결선 색: 밝은 테마(배경 밝기 > 0.5)는 테마 본문색, 다크 테마는 흰색 */
internal fun flowLineColor(backgroundLuminance: Float, onBackground: Color): Color =
    if (backgroundLuminance > 0.5f) onBackground else Color.White
