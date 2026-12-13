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

    /** 예전 저장분처럼 한 단계에 여러 세션 기록이 있는 차트 (지금은 assign 이 한 세션만 남김) */
    private fun withTasks(vararg t: FlowTask) = base.copy(steps = base.steps.map { if (it.id == "b") it.copy(tasks = t.toList()) else it })

    @Test
    fun `한 단계는 한 세션만 맡아 다른 세션이 지시를 받으면 앞 기록은 사라진다`() {
        val chart = base.assign("b", "s1", "일", "r1").finish("b", "s1", "r1", FLOW_DONE).assign("b", "s2", "다른 일", "r2")
        assertEquals(listOf("s2"), chart.step("b")?.tasks?.map { it.sessionId })
        // 한 세션은 여러 단계를 맡을 수 있음
        val two = base.assign("b", "s1", "일", "r1").assign("c", "s1", "일2", "r1")
        assertEquals(listOf("s1"), two.step("b")?.tasks?.map { it.sessionId })
        assertEquals(listOf("s1"), two.step("c")?.tasks?.map { it.sessionId })
    }

    @Test
    fun `상태는 진행 확인필요 완료 순으로 정한다`() {
        var chart = withTasks(FlowTask("s1", "일", FLOW_RUNNING, "r1"), FlowTask("s2", "일", FLOW_RUNNING, "r1"))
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

    @Test
    fun `정지로 끊긴 기록은 같은 세션이 다른 단계로 새 지시를 받으면 풀린다`() {
        var chart = base.assign("b", "s1", "일", "r1").stopRunning("r1")
        assertEquals(FlowStatus.ATTENTION, chart.step("b")?.status())
        chart = chart.assign("c", "s1", "다음", "r2")
        assertEquals(emptyList<FlowTask>(), chart.step("b")?.tasks)
        assertEquals(FlowStatus.WAITING, chart.step("b")?.status())
    }

    @Test
    fun `단계 없이 간 새 지시도 같은 세션의 낡은 중단 기록은 지운다`() {
        val chart = base.assign("b", "s1", "일", "r1").stopRunning("r1").assign("없는단계", "s1", "다음", "r2")
        assertEquals(FlowStatus.WAITING, chart.step("b")?.status())
    }

    @Test
    fun `같은 단계에서 새 지시가 성공하면 다른 세션의 낡은 실패 기록도 정리한다`() {
        var chart = withTasks(FlowTask("s1", "일", FLOW_RUNNING, "r1"), FlowTask("s2", "일", FLOW_RUNNING, "r1")).stopRunning("r1")
        chart = chart.assign("b", "s3", "다시", "r2").finish("b", "s3", "r2", FLOW_DONE)
        assertEquals(listOf("s3"), chart.step("b")?.tasks?.map { it.sessionId })
        assertEquals(FlowStatus.DONE, chart.step("b")?.status())
    }

    @Test
    fun `같은 실행의 실패는 새 지시가 성공해도 남는다`() {
        var chart = withTasks(FlowTask("s1", "일", FLOW_RUNNING, "r1"), FlowTask("s2", "일", FLOW_RUNNING, "r1"))
        chart = chart.finish("b", "s1", "r1", FLOW_FAILED).finish("b", "s2", "r1", FLOW_DONE)
        assertEquals(FlowStatus.ATTENTION, chart.step("b")?.status())
    }

    @Test
    fun `확인 완료는 중단 실패 기록만 지우고 진행 완료 기록은 둔다`() {
        var chart = withTasks(FlowTask("s1", "일", FLOW_RUNNING, "r1"), FlowTask("s2", "일", FLOW_RUNNING, "r1"), FlowTask("s3", "일", FLOW_RUNNING, "r1"))
        chart = chart.finish("b", "s1", "r1", FLOW_FAILED).finish("b", "s2", "r1", FLOW_DONE).stopRunning("r1")
        chart = chart.clearAttention("b")
        assertEquals(listOf("s2"), chart.step("b")?.tasks?.map { it.sessionId })
        assertEquals(FlowStatus.DONE, chart.step("b")?.status())
    }

    @Test
    fun `수정 시각은 단계가 실제로 바뀐 때만 찍고 예전 저장분도 읽는다`() {
        assertEquals(0L, base.updatedAt.coerceAtMost(0L))
        val renamed = base.rename("b", "새 이름", now = 500L)
        assertEquals(500L, renamed.updatedAt)
        assertSame(renamed, renamed.rename("b", "새 이름", now = 900L))
        assertSame(renamed, renamed.apply(FlowPatch(), now = 900L))
        assertEquals(700L, renamed.assign("a", "s1", "일", "r1", now = 700L).updatedAt)
        assertEquals(800L, renamed.delete("c", now = 800L).updatedAt)
        assertEquals(0L, Json { ignoreUnknownKeys = true }.decodeFromString<FlowChart>("""{"steps":[]}""").updatedAt)
    }

    @Test
    fun `서브 세션이 질문으로 멈추면 완료가 아니라 확인 필요이고 새 지시나 확인 완료로 풀린다`() {
        var chart = base.assign("b", "s1", "일", "r1").finish("b", "s1", "r1", FLOW_ASKING)
        assertEquals(FlowStatus.ATTENTION, chart.step("b")?.status())
        // 같은 세션이 다음 실행에서 지시를 받으면 낡은 질문 기록이 사라진다
        assertEquals(FlowStatus.WAITING, chart.assign("c", "s1", "다음", "r2").step("b")?.status())
        // 사용자가 직접 확인 완료
        assertEquals(FlowStatus.WAITING, chart.clearAttention("b").step("b")?.status())
        // 질문 기록은 새 실행에서 성공하면 정리됨
        chart = chart.assign("b", "s2", "다시", "r2").finish("b", "s2", "r2", FLOW_DONE)
        assertEquals(FlowStatus.DONE, chart.step("b")?.status())
    }

    @Test
    fun `질문 대기는 답을 보내면 진행이 되고 끝나면 결과로 정리된다`() {
        var chart = base.assign("b", "s1", "일", "r1").finish("b", "s1", "r1", FLOW_ASKING)
        assertEquals(setOf("s1"), chart.askingSessions())
        chart = chart.resumeAsking("s1", now = 900L)
        assertEquals(FlowStatus.RUNNING, chart.step("b")?.status())
        assertEquals(emptySet<String>(), chart.askingSessions())
        assertEquals(900L, chart.updatedAt)
        assertEquals(FlowStatus.DONE, chart.settleSession("s1", FLOW_DONE).step("b")?.status())
        assertEquals(FlowStatus.ATTENTION, chart.settleSession("s1", FLOW_FAILED).step("b")?.status())
        assertEquals(FlowStatus.ATTENTION, chart.settleSession("s1", FLOW_ASKING).step("b")?.status())
        // 진행 중인 기록이 없으면 같은 객체
        assertSame(base, base.settleSession("s1", FLOW_DONE))
        assertSame(base, base.resumeAsking("s1"))
    }

    @Test
    fun `답이 성공하면 같은 단계의 낡은 중단 질문 기록도 정리한다`() {
        var chart = base.assign("b", "s0", "옛", "r0").stopRunning("r0")
            .assign("b", "s1", "일", "r1").finish("b", "s1", "r1", FLOW_ASKING).resumeAsking("s1")
        assertEquals(FlowStatus.RUNNING, chart.step("b")?.status())
        chart = chart.settleSession("s1", FLOW_DONE)
        assertEquals(listOf("s1"), chart.step("b")?.tasks?.map { it.sessionId })
    }

    @Test
    fun `새 지시가 오면 질문 대기만 정리하고 다른 기록은 둔다`() {
        val chart = withTasks(FlowTask("s1", "일", FLOW_RUNNING, "r1"), FlowTask("s2", "일", FLOW_RUNNING, "r1"), FlowTask("s3", "일", FLOW_RUNNING, "r1"))
            .finish("b", "s1", "r1", FLOW_ASKING).finish("b", "s2", "r1", FLOW_FAILED).finish("b", "s3", "r1", FLOW_DONE)
        val cleared = chart.clearAsking()
        assertEquals(listOf("s2", "s3"), cleared.step("b")?.tasks?.map { it.sessionId })
        assertSame(cleared, cleared.clearAsking())
    }
    /** 예전 저장분처럼 단계별 시각이 0 인 차트 */
    private val zero = FlowChart(base.steps.map { it.copy(updatedAt = 0L) })

    @Test
    fun `단계별 수정 시각은 바뀐 단계에만 찍히고 예전 저장분은 0이다`() {
        val a = zero.rename("b", "새 이름", now = 500L)
        assertEquals(500L, a.step("b")?.updatedAt)
        assertEquals(0L, a.step("a")?.updatedAt)
        assertEquals(0L, a.step("c")?.updatedAt)
        // 지시 배정·결과·확인 완료도 그 단계만
        val b = a.assign("c", "s1", "일", "r1", now = 600L)
        assertEquals(600L, b.step("c")?.updatedAt)
        assertEquals(500L, b.step("b")?.updatedAt)
        val c = b.finish("c", "s1", "r1", FLOW_FAILED, now = 700L)
        assertEquals(700L, c.step("c")?.updatedAt)
        assertEquals(800L, c.clearAttention("c", now = 800L).step("c")?.updatedAt)
        // 바뀐 것이 없으면 시각도 그대로
        assertSame(c, c.rename("c", "단계 c", now = 900L))
        assertEquals(700L, c.step("c")?.updatedAt)
        // 단계를 지우면 이어받아 연결이 바뀐 뒤 단계만 찍힘
        val d = c.delete("b", now = 1000L)
        assertEquals(1000L, d.step("c")?.updatedAt)
        assertEquals(0L, d.step("a")?.updatedAt)
        assertEquals(1000L, d.updatedAt)
        assertEquals(0L, Json { ignoreUnknownKeys = true }.decodeFromString<FlowChart>("""{"steps":[{"id":"x","title":"옛"}]}""").step("x")?.updatedAt)
    }

    @Test
    fun `새 단계와 중단 처리도 단계별 시각을 찍는다`() {
        val added = zero.apply(FlowPatch(add = listOf(add("d", "c"))), now = 300L)
        assertEquals(300L, added.step("d")?.updatedAt)
        assertEquals(0L, added.step("c")?.updatedAt)
        val running = zero.assign("a", "s1", "일", "r1", now = 400L)
        assertEquals(450L, running.stopRunning("r1", now = 450L).step("a")?.updatedAt)
        assertEquals(0L, running.stopRunning("r1", now = 450L).step("b")?.updatedAt)
    }

    @Test
    fun `질문 대기 세션은 단계 수정 시각과 함께 돌려준다`() {
        val c = FlowChart().apply(FlowPatch(add = listOf(FlowNewStep("s1", "하나")))).assign("s1", "w", "일", "r1", now = 10L)
            .finish("s1", "w", "r1", FLOW_ASKING, now = 50L)
        assertEquals(mapOf("w" to 50L), c.askingSince())
        assertEquals(emptyMap<String, Long>(), c.clearAsking().askingSince())
    }

    @Test
    fun `웹 질문 카드가 뜨면 진행을 질문 대기로 바꾸고 답하면 다시 진행으로 돌린다`() {
        val c = FlowChart().apply(FlowPatch(add = listOf(FlowNewStep("s1", "하나")))).assign("s1", "w", "일", "r1")
        val asked = c.askSession("w")
        assertEquals(setOf("w"), asked.askingSessions())
        assertEquals(emptySet<String>(), asked.resumeAsking("w").askingSessions())
        // 끝난(완료) 기록은 건드리지 않음
        assertEquals(emptySet<String>(), c.finish("s1", "w", "r1", FLOW_DONE).askSession("w").askingSessions())
    }

    @Test
    fun autoRetriedFlagIsClearedWhenStepFinishesDoneAndKeptOnFailure() {
        val c = withTasks(FlowTask("w1", "일", FLOW_FAILED, "r0")).markAutoRetried(setOf("b"))
        assertEquals(true, c.step("b")!!.autoRetried)
        // 다시 실패하면 표시 유지, 완료되면 풀림
        val failed = c.assign("b", "w1", "일", "r1").finish("b", "w1", "r1", FLOW_FAILED)
        assertEquals(true, failed.step("b")!!.autoRetried)
        assertEquals(false, failed.assign("b", "w1", "일", "r2").finish("b", "w1", "r2", FLOW_DONE).step("b")!!.autoRetried)
        // 사용자가 다시 보내면(on=false) 풀림
        assertEquals(false, c.markAutoRetried(setOf("b"), on = false).step("b")!!.autoRetried)
    }

    @Test
    fun retryTaskOnlyForLastFailedOrStoppedTask() {
        assertEquals("w1", withTasks(FlowTask("w1", "일", FLOW_FAILED, "r")).step("b")!!.retryTask()?.sessionId)
        assertEquals("w1", withTasks(FlowTask("w1", "일", FLOW_STOPPED, "r")).step("b")!!.retryTask()?.sessionId)
        assertEquals(null, withTasks(FlowTask("w1", "일", FLOW_ASKING, "r")).step("b")!!.retryTask())
        assertEquals(null, withTasks(FlowTask("w1", "일", FLOW_DONE, "r")).step("b")!!.retryTask())
        assertEquals(null, withTasks(FlowTask("w1", "일", FLOW_RUNNING, "r")).step("b")!!.retryTask())
    }

    @Test
    fun workingOwnerShowsItsStepAsRunningWithoutChangingTheRecord() {
        val recorded = withTasks(FlowTask("w1", "일", FLOW_DONE, "r0"))
        val shown = recorded.withWorkingOwners(setOf("w1"))
        assertEquals(FLOW_RUNNING, shown.step("b")!!.tasks.single().status)
        assertEquals(FLOW_DONE, recorded.step("b")!!.tasks.single().status)
        // 다른 세션이 일하면 그대로, 질문 대기는 진행으로 바꾸지 않음
        assertSame(recorded, recorded.withWorkingOwners(setOf("w9")))
        assertSame(recorded, recorded.withWorkingOwners(emptySet()))
        val asking = withTasks(FlowTask("w1", "일", FLOW_ASKING, "r0"))
        assertEquals(FLOW_ASKING, asking.withWorkingOwners(setOf("w1")).step("b")!!.tasks.single().status)
    }

    @Test
    fun `최신 실행이 모두 끝났으면 앞선 실행의 실패는 셈하지 않고 정리된다`() {
        val chart = withTasks(FlowTask("w1", "일", FLOW_FAILED, "r0"), FlowTask("w2", "일", FLOW_DONE, "r1"))
        assertEquals(FlowStatus.DONE, chart.step("b")?.status())
        val left = chart.step("b")!!.withoutSupersededFailures()
        assertEquals(listOf("w2"), left.tasks.map { it.sessionId })
        // 최신 실행이 아직 끝나지 않았으면 앞선 실패도 함께 셈
        val open = withTasks(FlowTask("w1", "일", FLOW_FAILED, "r0"), FlowTask("w2", "일", FLOW_RUNNING, "r1"))
        assertEquals(FlowStatus.RUNNING, open.step("b")?.status())
        assertSame(open.step("b")!!, open.step("b")!!.withoutSupersededFailures())
    }

    @Test
    fun `정리는 앞선 실패·정지만 빼고 질문 대기와 최신 실행은 둔다`() {
        val chart = withTasks(FlowTask("w1", "일", FLOW_FAILED, "r0"), FlowTask("w3", "일", FLOW_ASKING, "r0"), FlowTask("w2", "일", FLOW_STOPPED, "r0"), FlowTask("w4", "일", FLOW_DONE, "r1"))
        val (tidied, removed) = chart.tidiedSupersededFailures()
        assertEquals(2, removed)
        assertEquals(listOf("w3", "w4"), tidied.step("b")!!.tasks.map { it.sessionId })
        // 바꿀 것이 없으면 같은 객체
        val none = withTasks(FlowTask("w4", "일", FLOW_DONE, "r1"))
        val (same, zero) = none.tidiedSupersededFailures()
        assertSame(none, same)
        assertEquals(0, zero)
    }

    @Test
    fun `한도 재개 시각은 단계 기록에 적히고 같은 값이면 같은 객체`() {
        val chart = withTasks(FlowTask("w1", "일", FLOW_FAILED, "r0"))
        val set = chart.setResumeAt("b", "w1", "r0", 12345L, now = 1L)
        assertEquals(12345L, set.step("b")!!.tasks.single().resumeAt)
        assertEquals(FlowStatus.ATTENTION, set.step("b")?.status())
        assertSame(set, set.setResumeAt("b", "w1", "r0", 12345L, now = 2L))
        assertEquals(0L, set.setResumeAt("b", "w1", "r0", 0L, now = 3L).step("b")!!.tasks.single().resumeAt)
    }

    @Test
    fun `withWorkingOwners는 이미 진행 중 단계가 있으면 과거 완료 단계를 덮어쓰지 않고, 없으면 최신 1개만 진행으로 본다`() {
        val multi = FlowChart(
            steps = listOf(
                FlowStep("s1", "옛날", tasks = listOf(FlowTask("w1", "일1", FLOW_DONE, "r1")), updatedAt = 100L),
                FlowStep("s2", "최근", tasks = listOf(FlowTask("w1", "일2", FLOW_DONE, "r2")), updatedAt = 200L),
                FlowStep("s3", "진행", tasks = listOf(FlowTask("w2", "일3", FLOW_RUNNING, "r3")), updatedAt = 300L),
                FlowStep("s4", "과거", tasks = listOf(FlowTask("w2", "일4", FLOW_DONE, "r2")), updatedAt = 150L)
            )
        )
        val shown = multi.withWorkingOwners(setOf("w1", "w2"))
        assertEquals(FlowStatus.DONE, shown.step("s1")!!.status())
        assertEquals(FlowStatus.RUNNING, shown.step("s2")!!.status())
        assertEquals(FlowStatus.RUNNING, shown.step("s3")!!.status())
        assertEquals(FlowStatus.DONE, shown.step("s4")!!.status())
    }

    @Test
    fun `완료 단계를 archive 하면 활성 단계 상한 12개 여유가 생겨 새 단계를 추가할 수 있다`() {
        val twelve = FlowChart(steps = (1..FLOW_MAX_STEPS).map { FlowStep("s$it", "단계$it", doneAtStart = true) })
        val patched = twelve.apply(
            FlowPatch(
                add = listOf(FlowNewStep("s13", "새 단계")),
                archive = listOf("s1")
            ),
            now = 500L
        )
        assertEquals(1, patched.archivedSteps().size)
        assertEquals("s1", patched.archivedSteps().single().id)
        assertEquals(FLOW_MAX_STEPS, patched.activeSteps().size)
        assertEquals("새 단계", patched.step("s13")?.title)
        val restored = patched.unarchiveStep("s1", now = 600L)
        assertEquals(0, restored.archivedSteps().size)
    }
}

