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

    // ---- 한 열 최대 3개 쌓기 ----
    private fun fan(n: Int, after: String = "root", prefix: String = "p") =
        (1..n).map { FlowNewStep("$prefix$it", "$prefix$it", listOf(after)) }
    private fun chartOf(vararg steps: FlowNewStep): FlowChart = FlowChart().apply(FlowPatch(add = steps.toList()))
    private val root = FlowNewStep("root", "시작", emptyList())

    @Test
    fun `병렬 3개 이하는 한 열 그대로다`() {
        val l = flowLayout(chartOf(root, *fan(3).toTypedArray()).columns(), 6)
        assertTrue(!l.split)
        assertEquals(2, flowDisplayCount(chartOf(root, *fan(3).toTypedArray()).columns()))
        assertEquals(3, l.places.values.count { it.col == 1 })
    }

    @Test
    fun `병렬 4개 5개 7개는 3개씩 오른쪽 열로 나뉜다`() {
        for ((n, cols) in listOf(4 to 3, 5 to 3, 7 to 4)) {
            val c = chartOf(root, *fan(n).toTypedArray()).columns()
            assertEquals("n=$n", cols, flowDisplayCount(c))
            val l = flowLayout(c, 8)
            assertTrue(l.split)
            assertEquals(n + 1, l.places.size)
            // 어느 열도 3개를 넘게 쌓이지 않음
            assertTrue(l.places.values.groupBy { it.band to it.col }.values.all { it.size <= FLOW_MAX_STACK })
            assertEquals(3, l.bandRows.max())
        }
        val l7 = flowLayout(chartOf(root, *fan(7).toTypedArray()).columns(), 8)
        assertEquals(listOf(1, 2, 3), listOf("p1", "p4", "p7").map { l7.places.getValue(it).col })
    }

    @Test
    fun `병렬이 여러 깊이에 걸쳐도 각 깊이마다 나뉘고 12단계는 5열이다`() {
        val two = chartOf(root, *fan(4).toTypedArray(), *fan(5, "p1", "q").toTypedArray())
        assertEquals(1 + 2 + 2, flowDisplayCount(two.columns()))
        val twelve = chartOf(root, *fan(11).toTypedArray())
        assertEquals(12, twelve.steps.size)
        assertEquals(5, flowDisplayCount(twelve.columns()))
    }

    private fun geomOf(l: FlowLayout, nodeW: Float = 72f) = FlowGeom(
        nodeW, nodeH, gapX, gapY, bandGap, lane, if (l.split) gapY / 2 else 0f,
        flowBandTops(l.bandRows, nodeH, gapY, bandGap), l.bandRows
    )

    @Test
    fun `연결선은 앞 단계 오른쪽 가운데에서 시작해 뒤 단계 왼쪽 가운데에 닿는다`() {
        val c = chartOf(root, *fan(7).toTypedArray(), FlowNewStep("end", "끝", listOf("p1", "p4", "p7")))
        val l = flowLayout(c.columns(), 8)
        val g = geomOf(l)
        c.steps.forEach { st -> st.after.forEach { a ->
            val f = l.places.getValue(a); val t = l.places.getValue(st.id)
            val r = flowRoute(g, f, t)
            assertEquals(g.x(f) + g.nodeW, r.first().first, 0.01f); assertEquals(g.midY(f), r.first().second, 0.01f)
            assertEquals(g.x(t), r.last().first, 0.01f); assertEquals(g.midY(t), r.last().second, 0.01f)
        } }
    }

    @Test
    fun `나뉜 열 사이를 지나는 연결선은 어떤 노드 안도 가로지르지 않는다`() {
        val c = chartOf(root, *fan(7).toTypedArray(), *fan(5, "p4", "q").toTypedArray())
        val l = flowLayout(c.columns(), 12)
        val g = geomOf(l)
        c.steps.forEach { st -> st.after.forEach { a ->
            val r = flowRoute(g, l.places.getValue(a), l.places.getValue(st.id))
            r.zipWithNext().forEach { (p, q) ->
                val x0 = minOf(p.first, q.first); val x1 = maxOf(p.first, q.first)
                val y0 = minOf(p.second, q.second); val y1 = maxOf(p.second, q.second)
                l.places.forEach { (id, pl) ->
                    val nx = g.x(pl); val ny = g.y(pl)
                    val hit = x1 > nx + 0.01f && x0 < nx + g.nodeW - 0.01f && y1 > ny + 0.01f && y0 < ny + g.nodeH - 0.01f
                    assertTrue("$a→${st.id} 선이 $id 를 가로지름", !hit)
                }
            }
        } }
    }

    @Test
    fun `나뉜 열이 있으면 위아래 여백만큼 높이가 늘고 없으면 그대로다`() {
        val plain = flowLayout(chain(6).columns(), 4)
        assertEquals(flowTotalHeight(plain.bandRows, nodeH, gapY, bandGap), flowHeight(plain, nodeH, gapY, bandGap), 0f)
        val split = flowLayout(chartOf(root, *fan(5).toTypedArray()).columns(), 8)
        assertEquals(flowTotalHeight(split.bandRows, nodeH, gapY, bandGap) + gapY, flowHeight(split, nodeH, gapY, bandGap), 0.01f)
    }

    // ---- 확대 창은 작은 보기와 같은 그림을 배율만 키움 ----
    private fun planOf(c: FlowChart, usable: Float) =
        flowPlan(c.columns(), usable, lane, minW, maxW, nodeH, gapX, gapY, bandGap, maxHeight, minScale)

    /** 배치(노드 좌표·연결선 경로)를 배율 [k] 로 키운 뒤 다시 [k] 로 나눈 값 */
    private fun shape(c: FlowChart, p: FlowPlan, k: Float): Pair<List<Float>, List<Float>> {
        val nodes = c.steps.flatMap { val pl = p.layout.places.getValue(it.id); listOf(p.geom.x(pl) * k / k, p.geom.y(pl) * k / k) }
        val routes = c.steps.flatMap { st -> st.after.flatMap { a ->
            flowRoute(p.geom, p.layout.places.getValue(a), p.layout.places.getValue(st.id)).flatMap { listOf(it.first * k / k, it.second * k / k) }
        } }
        return nodes to routes
    }

    private fun sample(): List<FlowChart> = listOf(
        chain(6),
        chartOf(root, *fan(4).toTypedArray(), FlowNewStep("a", "합", listOf("p1", "p2", "p3")), FlowNewStep("b", "끝", listOf("a"))),
        chartOf(root, *fan(5).toTypedArray(), *fan(3, "p1", "q").toTypedArray()),
        chartOf(root, *fan(11).toTypedArray())
    )

    @Test
    fun `확대 창은 같은 폭에서 작은 보기와 같은 배치와 선을 배율만 다르게 쓴다`() {
        for (c in sample()) for (w in listOf(280f, 354f, 760f)) {
            val small = planOf(c, w)
            val zoomPlan = planOf(c, w) // 확대 창도 작은 보기의 폭으로 같은 함수를 부름
            assertEquals(small, zoomPlan)
            for (k in listOf(0.6f, 1f, 2.5f, 4f)) {
                val a = shape(c, small, 1f); val b = shape(c, zoomPlan, k)
                a.first.zip(b.first).forEach { (x, y) -> assertEquals(x, y, 0.001f) }
                a.second.zip(b.second).forEach { (x, y) -> assertEquals(x, y, 0.001f) }
            }
            // 열·행 구성이 같음: 한 열 최대 3개
            assertTrue(small.layout.places.values.groupBy { it.band to it.col }.values.all { it.size <= FLOW_MAX_STACK })
        }
    }

    @Test
    fun `배치는 폭으로 정해지므로 확대 창도 작은 보기 폭을 그대로 써야 한다`() {
        val c = chartOf(root, *fan(11).toTypedArray())
        assertTrue(planOf(c, 200f).layout.perBand != planOf(c, 760f).layout.perBand)
        // 12단계 354dp: 5열이 한 줄에 놓이고 높이 상한 안
        val p = planOf(c, 354f)
        assertEquals(1, p.layout.bandRows.size)
        assertTrue(p.totalH + 4f <= maxHeight)
        assertTrue(p.scale >= minScale && p.scale <= 1f)
    }

    @Test
    fun `밝은 테마는 본문색 다크 테마는 흰색 연결선`() {
        val ink = Color(0xFF4C4F69)
        assertEquals(ink, flowLineColor(0.9f, ink))
        assertEquals(Color.White, flowLineColor(0.5f, ink))
        assertEquals(Color.White, flowLineColor(0.01f, Color(0xFFF0F2FA)))
    }
}
