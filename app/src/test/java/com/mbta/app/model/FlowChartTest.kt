package com.mbta.app.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FlowChartTest {
    private fun add(id: String, vararg after: String, done: Boolean = false) = FlowNewStep(id, "단계 $id", after.toList(), done)
    private val base = FlowChart().apply(FlowPatch(add = listOf(add("a", done = true), add("b", "a"), add("c", "b"))))

    @Test
    fun `바꿀 것에 없는 단계는 남고 잘못된 항목만 무시한다`() {
        val next = base.apply(FlowPatch(
            add = listOf(add("a"), add("d", "없음", "c", done = true)),
            rename = mapOf("b" to "새 이름", "x" to "무시"),
            link = mapOf("a" to listOf("c"))
        ))
        assertEquals(listOf("a", "b", "c", "d"), next.steps.map { it.id })
        assertEquals("새 이름", next.step("b")?.title)
        assertEquals(emptyList<String>(), next.step("a")?.after)
        assertEquals(listOf("c"), next.step("d")?.after)
        // 이미 끝남 표시는 처음 만들 때만
        assertEquals(FlowStatus.WAITING, next.step("d")?.status())
        assertEquals(FlowStatus.DONE, next.step("a")?.status())
    }

    @Test
    fun `단계는 12개를 넘지 않는다`() {
        val many = FlowChart().apply(FlowPatch(add = (1..20).map { add("s$it") }))
        assertEquals(FLOW_MAX_STEPS, many.steps.size)
    }

    @Test
    fun `상태는 진행 확인필요 완료 순으로 정한다`() {
        var chart = base.assign("b", "s1", "일", "r1").assign("b", "s2", "일", "r1")
        chart = chart.finish("b", "s1", "r1", FLOW_FAILED)
        assertEquals(FlowStatus.RUNNING, chart.step("b")?.status())
        chart = chart.finish("b", "s2", "r1", FLOW_DONE)
        assertEquals(FlowStatus.ATTENTION, chart.step("b")?.status())
        // 새 지시가 오면 이전 실패 기록은 정리
        chart = chart.assign("b", "s2", "다시", "r2").finish("b", "s2", "r2", FLOW_DONE)
        assertEquals(FlowStatus.DONE, chart.step("b")?.status())
    }

    @Test
    fun `지우면 앞뒤를 잇고 칸은 순서대로 놓인다`() {
        assertEquals(listOf("a"), base.delete("b").step("c")?.after)
        assertEquals(listOf(listOf("a"), listOf("b"), listOf("c")), base.columns().map { col -> col.map { it.id } })
    }

    @Test
    fun `저장한 뒤 읽어도 같고 실행 중인 것은 중단으로 바꾼다`() {
        val running = base.assign("b", "s1", "일", "r1")
        assertEquals(running, Json.decodeFromString(FlowChart.serializer(), Json.encodeToString(FlowChart.serializer(), running)))
        assertSame(base, base.stopRunning())
        val session = AgentSession(id = "m", title = "메인", isFolderMain = true, flowChart = running)
        val restored = InterruptedMessages.interrupt(session, InterruptedMessages.RESTARTED, "note")
        assertEquals(FlowStatus.ATTENTION, restored.flowChart?.step("b")?.status())
    }

    @Test
    fun `폴더 배분 카드의 진행 표시를 남기지 않는다`() {
        val card = "<<FOLDER_PLAN>>{\"state\":\"running\",\"items\":[{\"status\":\"running\"},{\"status\":\"done\"}]}<</FOLDER_PLAN>>"
        val closed = InterruptedMessages.closeFolder(card, "중단").orEmpty()
        assertEquals(
            "<<FOLDER_PLAN>>{\"state\":\"cancelled\",\"items\":[{\"status\":\"cancelled\"},{\"status\":\"done\"}]}<</FOLDER_PLAN>>\n\n중단",
            closed
        )
        assertEquals("중단", InterruptedMessages.closeFolder("⏳ 폴더 팀원(2개)에게 작업을 배분하는 중...", "중단"))
    }
}
