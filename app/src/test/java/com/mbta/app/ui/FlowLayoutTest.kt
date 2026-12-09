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

    @Test
    fun `폭에 들어가는 칸 수는 최소 1 최대 칸 개수다`() {
        assertEquals(4, flowPerBand(12, 340f, 64f, 8f))
        assertEquals(3, flowPerBand(3, 340f, 64f, 8f))
        assertEquals(1, flowPerBand(12, 40f, 64f, 8f))
        assertEquals(1, flowPerBand(0, 340f, 64f, 8f))
    }

    @Test
    fun `12단계가 한 줄에 안 들어가면 줄을 나눠 모두 놓는다`() {
        val chart = chain(12)
        val perBand = flowPerBand(chart.columns().size, 340f, 64f, 8f)
        val layout = flowLayout(chart.columns(), perBand)
        assertEquals(12, layout.places.size)
        assertEquals(3, layout.bandRows.size)
        assertTrue(layout.places.values.all { it.col < perBand })
        assertEquals(0, layout.places.getValue("s1").band)
        assertEquals(2, layout.places.getValue("s12").band)
    }

    @Test
    fun `한 줄에 다 들어가면 줄은 하나이고 나란한 단계는 세로로 쌓는다`() {
        val chart = FlowChart().apply(FlowPatch(add = listOf(
            FlowNewStep("a", "가"), FlowNewStep("b", "나", listOf("a")), FlowNewStep("c", "다", listOf("a")), FlowNewStep("d", "라", listOf("b", "c"))
        )))
        val layout = flowLayout(chart.columns(), flowPerBand(3, 340f, 64f, 8f))
        assertEquals(listOf(2), layout.bandRows)
        assertEquals(2, layout.places.getValue("b").colSize)
        assertEquals(1, layout.places.getValue("a").colSize)
    }

    @Test
    fun `노드 폭은 칸 수로 나누되 최대 폭을 넘지 않는다`() {
        assertEquals(110f, flowNodeWidth(340f, 3f, 8f, 2, 110f), 0.01f)
        assertEquals((340f - 6f - 24f) / 4, flowNodeWidth(340f, 3f, 8f, 4, 110f), 0.01f)
    }

    @Test
    fun `수정 시각은 월 일 시 분으로 쓰고 값이 없으면 숨긴다`() {
        val seoul = TimeZone.getTimeZone("Asia/Seoul")
        assertEquals("", formatFlowTime(0L, seoul))
        assertEquals("12-09 14:32", formatFlowTime(java.time.ZonedDateTime.of(2026, 12, 9, 14, 32, 0, 0, java.time.ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli(), seoul))
    }
}
