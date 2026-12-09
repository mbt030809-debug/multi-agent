package com.mbta.app.ui

import androidx.compose.ui.graphics.Color
import com.mbta.app.model.FlowStep
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 흐름 차트 배치 계산 (화면과 무관한 순수 함수). 길이 단위는 dp */
internal data class FlowPlace(val band: Int, val col: Int, val row: Int, val colSize: Int)

internal data class FlowLayout(val places: Map<String, FlowPlace>, val perBand: Int, val bandRows: List<Int>)

/** 폭 [usable] 안에 한 줄(밴드)로 놓을 수 있는 칸 수. 최소 1, 최대 [columnCount] */
internal fun flowPerBand(columnCount: Int, usable: Float, minW: Float, gap: Float): Int {
    if (columnCount <= 0) return 1
    return ((usable + gap) / (minW + gap)).toInt().coerceIn(1, columnCount)
}

/** 칸을 [perBand] 개씩 끊어 줄(밴드)로 나눠 놓음. 한 칸 안의 단계는 세로로 쌓음 */
internal fun flowLayout(columns: List<List<FlowStep>>, perBand: Int): FlowLayout {
    val k = perBand.coerceAtLeast(1)
    val places = mutableMapOf<String, FlowPlace>()
    val bandRows = columns.chunked(k).mapIndexed { band, cols ->
        cols.forEachIndexed { c, steps -> steps.forEachIndexed { r, s -> places[s.id] = FlowPlace(band, c, r, steps.size) } }
        cols.maxOf { it.size }
    }
    return FlowLayout(places, k, bandRows)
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

/** 노드 폭: 줄 안의 칸 수 [k] 로 [usable] 을 나누되 [maxW] 를 넘지 않음 */
internal fun flowNodeWidth(usable: Float, lane: Float, gap: Float, k: Int, maxW: Float): Float =
    minOf(maxW, (usable - 2 * lane - (k - 1) * gap) / k.coerceAtLeast(1))

/** 차트 머리글의 최종 수정 시각. 값이 없으면(예전 저장분) 빈 글 */
internal fun formatFlowTime(ms: Long, zone: TimeZone = TimeZone.getDefault()): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).apply { timeZone = zone }.format(Date(ms))
}

/** 연결선 색: 밝은 테마(배경 밝기 > 0.5)는 테마 본문색, 다크 테마는 흰색 */
internal fun flowLineColor(backgroundLuminance: Float, onBackground: Color): Color =
    if (backgroundLuminance > 0.5f) onBackground else Color.White
