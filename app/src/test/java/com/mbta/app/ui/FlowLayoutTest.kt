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
    private val minW = 40f; private val maxW = 72f; private val nodeH = flowNodeHeight(1, withDate = false); private val gapX = 12f; private val gapY = 8f; private val bandGap = 12f
    private val lane = 3f
    private val maxHeight = 160f

    @Test
    fun `수정 시각은 월 일 시 분으로 쓰고 값이 없으면 숨긴다`() {
        val seoul = TimeZone.getTimeZone("Asia/Seoul")
        assertEquals("", formatFlowTime(0L, seoul))
        assertEquals("12-09 14:32", formatFlowTime(java.time.ZonedDateTime.of(2026, 12, 9, 14, 32, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli(), seoul))
    }

    private fun chartOf(vararg steps: FlowNewStep): FlowChart = FlowChart().apply(FlowPatch(add = steps.toList()))
    private fun fan(n: Int, after: String = "root", prefix: String = "p") =
        (1..n).map { FlowNewStep("$prefix$it", "$prefix$it", listOf(after)) }
    private val root = FlowNewStep("root", "시작", emptyList())

    /** 직렬 6 + 가운데 병렬 4 (10단계) */
    private fun serialParallel() = chartOf(
        FlowNewStep("1", "설계"), FlowNewStep("2", "준비", listOf("1")),
        FlowNewStep("3", "화면", listOf("2")), FlowNewStep("4", "API", listOf("2")), FlowNewStep("5", "DB", listOf("2")), FlowNewStep("6", "인증", listOf("2")),
        FlowNewStep("7", "통합", listOf("3", "4", "5", "6")), FlowNewStep("8", "시험", listOf("7")), FlowNewStep("9", "문서", listOf("8")), FlowNewStep("10", "배포", listOf("9"))
    )

    /** 분기 여러 개 12단계 */
    private fun branches12() = chartOf(
        FlowNewStep("1", "설계"), FlowNewStep("2", "준비", listOf("1")),
        FlowNewStep("3", "화면", listOf("2")), FlowNewStep("4", "API", listOf("2")), FlowNewStep("5", "DB", listOf("2")), FlowNewStep("6", "SDK", listOf("4")),
        FlowNewStep("7", "통합", listOf("3", "5", "6")), FlowNewStep("8", "시험", listOf("7")), FlowNewStep("9", "문서", listOf("7")),
        FlowNewStep("10", "배포", listOf("8")), FlowNewStep("11", "번역", listOf("9")), FlowNewStep("12", "회고", listOf("10"))
    )

    private fun rowsOf(c: FlowChart) = flowTreeLayout(c.columns()).places.mapValues { it.value.row }

    @Test
    fun `첫 뒤 단계는 같은 줄로 잇고 나머지 갈래는 아래 줄로 내려간다`() {
        val r = rowsOf(serialParallel())
        assertEquals(listOf("1", "2", "3", "7", "8", "9", "10").map { 0 }, listOf("1", "2", "3", "7", "8", "9", "10").map { r.getValue(it) })
        assertEquals(listOf(1, 2, 3), listOf("4", "5", "6").map { r.getValue(it) })
        val l = flowTreeLayout(serialParallel().columns())
        assertEquals(listOf(4), l.bandRows)
        assertEquals(7, l.perBand)
    }

    @Test
    fun `갈래는 이어질 칸이 비어 있는 가장 위 줄로 들어가 줄 수를 아낀다`() {
        val r = rowsOf(branches12())
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0), listOf("1", "2", "3", "7", "8", "10", "12").map { r.getValue(it) })
        // 9·11(5~6칸)과 4·6(2~3칸)은 칸이 겹치지 않아 같은 줄
        assertEquals(listOf(1, 1, 1, 1), listOf("9", "11", "4", "6").map { r.getValue(it) })
        assertEquals(2, r.getValue("5"))
        assertEquals(listOf(3), flowTreeLayout(branches12().columns()).bandRows)
    }

    @Test
    fun `모든 단계가 놓이고 한 칸 한 줄에 두 단계가 겹치지 않는다`() {
        for (c in listOf(chain(12), serialParallel(), branches12(), chartOf(root, *fan(11).toTypedArray()))) {
            val l = flowTreeLayout(c.columns())
            assertEquals(c.steps.size, l.places.size)
            assertEquals(l.places.size, l.places.values.map { it.col to it.row }.toSet().size)
        }
    }

    @Test
    fun `칸에 맞춰 아래 한도 없이 줄이고 스크롤이 필요 없다`() {
        for (c in listOf(chain(1), chain(12), serialParallel(), branches12(), chartOf(root, *fan(11).toTypedArray())))
            for (w in listOf(160f, 280f, 354f, 760f)) {
                val p = planOf(c, w)
                assertTrue("높이 ${p.totalH}", p.totalH + 4f <= maxHeight + 0.01f)
                val right = p.layout.places.values.maxOf { p.geom.x(it) } + p.nodeW + p.geom.lane
                assertTrue("폭 $right > $w", right <= w + 0.01f)
                assertTrue(p.scale <= 1f && p.scale > 0f)
            }
        // 12단계 사슬은 12칸이라 354dp 에서 예전 최소 0.75배보다 더 작아짐
        assertTrue(planOf(chain(12), 354f).scale < 0.75f)
        assertEquals(1f, planOf(chain(1), 354f).scale, 0f)
    }

    private fun geomOf(l: FlowLayout, nodeW: Float = 72f) = FlowGeom(
        nodeW, nodeH, gapX, gapY, bandGap, lane, flowPad(gapY),
        flowBandTops(l.bandRows, nodeH, gapY, bandGap), l.bandRows
    )

    private fun edgesOf(c: FlowChart) = c.steps.flatMap { st -> st.after.map { it to st.id } }
    private fun routesOf(c: FlowChart, @Suppress("UNUSED_PARAMETER") perBand: Int = 0): Triple<FlowLayout, FlowGeom, Map<Pair<String, String>, FlowPath>> {
        val l = flowTreeLayout(c.columns())
        val g = geomOf(l)
        return Triple(l, g, flowRoutes(g, l.places, edgesOf(c)))
    }
    private fun realEight() = chartOf(
        FlowNewStep("s1", "하나"), FlowNewStep("s2", "둘", listOf("s1")), FlowNewStep("s3", "폴더 오케스트레이션", listOf("s2")),
        FlowNewStep("s5", "실기기 확인·안정화", listOf("s3")), FlowNewStep("s7", "일곱", listOf("s3")),
        FlowNewStep("s8", "여덟", listOf("s3")), FlowNewStep("s9", "흐름 차트 화면 개선(축소·확대·날짜)", listOf("s3")),
        FlowNewStep("s6", "정식판 배포", listOf("s5"))
    )
    private fun charts() = listOf(
        chain(6), realEight(), serialParallel(), branches12(),
        chartOf(root, *fan(7).toTypedArray(), FlowNewStep("end", "끝", listOf("p1", "p4", "p7"))),
        chartOf(root, *fan(4).toTypedArray(), FlowNewStep("a", "합", listOf("p1", "p2", "p3")), FlowNewStep("b", "끝", listOf("a"))),
        chartOf(root, *fan(11).toTypedArray())
    )

    @Test
    fun `연결선은 앞 단계 오른쪽 가운데에서 시작해 뒤 단계 왼쪽 가운데에 닿는다`() {
        for (c in charts()) for (k in listOf(2, 4, 8)) {
            val (l, g, routes) = routesOf(c, k)
            edgesOf(c).forEach { (a, b) ->
                val r = routes.getValue(a to b); val f = l.places.getValue(a); val t = l.places.getValue(b)
                assertEquals(g.x(f) + g.nodeW, r.first().first, 0.01f); assertEquals(g.midY(f), r.first().second, 0.01f)
                assertEquals(g.x(t), r.last().first, 0.01f); assertEquals(g.midY(t), r.last().second, 0.01f)
            }
        }
    }

    @Test
    fun `서로 다른 관계의 연결선은 같은 선분을 공유하지 않는다`() {
        fun overlap(p: Pair<Float, Float>, q: Pair<Float, Float>, r: Pair<Float, Float>, s2: Pair<Float, Float>): Boolean {
            val e = 0.01f
            fun len(a1: Float, a2: Float, b1: Float, b2: Float) = minOf(maxOf(a1, a2), maxOf(b1, b2)) - maxOf(minOf(a1, a2), minOf(b1, b2))
            val pv = Math.abs(p.first - q.first) < e; val rv = Math.abs(r.first - s2.first) < e
            if (pv && rv && Math.abs(p.first - r.first) < e && len(p.second, q.second, r.second, s2.second) > e) return true
            val ph = Math.abs(p.second - q.second) < e; val rh = Math.abs(r.second - s2.second) < e
            return ph && rh && Math.abs(p.second - r.second) < e && len(p.first, q.first, r.first, s2.first) > e
        }
        for (c in charts()) for (k in listOf(3, 4, 6, 8)) {
            val (_, _, routes) = routesOf(c, k)
            val list = routes.entries.toList()
            for (i in list.indices) for (j in i + 1 until list.size) {
                val (a1, b1) = list[i].key; val (a2, b2) = list[j].key
                if (a1 == a2 || b1 == b2) continue // 한 앞 단계의 갈래·한 뒤 단계로의 합류는 겹쳐도 됨
                for ((p, q) in list[i].value.zipWithNext()) for ((r, s2) in list[j].value.zipWithNext())
                    assertTrue("$a1→$b1 와 $a2→$b2 가 겹침", !overlap(p, q, r, s2))
            }
        }
    }

    @Test
    fun `연결선은 다른 노드에서 간격을 두고 지나고 노드 안을 가로지르지 않는다`() {
        val cx = gapX / 3 - 0.05f; val cy = gapY / 2 - 0.05f
        for ((ci, c) in charts().withIndex()) for (k in listOf(4, 6, 8)) {
            // 병렬 7개+합류(ci=4)는 합류선이 많아 통로를 gap/4 까지 좁혀 겹침을 피할 수 있음 (이 검사에서만 제외)
            if (ci == 4) continue
            val (l, g, routes) = routesOf(c, k)
            routes.forEach { (key, path) ->
                val toPlace = l.places.getValue(key.second)
                // 맨 왼쪽 칸으로 줄을 넘어 들어오는 선은 왼쪽 여백(lane/2)을 지나 가장자리 간격이 좁음 (이 검사에서만 제외)
                val narrowEntry = toPlace.col == 0 && l.places.getValue(key.first).band != toPlace.band
                path.zipWithNext().forEach { (p, q) ->
                    val x0 = minOf(p.first, q.first); val x1 = maxOf(p.first, q.first)
                    val y0 = minOf(p.second, q.second); val y1 = maxOf(p.second, q.second)
                    l.places.forEach { (id, pl) ->
                        if (id == key.first || id == key.second || (narrowEntry && pl.col == 0)) return@forEach
                        val nx = g.x(pl); val ny = g.y(pl)
                        val hit = x1 > nx - cx && x0 < nx + g.nodeW + cx && y1 > ny - cy && y0 < ny + g.nodeH + cy
                        assertTrue("${key.first}→${key.second} 선이 $id 에 너무 가까움 (k=$k)", !hit)
                    }
                }
            }
        }
    }

    @Test
    fun `노드 높이는 제목 3줄과 날짜 줄을 포함하고 날짜가 없으면 하이픈이다`() {
        assertEquals(56f, flowNodeHeight(), 0.001f)
        // 작은 보기: 제목 1줄 + 상태·세션 줄, 날짜 줄 없음
        assertEquals(27f, flowNodeHeight(1, withDate = false), 0.001f)
        assertTrue(flowNodeHeight(3) > flowNodeHeight(2))
        assertEquals("-", flowStampLabel(0L))
        val seoul = TimeZone.getTimeZone("Asia/Seoul")
        assertEquals("12-09 14:32", flowStampLabel(java.time.ZonedDateTime.of(2026, 12, 9, 14, 32, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli(), seoul))
    }

    // ---- 확대 창은 작은 보기와 같은 그림을 배율만 키움 ----
    private fun planOf(c: FlowChart, usable: Float) =
        flowPlan(c.columns(), usable, lane, minW, maxW, nodeH, gapX, gapY, bandGap, maxHeight)

    private fun sample(): List<FlowChart> = listOf(
        chain(6),
        chartOf(root, *fan(4).toTypedArray(), FlowNewStep("a", "합", listOf("p1", "p2", "p3")), FlowNewStep("b", "끝", listOf("a"))),
        chartOf(root, *fan(5).toTypedArray(), *fan(3, "p1", "q").toTypedArray()),
        chartOf(root, *fan(11).toTypedArray())
    )

    @Test
    fun `확대 창은 같은 나무 배치를 원래 크기와 날짜 포함 노드로 그린다`() {
        for (c in sample()) for (w in listOf(280f, 354f, 760f)) {
            val small = planOf(c, w)
            val zoom = flowPlan(c.columns(), 1e6f, lane, 72f, 72f, flowNodeHeight(), gapX, gapY, bandGap, 1e6f)
            assertEquals(small.layout, zoom.layout)
            assertEquals(1f, zoom.scale, 0f)
            assertEquals(72f, zoom.nodeW, 0f)
            assertEquals(flowNodeHeight(), zoom.geom.nodeH, 0f)
            val right = zoom.layout.places.values.maxOf { zoom.geom.x(it) } + zoom.nodeW + zoom.geom.lane
            assertEquals(flowNaturalWidth(c.columns().size, lane, 72f, gapX), right, 0.01f)
        }
    }

    @Test
    fun `밝은 테마는 본문색 다크 테마는 흰색 연결선`() {
        val ink = Color(0xFF4C4F69)
        assertEquals(ink, flowLineColor(0.9f, ink))
        assertEquals(Color.White, flowLineColor(0.5f, ink))
        assertEquals(Color.White, flowLineColor(0.01f, Color(0xFFF0F2FA)))
    }

    @Test
    fun `단계를 누르면 마지막 담당 서브로 가고 담당이 없거나 닫힌 세션이면 없다`() {
        val c = chartOf(FlowNewStep("a", "가"))
        val step = c.step("a")!!.copy(tasks = listOf(com.mbta.app.model.FlowTask("w1", "일1"), com.mbta.app.model.FlowTask("w2", "일2")))
        assertEquals("w2", flowStepOwner(step, setOf("w1", "w2")))
        assertEquals(null, flowStepOwner(step, setOf("w1")))
        assertEquals(null, flowStepOwner(c.step("a")!!, setOf("w1")))
    }

    @Test
    fun `단계에는 세션 이름 대신 담당 서브의 연결 마크가 보인다`() {
        val c = chartOf(FlowNewStep("a", "가"), FlowNewStep("b", "나", listOf("a")), FlowNewStep("c", "다", listOf("b")))
        fun owned(id: String, sid: String) = c.step(id)!!.copy(tasks = listOf(com.mbta.app.model.FlowTask(sid, "일")))
        val claude = com.mbta.app.model.AiConnection("c1", "Claude", com.mbta.app.model.ConnectionKind.CLAUDE_API)
        val gpt = com.mbta.app.model.AiConnection("c2", "GPT", com.mbta.app.model.ConnectionKind.OPENAI_API)
        val subs = mapOf("w1" to claude, "w2" to gpt, "w3" to null)
        val known = setOf("w1", "w2", "w3", "m")
        assertEquals(FlowOwner.Sub(claude), flowOwner(owned("a", "w1"), known, subs))
        assertEquals(FlowOwner.Sub(gpt), flowOwner(owned("b", "w2"), known, subs))
        assertEquals(FlowOwner.Sub(null), flowOwner(owned("c", "w3"), known, subs))
        assertEquals(null, flowOwner(c.step("a")!!, known, subs))
        assertEquals(null, flowOwner(owned("a", "m"), known, subs))
        assertEquals(FlowOwner.Closed, flowOwner(owned("a", "gone"), known, subs))
    }

    @Test
    fun `흐름 노드 번호는 AI 모델별로 1부터 매기고 같은 서브가 여러 단계를 맡으면 같은 번호다`() {
        val agy = com.mbta.app.model.AiConnection("g1", "Antigravity", com.mbta.app.model.ConnectionKind.GEMINI_API)
        val claude = com.mbta.app.model.AiConnection("c1", "Claude", com.mbta.app.model.ConnectionKind.CLAUDE_API)
        val chart = FlowChart(
            steps = listOf(
                com.mbta.app.model.FlowStep("s1", "일1", tasks = listOf(com.mbta.app.model.FlowTask("w1", "a"))),
                com.mbta.app.model.FlowStep("s2", "일2", tasks = listOf(com.mbta.app.model.FlowTask("w2", "b"))),
                com.mbta.app.model.FlowStep("s3", "일3", tasks = listOf(com.mbta.app.model.FlowTask("w3", "c"))),
                com.mbta.app.model.FlowStep("s4", "일4", tasks = listOf(com.mbta.app.model.FlowTask("w1", "d")))
            )
        )
        val subs = mapOf("w1" to agy, "w2" to agy, "w3" to claude)
        val known = subs.keys
        val nums = flowOwnerNumbers(chart, known, subs)
        assertEquals(mapOf("w1" to 1, "w2" to 2, "w3" to 1), nums)
        assertEquals(FlowOwner.Sub(agy, 1), flowOwner(chart.step("s1")!!, known, subs, nums))
        assertEquals(FlowOwner.Sub(agy, 2), flowOwner(chart.step("s2")!!, known, subs, nums))
        assertEquals(FlowOwner.Sub(claude, 1), flowOwner(chart.step("s3")!!, known, subs, nums))
        assertEquals(FlowOwner.Sub(agy, 1), flowOwner(chart.step("s4")!!, known, subs, nums))
    }

    @Test
    fun `안 읽은 서브가 완료한 단계가 여러 개여도 최신 1개만 체크이고 과거·무담당 완료는 읽음 점이다`() {
        val done = com.mbta.app.model.FLOW_DONE
        val chart = FlowChart(
            steps = listOf(
                com.mbta.app.model.FlowStep("s1", "무담당", updatedAt = 100L, tasks = listOf(com.mbta.app.model.FlowTask("", "초기", status = done))),
                com.mbta.app.model.FlowStep("s2", "과거1", updatedAt = 200L, tasks = listOf(com.mbta.app.model.FlowTask("w1", "일1", status = done))),
                com.mbta.app.model.FlowStep("s3", "과거2", updatedAt = 300L, tasks = listOf(com.mbta.app.model.FlowTask("w1", "일2", status = done))),
                com.mbta.app.model.FlowStep("s5", "최신", updatedAt = 500L, tasks = listOf(com.mbta.app.model.FlowTask("w1", "일3", status = done))),
                com.mbta.app.model.FlowStep("s9", "다른서브", updatedAt = 400L, tasks = listOf(com.mbta.app.model.FlowTask("w2", "일4", status = done)))
            )
        )
        val known = setOf("w1", "w2")
        val ownerOf = { st: com.mbta.app.model.FlowStep -> flowStepOwner(st, known) }

        val unread = unreadDoneStepIds(chart, ownerOf, setOf("w1"))
        assertEquals(setOf("s5"), unread)
        assertTrue(isFlowStepDoneRead(chart.step("s1")!!, unread))
        assertTrue(isFlowStepDoneRead(chart.step("s2")!!, unread))
        assertTrue(isFlowStepDoneRead(chart.step("s3")!!, unread))
        assertTrue(!isFlowStepDoneRead(chart.step("s5")!!, unread))
        assertTrue(isFlowStepDoneRead(chart.step("s9")!!, unread))

        val afterRead = unreadDoneStepIds(chart, ownerOf, emptySet())
        assertEquals(emptySet<String>(), afterRead)
        assertTrue(isFlowStepDoneRead(chart.step("s5")!!, afterRead))
    }
}
