package com.mbta.app.ui

import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowNewStep
import com.mbta.app.model.FlowPatch
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowLayoutTest {
    private fun chain(n: Int): FlowChart = FlowChart().apply(FlowPatch(add = (1..n).map { FlowNewStep("s$it", "단계 $it", if (it == 1) emptyList() else listOf("s${it - 1}")) }))

    // 작은 보기 값 (FlowChartPanel 의 SMALL 과 같게 유지)
    private val minW = 50f; private val maxW = 130f; private val nodeH = 44f; private val gapX = 6f; private val gapY = 4f; private val bandGap = 8f
    private val lane = 3f
    private val maxHeight = 320f

    private fun fit(chart: FlowChart, usable: Float): Triple<FlowLayout, Float, Float> {
        val cols = chart.columns()
        val perBand = flowPerBand(cols.size, usable - 2 * lane, minW, gapX)
        val layout = flowLayout(cols, perBand)
        return Triple(layout, flowNodeWidth(usable, lane, gapX, perBand.coerceAtMost(cols.size), maxW), flowTotalHeight(layout.bandRows, nodeH, gapY, bandGap))
    }

    @Test
    fun `폭에 들어가는 칸 수는 최소 1 최대 칸 개수다`() {
        assertEquals(6, flowPerBand(12, 348f, minW, gapX))
        assertEquals(3, flowPerBand(3, 348f, minW, gapX))
        assertEquals(1, flowPerBand(12, 40f, minW, gapX))
        assertEquals(1, flowPerBand(0, 348f, minW, gapX))
    }

    @Test
    fun `6단계는 일반 세로 화면에서 한 줄에 읽을 수 있는 폭으로 다 들어간다`() {
        val (layout, w, h) = fit(chain(6), 354f)
        assertEquals(1, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= 50f)
        assertEquals(nodeH, h, 0.01f)
    }

    @Test
    fun `12단계는 세로 화면에서 두 줄이고 높이 상한 안에 들어간다`() {
        val (layout, w, h) = fit(chain(12), 354f)
        assertEquals(12, layout.places.size)
        assertEquals(2, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= 50f)
        assertTrue("높이 $h", h < maxHeight)
    }

    @Test
    fun `좁은 폭에서도 12단계는 모든 단계를 놓고 높이 상한 안이다`() {
        val (layout, w, h) = fit(chain(12), 280f)
        assertEquals(12, layout.places.size)
        assertEquals(3, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= 50f)
        assertTrue("높이 $h", h < maxHeight)
    }

    @Test
    fun `가로 화면은 12단계도 한 줄이다`() {
        val (layout, w, _) = fit(chain(12), 760f)
        assertEquals(1, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= 50f)
    }

    @Test
    fun `단계가 1개나 2개뿐이면 한 줄이고 노드 폭은 최대 폭을 넘지 않는다`() {
        for (n in 1..2) {
            val (layout, w, h) = fit(chain(n), 354f)
            assertEquals(1, layout.bandRows.size)
            assertEquals(maxW, w, 0.01f)
            assertEquals(nodeH, h, 0.01f)
        }
    }

    @Test
    fun `나란한 단계는 한 칸에 세로로 쌓이고 높이에 반영된다`() {
        val chart = FlowChart().apply(FlowPatch(add = listOf(
            FlowNewStep("a", "가"), FlowNewStep("b", "나", listOf("a")), FlowNewStep("c", "다", listOf("a")), FlowNewStep("d", "라", listOf("b", "c"))
        )))
        val (layout, _, h) = fit(chart, 354f)
        assertEquals(listOf(2), layout.bandRows)
        assertEquals(2, layout.places.getValue("b").colSize)
        assertEquals(2 * nodeH + gapY, h, 0.01f)
    }

    @Test
    fun `줄 사이 간격이 높이에 더해진다`() {
        assertEquals(listOf(0f, nodeH + bandGap), flowBandTops(listOf(1, 1), nodeH, gapY, bandGap))
        assertEquals(2 * nodeH + bandGap, flowTotalHeight(listOf(1, 1), nodeH, gapY, bandGap), 0.01f)
        assertEquals(0f, flowTotalHeight(emptyList(), nodeH, gapY, bandGap), 0.01f)
    }

    @Test
    fun `노드 폭은 칸 수로 나누되 최대 폭을 넘지 않는다`() {
        assertEquals(130f, flowNodeWidth(340f, 3f, 6f, 2, 130f), 0.01f)
        assertEquals((340f - 6f - 18f) / 4, flowNodeWidth(340f, 3f, 6f, 4, 130f), 0.01f)
    }

    @Test
    fun `수정 시각은 월 일 시 분으로 쓰고 값이 없으면 숨긴다`() {
        val seoul = TimeZone.getTimeZone("Asia/Seoul")
        assertEquals("", formatFlowTime(0L, seoul))
        assertEquals("12-09 14:32", formatFlowTime(java.time.ZonedDateTime.of(2026, 12, 9, 14, 32, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli(), seoul))
    }
}
