package com.mbta.app.ui

import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowNewStep
import com.mbta.app.model.FlowPatch
import java.util.TimeZone
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowLayoutTest {
    private fun chain(n: Int): FlowChart = FlowChart().apply(FlowPatch(add = (1..n).map { FlowNewStep("s$it", "단계 $it", if (it == 1) emptyList() else listOf("s${it - 1}")) }))

    // 작은 보기 값 (FlowChartPanel 의 SMALL 과 같게 유지)
    private val minW = 64f; private val maxW = 72f; private val nodeH = 46f; private val gapX = 12f; private val gapY = 4f; private val bandGap = 8f
    private val lane = 3f
    private val maxHeight = 160f

    private fun fit(chart: FlowChart, usable: Float): Triple<FlowLayout, Float, Float> {
        val cols = chart.columns()
        val perBand = flowPerBand(cols.size, usable - 2 * lane, minW, gapX)
        val layout = flowLayout(cols, perBand)
        return Triple(layout, flowNodeWidth(usable, lane, gapX, perBand.coerceAtMost(cols.size), maxW), flowTotalHeight(layout.bandRows, nodeH, gapY, bandGap))
    }

    @Test
    fun `연결선 간격은 이전의 2배이고 높이 상한은 이전의 절반이다`() {
        assertEquals(2 * 6f, gapX, 0.01f)
        assertEquals(320f / 2, maxHeight, 0.01f)
    }

    @Test
    fun `폭에 들어가는 칸 수는 최소 1 최대 칸 개수다`() {
        assertEquals(4, flowPerBand(12, 348f, minW, gapX))
        assertEquals(3, flowPerBand(3, 348f, minW, gapX))
        assertEquals(1, flowPerBand(12, 40f, minW, gapX))
        assertEquals(1, flowPerBand(0, 348f, minW, gapX))
    }

    @Test
    fun `6단계는 세로 화면에서 두 줄이고 높이 상한 안이며 노드를 폭에 맞춰 늘리지 않는다`() {
        val (layout, w, h) = fit(chain(6), 354f)
        assertEquals(2, layout.bandRows.size)
        assertEquals(maxW, w, 0.01f)
        assertEquals(2 * nodeH + bandGap, h, 0.01f)
        assertTrue("높이 $h", h <= maxHeight)
    }

    @Test
    fun `12단계는 세로 화면에서 세 줄이고 높이 상한 안에 들어간다`() {
        val (layout, w, h) = fit(chain(12), 354f)
        assertEquals(12, layout.places.size)
        assertEquals(3, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= minW)
        assertTrue("높이 $h", h + 4f <= maxHeight)
    }

    @Test
    fun `좁은 폭의 12단계는 모두 놓이지만 상한을 넘어 세로 스크롤과 전체 보기 안내가 필요하다`() {
        val (layout, w, h) = fit(chain(12), 280f)
        assertEquals(12, layout.places.size)
        assertEquals(4, layout.bandRows.size)
        assertTrue("노드 폭 $w", w >= minW)
        assertTrue("높이 $h", h + 4f > maxHeight)
    }

    @Test
    fun `가로 화면은 12단계가 두 줄이고 상한 안이다`() {
        val (layout, _, h) = fit(chain(12), 760f)
        assertEquals(2, layout.bandRows.size)
        assertTrue("높이 $h", h <= maxHeight)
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
        assertEquals(72f, flowNodeWidth(340f, 3f, 12f, 2, 72f), 0.01f)
        assertEquals((340f - 6f - 48f) / 5, flowNodeWidth(340f, 3f, 12f, 5, 72f), 0.01f)
    }

    @Test
    fun `수정 시각은 월 일 시 분으로 쓰고 값이 없으면 숨긴다`() {
        val seoul = TimeZone.getTimeZone("Asia/Seoul")
        assertEquals("", formatFlowTime(0L, seoul))
        assertEquals("12-09 14:32", formatFlowTime(java.time.ZonedDateTime.of(2026, 12, 9, 14, 32, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli(), seoul))
    }

    private val minScale = 0.75f
    private fun scale(n: Int, usable: Float) =
        flowFitScale(chain(n).columns(), usable, lane, minW, nodeH, gapX, gapY, bandGap, maxHeight, minScale)

    /** 배율을 적용한 높이 (화면과 같은 계산) */
    private fun scaledH(n: Int, usable: Float, s: Float): Float {
        val cols = chain(n).columns()
        val k = flowPerBand(cols.size, usable - 2 * lane, minW * s, gapX * s)
        return flowTotalHeight(flowLayout(cols, k).bandRows, nodeH * s, gapY * s, bandGap * s)
    }

    @Test
    fun `상한 안에 이미 들어가면 배율은 1이다`() {
        assertEquals(1f, scale(1, 354f), 0f)
        assertEquals(1f, scale(2, 354f), 0f)
        assertEquals(1f, scale(6, 354f), 0f)
        assertEquals(1f, scale(12, 354f), 0f)
        assertEquals(1f, scale(12, 760f), 0f)
    }

    @Test
    fun `좁은 폭의 12단계는 줄여서 상한 안에 들어가고 스크롤이 필요 없다`() {
        val s = scale(12, 280f)
        assertEquals(0.93f, s, 0.001f)
        assertTrue("높이 ${scaledH(12, 280f, s)}", scaledH(12, 280f, s) + 4f <= maxHeight)
        // 한 단계 더 크면 넘음 (가장 큰 배율)
        assertTrue(scaledH(12, 280f, s + 0.01f) + 4f > maxHeight)
    }

    @Test
    fun `최소 배율에서도 넘는 조합만 최소 배율에서 멈춘다`() {
        // 단계는 최대 12개(FLOW_MAX_STEPS). 폭 160dp 12단계는 0.75배로도 상한을 넘어 스크롤이 남음
        assertEquals(minScale, scale(12, 160f), 0f)
        assertTrue(scaledH(12, 160f, minScale) + 4f > maxHeight)
        // 폭 200dp 12단계는 0.75배에서 상한에 딱 들어감
        assertEquals(minScale, scale(12, 200f), 0f)
        assertTrue(scaledH(12, 200f, minScale) + 4f <= maxHeight + 0.01f)
        // 일반 폰 폭(280dp 이상)에서는 최소 배율에 닿지 않음
        assertTrue(scale(12, 280f) > minScale)
        // 최소 글자: 작은 보기 가장 작은 글자 8sp x 최소 배율 = 6sp
        assertEquals(6f, 8f * minScale, 0f)
    }

    @Test
    fun `배율은 1을 넘지 않고 최소 배율 아래로 내려가지 않는다`() {
        for (n in listOf(1, 2, 6, 12)) for (u in listOf(200f, 280f, 354f, 760f)) {
            val s = scale(n, u)
            assertTrue("n=$n u=$u s=$s", s <= 1f && s >= minScale)
        }
        assertEquals(1f, flowFitScale(emptyList(), 354f, lane, minW, nodeH, gapX, gapY, bandGap, maxHeight, minScale), 0f)
    }

    @Test
    fun `밝은 테마는 본문색 다크 테마는 흰색 연결선`() {
        val ink = Color(0xFF4C4F69)
        assertEquals(ink, flowLineColor(0.9f, ink))
        assertEquals(Color.White, flowLineColor(0.5f, ink))
        assertEquals(Color.White, flowLineColor(0.01f, Color(0xFFF0F2FA)))
    }
}
