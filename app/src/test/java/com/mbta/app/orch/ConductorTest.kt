package com.mbta.app.orch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConductorTest {
    private val ids = setOf("s1", "s2")
    private fun block(json: String) = "${ConductorProtocol.OPEN}\n$json\n${ConductorProtocol.CLOSE}"
    private val two = """[{"id":"s1","task":"조사"},{"id":"s2","task":"작성","after":["s1"]}]"""

    @Test
    fun parsesBlockWithCodeHeaderAndTrailingUiText() {
        val r = ConductorProtocol.parse("뼈대\n\n" + block("JSON\n$two") + "\n\n8분 전", ids) as MainReply.Delegate
        assertEquals("뼈대", r.preface)
        assertEquals(listOf("s1", "s2"), r.tasks.map { it.id })
        assertEquals(listOf("s1"), r.tasks[1].after)
    }

    @Test
    fun markerMentionedInProseBeforeTheRealBlockDoesNotBreakIt() {
        // 설명 글에 여는 표시를 먼저 언급하고 진짜 블록을 쓴 답: 예전에는 첫 표시부터 잡혀 `Value ["SUBAGENTS"]` JSON 오류가 났음
        val text = "지침 블록은 ${ConductorProtocol.OPEN} 로 시작합니다.\n\n" + block("```json\n$two\n```")
        val r = ConductorProtocol.parse(text, ids) as MainReply.Delegate
        assertEquals(listOf("s1", "s2"), r.tasks.map { it.id })
        assertTrue(r.preface.contains("로 시작합니다"))
    }

    @Test
    fun plainAnswerIsDirect() {
        assertTrue(ConductorProtocol.parse("42 입니다. <> 는 비교 연산자입니다.", ids) is MainReply.Direct)
        assertTrue(ConductorProtocol.parse("[[SUBAGENTS]] 표시는 쓰지 않았습니다.", ids) is MainReply.Direct)
    }

    @Test
    fun brokenBlocksAreNotTreatedAsFinalAnswer() {
        listOf(
            block("[{id:}]"),
            block("""[{"id":"s9","task":"x"}]"""),
            block("""[{"id":"s1","task":"x"},{"id":"s1","task":"y"}]"""),
            block("""[{"id":"s1","task":"x","after":["s2"]},{"id":"s2","task":"y","after":["s1"]}]"""),
            block("""[{"id":"s1","task":"x","after":["s2"]}]"""),
            "${ConductorProtocol.OPEN}\n[{\"id\":\"s1\",\"task\":\"x\"}"
        ).forEach { assertTrue(it, ConductorProtocol.parse(it, ids) is MainReply.Invalid) }
    }

    @Test
    fun detectsModelMismatchByFamily() {
        assertTrue(ConductorProtocol.modelMismatch("opus", "claude-sonnet-5-5"))
        assertTrue(!ConductorProtocol.modelMismatch("sonnet", "claude-sonnet-5-5"))
        assertTrue(!ConductorProtocol.modelMismatch("", "claude-sonnet-5-5"))
    }

    @Test
    fun instructionsExampleUsesConfiguredIdAndLimitsReportSize() {
        val text = ConductorProtocol.conductorInstructions(listOf(SubDef("s3", "Gemini", "검토")), "medium")
        assertTrue(text.contains("- s3: Gemini — 검토") && text.contains("\"id\":\"s3\""))
        val long = List(5) { SubResult("s${it + 1}", true, "가".repeat(50_000)) }
        assertTrue(ConductorProtocol.reportPrompt(emptyList(), long, 1, 3).length < ConductorProtocol.REPORT_TOTAL_LIMIT + 2_000)
    }

    @Test
    fun hideBlockAlsoHidesUnfinishedBlock() {
        assertEquals("앞", ConductorProtocol.hideBlock("앞\n${ConductorProtocol.OPEN}\n[{\"id\""))
        assertEquals("앞", ConductorProtocol.hideBlock("앞\n" + block(two)))
    }

    private class FakePort(val mainReplies: List<String>, val failing: Set<String> = emptySet(), val outputs: Map<String, String> = emptyMap()) : ConductorPort {
        val mainPrompts = mutableListOf<String>()
        val subCalls = mutableListOf<Pair<String, List<String>>>()
        val progress = mutableListOf<String>()
        override suspend fun askMain(prompt: String, shownSoFar: String): Pair<String, String?> {
            mainPrompts.add(prompt)
            return mainReplies[mainPrompts.size - 1] to null
        }
        override suspend fun runSub(task: SubTask, dependencies: List<SubResult>, round: Int): SubResult {
            subCalls.add(task.id to dependencies.map { it.output })
            return SubResult(task.id, task.id !in failing, outputs[task.id] ?: "결과-${task.id}-$round")
        }
        override fun canRunConcurrently(subId: String) = false
        override fun showProgress(text: String) { progress.add(text) }
    }

    @Test
    fun smallTaskRunsNoSubs() = runBlocking {
        val port = FakePort(listOf("42"))
        val out = Conductor(ids, 3, port).run("질문")
        assertEquals(0, out.subRunCount)
        assertEquals("42", out.transcript)
        assertNull(out.error)
    }

    @Test
    fun delegatesPassesDependencyReviewsAndRedelegates() = runBlocking {
        val port = FakePort(listOf("틀\n" + block(two), "다시\n" + block("""[{"id":"s2","task":"수정"}]"""), "최종 보고"))
        val out = Conductor(ids, 3, port).run("큰 작업")
        assertEquals(listOf("s1", "s2", "s2"), port.subCalls.map { it.first })
        assertEquals(listOf("결과-s1-1"), port.subCalls[1].second)
        assertTrue(port.mainPrompts[1].contains("결과-s2-1"))
        assertEquals(3, out.subRunCount)
        assertTrue(out.transcript.contains("틀") && out.transcript.endsWith("최종 보고"))
        assertTrue(!out.transcript.contains("결과-s1-1"))
    }

    @Test
    fun stopsAtRoundLimit() = runBlocking {
        val again = block("""[{"id":"s1","task":"또"}]""")
        val port = FakePort(listOf(again, again, again))
        val out = Conductor(ids, 2, port).run("x")
        assertTrue(out.hitLimit)
        assertEquals(2, out.subRunCount)
        assertTrue(port.mainPrompts[2].contains("위임 한도"))
    }

    @Test
    fun asksRewriteThenFailsLoudly() = runBlocking {
        val bad = block("[{id:}]")
        val port = FakePort(listOf(bad, bad, bad))
        val out = Conductor(ids, 3, port).run("x")
        assertNotNull(out.error)
        assertEquals(3, port.mainPrompts.size)
        assertEquals(0, out.subRunCount)
    }

    @Test
    fun skipsDependentTaskWhenDependencyFails() = runBlocking {
        val port = FakePort(listOf(block(two), "보고"), failing = setOf("s1"))
        val out = Conductor(ids, 3, port).run("x")
        assertEquals(listOf("s1"), port.subCalls.map { it.first })
        assertEquals(1, out.subRunCount)
        assertTrue(port.mainPrompts[1].contains("실행하지 않았습니다"))
    }

    @Test
    fun checklistShowsStatusPerTaskWithTitleOrFirstLine() {
        val tasks = (ConductorProtocol.parse(block("""[{"id":"s1","title":"자료 조사","task":"긴 설명\n둘째 줄"},{"id":"s2","task":"작성","after":["s1"]}]"""), ids) as MainReply.Delegate).tasks
        assertEquals("자료 조사", tasks[0].title)
        assertEquals("⏳ s1: 자료 조사\n⬜ s2: 작성 (s1 이후)", ConductorProtocol.checklist(tasks, mapOf("s1" to SubStatus.RUNNING)))
        assertEquals("✅ s1: 자료 조사\n⛔ s2: 작성 (s1 이후)", ConductorProtocol.checklist(tasks, mapOf("s1" to SubStatus.DONE, "s2" to SubStatus.SKIPPED)))
        assertEquals("긴 설명", ConductorProtocol.label(tasks[0].copy(title = "")))
    }

    @Test
    fun progressShowsChecklistChangingAsSubsRunAndTranscriptKeepsFinalMarks() = runBlocking {
        val port = FakePort(listOf(block(two), "보고"), failing = setOf("s1"))
        val out = Conductor(ids, 3, port).run("x")
        assertTrue(port.progress.any { it.contains("⏳ s1: 조사") })
        assertTrue(port.progress.any { it.contains("❌ s1: 조사") })
        assertTrue(out.transcript.contains("❌ s1: 조사") && out.transcript.contains("⛔ s2: 작성"))
    }

    @Test
    fun successfulRunEndsWithAllDoneMarks() = runBlocking {
        val port = FakePort(listOf(block(two), "보고"))
        val out = Conductor(ids, 3, port).run("x")
        assertTrue(out.transcript.contains("✅ s1: 조사\n✅ s2: 작성 (s1 이후)"))
    }

    @Test
    fun interpretReadsLastVerdictLineAndNonDoneCountsAsNotOk() {
        val done = ConductorProtocol.interpret(SubResult("s1", true, "본문\n[결과] 완료 — 파일 3개 수정"))
        assertEquals(Triple(true, "완료", "파일 3개 수정"), Triple(done.ok, done.verdict, done.summary))
        val stuck = ConductorProtocol.interpret(SubResult("s1", true, "[결과] 완료 — 처음\n더 해 보니\n[결과] 막힘 - 권한 없음"))
        assertEquals(Triple(false, "막힘", "권한 없음"), Triple(stuck.ok, stuck.verdict, stuck.summary))
        val none = SubResult("s1", true, "줄 없음")
        assertEquals(none, ConductorProtocol.interpret(none))
        // 이미 실패한 결과는 완료라고 써도 성공이 되지 않음
        assertTrue(!ConductorProtocol.interpret(SubResult("s1", false, "[결과] 완료 — 거짓")).ok)
    }

    @Test
    fun stuckSubSkipsDependentAndReportShowsVerdict() = runBlocking {
        val port = FakePort(listOf(block(two), "보고"), outputs = mapOf("s1" to "시도함\n[결과] 막힘 — 테스트 서버 없음"))
        val out = Conductor(ids, 3, port).run("x")
        assertEquals(listOf("s1"), port.subCalls.map { it.first })
        assertTrue(port.mainPrompts[1].contains("### s1 (막힘)"))
        assertTrue(out.transcript.contains("❌ s1: 조사") && out.transcript.contains("⛔ s2: 작성"))
    }

    @Test
    fun subPromptAsksForVerdictLineEveryTime() {
        val def = SubDef("s1", "AI", "")
        listOf(true, false).forEach { first ->
            assertTrue(ConductorProtocol.subPrompt(def, SubTask("s1", "할 일"), emptyList(), first, "").contains("[결과] 완료|막힘|실패"))
        }
    }

    private class SlowOrFlakyPort(val mainReplies: List<String>, val hangs: Set<String> = emptySet(), val failFirst: Set<String> = emptySet()) : ConductorPort {
        val prompts = mutableListOf<String>()
        val calls = mutableListOf<String>()
        override suspend fun askMain(prompt: String, shownSoFar: String): Pair<String, String?> { prompts.add(prompt); return mainReplies[prompts.size - 1] to null }
        override suspend fun runSub(task: SubTask, dependencies: List<SubResult>, round: Int): SubResult {
            calls.add(task.id)
            if (task.id in hangs) kotlinx.coroutines.delay(60_000)
            if (task.id in failFirst && calls.count { it == task.id } == 1) return SubResult(task.id, false, "연결 오류")
            return SubResult(task.id, true, "성공\n[결과] 완료 — 끝")
        }
        override fun canRunConcurrently(subId: String) = false
        override fun showProgress(text: String) {}
    }

    @Test
    fun timedOutSubIsFailedNotRetriedAndSkipsDependents() = runBlocking {
        val port = SlowOrFlakyPort(listOf(block(two), "보고"), hangs = setOf("s1"))
        val out = Conductor(ids, 3, port, subTimeoutMs = 50, subRetries = 2).run("x")
        assertEquals(listOf("s1"), port.calls)
        assertTrue(port.prompts[1].contains("시간 초과") && port.prompts[1].contains("### s1 (실패)"))
        assertTrue(out.transcript.contains("⛔ s2: 작성"))
    }

    @Test
    fun communicationFailureIsRetriedOnceThenSucceeds() = runBlocking {
        val port = SlowOrFlakyPort(listOf(block(two), "보고"), failFirst = setOf("s1"))
        val out = Conductor(ids, 3, port, subRetries = 1).run("x")
        assertEquals(listOf("s1", "s1", "s2"), port.calls)
        assertTrue(out.transcript.contains("✅ s1: 조사\n✅ s2: 작성"))
    }

    @Test
    fun retriesDoNotApplyWhenSubReportedStuck() = runBlocking {
        val port = FakePort(listOf(block(two), "보고"), outputs = mapOf("s1" to "[결과] 막힘 — 불가"))
        Conductor(ids, 3, port, subRetries = 3).run("x")
        assertEquals(listOf("s1"), port.subCalls.map { it.first })
    }

    @Test
    fun userStoppedSubIsNotRetried() = runBlocking {
        // 앱이 사용자 정지를 판정 붙은 실패로 넘기면 다시 보내지 않음
        val port = FakePort(listOf(block(two), "보고"))
        val stopping = object : ConductorPort by port {
            override suspend fun runSub(task: SubTask, dependencies: List<SubResult>, round: Int): SubResult {
                port.runSub(task, dependencies, round)
                return SubResult(task.id, false, "중단했습니다.", verdict = "실패", summary = "사용자 정지")
            }
        }
        Conductor(ids, 3, stopping, subRetries = 3).run("x")
        assertEquals(listOf("s1"), port.subCalls.map { it.first })
    }

    @Test
    fun totalBudgetStopsNewDelegation() = runBlocking {
        var now = 0L
        val port = FakePort(listOf(block("""[{"id":"s1","task":"a"}]"""), block("""[{"id":"s2","task":"b"}]""")))
        val clockPort = object : ConductorPort by port {
            override suspend fun runSub(task: SubTask, dependencies: List<SubResult>, round: Int): SubResult { now += 40 * 60_000L; return port.runSub(task, dependencies, round) }
        }
        val out = Conductor(ids, 5, clockPort, totalBudgetMs = 30 * 60_000L, clock = { now }).run("x")
        assertTrue(out.hitLimit)
        assertEquals(1, out.subRunCount)
        assertTrue(out.transcript.contains("시간 예산(30분)"))
    }
}
