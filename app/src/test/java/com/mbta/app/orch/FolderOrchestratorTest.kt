package com.mbta.app.orch

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.DEFERRED_RESUME_PREFIX
import com.mbta.app.chat.DeferredRound
import com.mbta.app.chat.isRetryQueueText
import com.mbta.app.chat.retryQueueText
import com.mbta.app.chat.SUPERSEDED_RESULT
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.SessionStorage
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FLOW_STOPPED
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.retryTask
import com.mbta.app.model.Project
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderOrchestratorTest {
    private val api = AiConnection(id = "a", name = "API", kind = ConnectionKind.CLAUDE_API)

    private class FakeStorage(var stored: List<AgentSession>) : SessionStorage {
        override fun loadSessions(): List<AgentSession> = stored
        override fun saveSessions(sessions: List<AgentSession>) { stored = sessions }
    }

    private class NoWeb : WebPort {
        override suspend fun ensureLoaded(key: String, url: String) = error("web")
        override suspend fun readQuestion(key: String): String? = error("web")
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String = error("web")
        override suspend fun showsModel(key: String, model: String): Boolean? = error("web")
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply = error("web")
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 5L
    }

    /** 세션별로 정해 둔 답을 차례로 돌려줌. 답이 예외면 던지고, HANG 이면 취소될 때까지 기다림 */
    private class ScriptedDirect(private val script: Map<String, MutableList<Any>>) : DirectPort {
        val requests = mutableListOf<AgentRequest>()
        var running = 0
        var maxRunning = 0
        override suspend fun send(request: AgentRequest): AgentReply {
            requests.add(request)
            val next = script[request.sessionId]?.removeFirstOrNull() ?: "(없음)"
            if (next is Exception) throw next
            if (next is AgentReply) return next
            if (next == HANG) awaitCancellation()
            running++
            maxRunning = maxOf(maxRunning, running)
            try {
                delay(20)
            } finally {
                running--
            }
            return AgentReply(next as String)
        }
        override suspend fun progress(sessionId: String): List<String> = emptyList()
    }

    private class FakeEnv(private val conn: AiConnection) : OrchEnv {
        val notices = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, String>>()
        var rules = ""
        var online = true
        override fun isOnline() = online
        override suspend fun fetchGlobalRules() = rules
        override fun connectionList() = enabledConnections()
        /** [conn] 말고 더 켜 둔 연결 */
        var others: List<AiConnection> = emptyList()
        override fun enabledConnections() = listOf(conn) + others
        override fun projectFor(session: AgentSession) = Project(id = "p", name = "p", workDir = "/d")
        override fun projectContextOn() = false
        override fun currentActiveSessionId() = "m"
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) { notices.add(title) }
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) {}
        override fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String) { sent.add(session.id to prompt) }
        /** 새 서브 선택: 정해 두면 그 모델, 아니면 기본(메인) */
        var pickModel: String? = null
        val picked = mutableListOf<List<NewWorkerSpec>>()
        override suspend fun pickNewWorkerModels(
            mainSessionId: String, specs: List<NewWorkerSpec>, defaults: List<Pair<AiConnection, String>>
        ): List<Pair<AiConnection, String>> {
            picked.add(specs)
            return defaults.map { (c, m) -> c to (pickModel ?: m) }
        }
    }

    private fun session(id: String, main: Boolean = false, chart: FlowChart? = null) =
        AgentSession(id = id, projectId = "p", title = id, connectionId = "a", workDir = "/d", isFolderMain = main, flowChart = chart)

    private class Fixture(sessions: List<AgentSession>, script: Map<String, MutableList<Any>>, conn: AiConnection, scope: kotlinx.coroutines.CoroutineScope, busyWaitMs: Long = 30_000L) {
        val repo = SessionRepository(FakeStorage(sessions))
        val state = ChatRunState()
        val direct = ScriptedDirect(script)
        val env = FakeEnv(conn)
        val cancelledWeb = mutableListOf<String>()
        /** 시험의 현재 시각(ms). 한도 재개 시각을 넘기려면 이 값을 바꿈 */
        var nowMs = 1797156000000L
        val orch = FolderOrchestrator(repo, state, AgentGateway(NoWeb(), direct), scope, env, { cancelledWeb.add(it) }, {}, busyWaitMs = busyWaitMs, clock = { nowMs })
        fun s(id: String) = repo.sessions.single { it.id == id }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5000L) { while (!condition()) yield() }

    private fun chartOf(vararg tasks: FlowTask) = FlowChart(steps = listOf(FlowStep(id = "s1", title = "단계", tasks = tasks.toList())))

    @Test
    fun cancelTargetsAreOnlyThisRunsWorkers() {
        val chart = chartOf(FlowTask("w2", "일", FLOW_RUNNING), FlowTask("w4", "끝", FLOW_DONE), FlowTask("w5", "질문", FLOW_ASKING))
        val sessions = listOf(session("m", main = true), session("w1"), session("w2"), session("w3"), session("w4"), session("w5"))
        val ids = folderCancelTargets("m", setOf("w1"), chart, sessions).map { it.id }
        assertEquals(listOf("w1", "w2", "w5"), ids)
        // 실행이 끝나 참여 목록이 비어도 차트에서 진행·질문 대기인 서브만
        assertEquals(listOf("w2", "w5"), folderCancelTargets("m", emptySet(), chart, sessions).map { it.id })
        assertEquals(emptyList<String>(), folderCancelTargets("m", emptySet(), null, sessions).map { it.id })
    }

    @Test
    fun cancelFolderLeavesUnrelatedSameFolderSessionRunning() = runBlocking {
        val chart = chartOf(FlowTask("w1", "일", FLOW_RUNNING, "r"))
        val f = Fixture(listOf(session("m", main = true, chart = chart), session("w1"), session("w3")), emptyMap(), api, this)
        val j1 = Job()
        val j3 = Job()
        f.state.activeJobs["w1"] = j1
        f.state.sendingMap["w1"] = true
        f.state.activeJobs["w3"] = j3
        f.state.sendingMap["w3"] = true
        f.state.folderActiveWorkerIds["m"] = setOf("w1")
        val before3 = f.s("w3").messages
        f.orch.cancelFolder(f.s("m"))
        assertTrue(j1.isCancelled)
        assertEquals(false, f.state.sendingMap["w1"])
        assertFalse(j3.isCancelled)
        assertEquals(true, f.state.sendingMap["w3"])
        assertEquals(before3, f.s("w3").messages)
        assertTrue(f.s("w1").messages.isNotEmpty())
        assertEquals(FLOW_STOPPED, f.s("m").flowChart!!.steps[0].tasks[0].status)
        j3.cancel()
    }

    @Test
    fun busyWorkerIsSkippedAndMainIsTold() = runBlocking {
        val plan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일1","stepId":""},{"sessionId":"w2","task":"일2","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"), "w2" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this, busyWaitMs = 30L)
        f.state.sendingMap["w1"] = true
        val userJob = Job()
        f.state.activeJobs["w1"] = userJob
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.direct.requests.size >= 1 }
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.none { it.sessionId == "w1" })
        assertTrue(f.direct.requests.any { it.sessionId == "w2" })
        assertTrue(f.direct.requests.last().prompt.contains(WORKER_BUSY))
        // 사용자가 쓰던 작업은 그대로
        assertEquals(true, f.state.sendingMap["w1"])
        assertTrue(f.state.activeJobs["w1"] === userJob)
        assertTrue(f.s("w1").messages.isEmpty())
        userJob.cancel()
    }

    @Test
    fun unexpectedExceptionUnlocksMainAndShowsSafeError() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(IllegalStateException("key=sk-secret /data/data/x")))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertFalse(f.state.activeJobs.containsKey("m"))
        val last = f.s("m").messages.last()
        assertTrue(last.isError)
        assertTrue(last.content.contains("앱 내부 오류"))
        assertFalse(last.content.contains("sk-secret"))
    }

    @Test
    fun sameWorkerAssignedTwiceIsSentOnce() {
        val a = FolderPlanItem("w1", "w1", "r", "API", "일1", stepId = "s1")
        val b = FolderPlanItem("w1", "w1", "r", "API", "일2", stepId = "s2")
        val c = FolderPlanItem("w2", "w2", "r", "API", "일3")
        val merged = mergeSameWorker(listOf(a, c, b))
        assertEquals(listOf("w1", "w2"), merged.map { it.sessionId })
        assertEquals("일1\n\n일2", merged[0].task)
        assertEquals("s1", merged[0].stepId)
    }

    @Test
    fun sameWorkerKeepsAllItsSteps() {
        val a = FolderPlanItem("w1", "w1", "r", "API", "일1", stepId = "s1")
        val b = FolderPlanItem("w1", "w1", "r", "API", "일2", stepId = "s2")
        val c = FolderPlanItem("w1", "w1", "r", "API", "일3", stepId = "s1")
        val merged = mergeSameWorker(listOf(a, b, c)).single()
        assertEquals(listOf("s1", "s2"), merged.chartSteps())
        assertEquals(listOf(""), FolderPlanItem("w", "w", "r", "API", "일").chartSteps())
    }

    @Test
    fun newWorkersAreParsedWithoutBlankOrDuplicateKeysAndCapped() {
        val many = (1..9).joinToString(",") { """{"key":"n$it","title":"t$it","role":"r$it"}""" }
        val raw = """```json
{"newWorkers":[{"key":"","title":"x"},{"key":"a","title":"가","role":"화면"},{"key":"a","title":"중복"},$many],"assignments":[]}
```"""
        val specs = parseNewWorkers(raw)
        assertEquals(MAX_NEW_WORKERS, specs.size)
        assertEquals(NewWorkerSpec("a", "가", "화면"), specs[0])
        assertEquals(emptyList<NewWorkerSpec>(), parseNewWorkers("그냥 답"))
    }

    @Test
    fun planCreatesNewWorkerAfterModelPickAndSendsItsTask() = runBlocking {
        val plan = """{"summary":"배분","newWorkers":[{"key":"n1","title":"화면 담당","role":"화면"}],"assignments":[{"sessionId":"n1","task":"버튼 만들기","stepId":""},{"sessionId":"w1","task":"API","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.env.pickModel = "sonnet"
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(listOf(listOf(NewWorkerSpec("n1", "화면 담당", "화면"))), f.env.picked)
        val made = f.repo.sessions.single { it.id !in setOf("m", "w1") }
        assertEquals("화면 담당", made.title)
        assertEquals("화면", made.role)
        assertEquals("sonnet", made.selectedModel)
        assertEquals("/d", made.workDir)
        assertFalse(made.isFolderMain)
        // 새 서브와 기존 서브 모두 작업을 받음
        assertTrue(f.direct.requests.any { it.sessionId == made.id && it.prompt.contains("버튼 만들기") })
        assertTrue(f.direct.requests.any { it.sessionId == "w1" })
    }

    @Test
    fun withoutTeamMainStillPlansAndMayAnswerDirectly() = runBlocking {
        val plan = """{"summary":"","assignments":[],"directAnswer":"바로 답"}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan))
        val f = Fixture(listOf(session("m", main = true)), script, api, this)
        f.orch.run(f.s("m"), api, "안녕", "안녕")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.single().prompt.contains("newWorkers"))
        assertEquals("바로 답", f.s("m").messages.last().content)
        assertTrue(f.env.picked.isEmpty())
    }

    @Test
    fun oneStepGoesToOneWorkerAndExistingOwnerKeepsIt() = runBlocking {
        // 차트에서 s1 은 이미 w2 담당. 계획이 s1 을 w1·w3 에 주고 s2 를 w1 에 줘도: s1 은 w2, s2 는 w1
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w2", "옛 일", FLOW_DONE, "r0"))),
            FlowStep(id = "s2", title = "나")
        ))
        val plan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일A","stepId":"s1"},{"sessionId":"w3","task":"일B","stepId":"s1"},{"sessionId":"w1","task":"일C","stepId":"s2"}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"))
        val f = Fixture(listOf(session("m", main = true, chart = chart), session("w1"), session("w2"), session("w3")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val sentTo = f.direct.requests.map { it.sessionId }.filter { it != "m" }.toSet()
        assertEquals(setOf("w1", "w2"), sentTo)
        val toW2 = f.direct.requests.single { it.sessionId == "w2" }.prompt
        assertTrue(toW2.contains("일A") && toW2.contains("일B"))
        val c = f.s("m").flowChart!!
        assertEquals(listOf("w2"), c.step("s1")!!.tasks.map { it.sessionId })
        assertEquals(listOf("w1"), c.step("s2")!!.tasks.map { it.sessionId })
    }

    @Test
    fun summaryWithAssignmentsRunsNextRoundAutomatically() = runBlocking {
        val plan = """{"summary":"1차","assignments":[{"sessionId":"w1","task":"일1","stepId":""}],"directAnswer":""}"""
        val next = """{"summary":"2차","assignments":[{"sessionId":"w1","task":"일2","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, next, "끝"), "w1" to mutableListOf("완료", "완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false && f.direct.requests.count { it.sessionId == "m" } == 3 }
        assertEquals(2, f.direct.requests.count { it.sessionId == "w1" })
        assertTrue(f.direct.requests.any { it.sessionId == "w1" && it.prompt.contains("일2") })
        assertTrue(f.s("m").messages.any { it.content.contains("🔁 다음 라운드") })
        assertTrue(f.s("m").messages.last().content.endsWith("끝"))
    }

    @Test
    fun askingWorkerStopsNextRound() = runBlocking {
        val plan = """{"summary":"1차","assignments":[{"sessionId":"w1","task":"일1","stepId":""}],"directAnswer":""}"""
        val next = """{"summary":"2차","assignments":[{"sessionId":"w1","task":"일2","stepId":""}],"directAnswer":""}"""
        val ask = """어느 쪽? <<ASK>>{"question":"고르기","options":["a","b"]}<</ASK>>"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, next), "w1" to mutableListOf(ask))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertFalse(f.s("m").messages.any { it.content.contains("🔁 다음 라운드") })
    }

    @Test
    fun stepOwnersAreLastTaskOfAliveWorkers() {
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "a"), FlowTask("w2", "b"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("gone", "c"))),
            FlowStep(id = "s3", title = "다")
        ))
        assertEquals(mapOf("s1" to "w2"), stepOwners(chart, setOf("w1", "w2")))
        assertEquals(emptyMap<String, String>(), stepOwners(null, setOf("w1")))
    }

    private val twoWorkerPlan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일1","stepId":""},{"sessionId":"w2","task":"일2","stepId":""}],"directAnswer":""}"""

    @Test
    fun stoppingOneWorkerKeepsOthersAndSummarizes() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"), "w1" to mutableListOf(HANG), "w2" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.direct.requests.any { it.sessionId == "w1" } && f.state.activeJobs["w1"] != null }
        f.state.activeJobs["w1"]!!.cancel()
        until { f.state.sendingMap["m"] == false }
        val summary = f.direct.requests.last()
        assertEquals("m", summary.sessionId)
        assertTrue(summary.prompt.contains(WORKER_STOPPED))
        assertTrue(summary.prompt.contains("완료"))
        assertTrue(f.s("m").messages.last().content.contains("요약"))
    }

    @Test
    fun webSettingsAppliedOnFirstMainRequestOnly() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"))
        val old = ChatMessage(id = "o", role = MessageRole.USER, content = "예전 대화")
        val main = session("m", main = true).copy(messages = listOf(old))
        val f = Fixture(listOf(main, session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val mainReqs = f.direct.requests.filter { it.sessionId == "m" }
        assertEquals(listOf(true, false), mainReqs.map { it.applyWebSettings })
    }

    @Test
    fun workerQueueIsSentAfterFolderRun() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.state.queuedPromptsMap["w1"] = listOf("다음 글")
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.env.sent.contains("w1" to "다음 글"))
        assertFalse(f.state.queuedPromptsMap.containsKey("w1"))
    }

    @Test
    fun exceptionPathSendsMainQueue() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(IllegalStateException("x")))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.state.queuedPromptsMap["m"] = listOf("다음 지시")
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.env.sent.contains("m" to "다음 지시"))
    }

    @Test
    fun cliWorkersInSameFolderRunOneAtATime() = runBlocking {
        val cli = AiConnection(id = "a", name = "CLI", kind = ConnectionKind.TERMUX_CLI)
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"), "w1" to mutableListOf("끝1"), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, cli, this)
        f.orch.run(f.s("m"), cli, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(2, f.direct.requests.count { it.sessionId.startsWith("w") })
        assertEquals(1, f.direct.maxRunning)
    }
    private val onePlan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일1","stepId":"s1"}],"directAnswer":""}"""

    @Test
    fun planFormatErrorOnlyForBrokenPlans() {
        assertNull(planFormatError("그냥 답"))
        assertNull(planFormatError(onePlan))
        assertTrue(planFormatError("""{"assignments":[{"sessionId":"w1","task":"일1"}""") != null)
        assertTrue(planFormatError("""{"assignments":{"sessionId":"w1"}}""") != null)
    }

    @Test
    fun brokenPlanIsRequestedAgainThenRuns() = runBlocking {
        val broken = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일1"}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(broken, onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val mainReqs = f.direct.requests.filter { it.sessionId == "m" }
        assertEquals(3, mainReqs.size)
        assertTrue(mainReqs[1].prompt.contains("[배분 형식 오류]"))
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertTrue(f.s("m").messages.last().content.endsWith("요약"))
    }

    @Test
    fun planWithUnknownWorkerIsRequestedAgain() = runBlocking {
        val wrong = """{"summary":"배분","assignments":[{"sessionId":"없는서브","task":"일1","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(wrong, onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.filter { it.sessionId == "m" }[1].prompt.contains("[배분 형식 오류]"))
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
    }

    @Test
    fun brokenPlanGivesUpAfterTwoRewrites() = runBlocking {
        val broken = """{"assignments":[{"sessionId":"w1","task":"일1"}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(broken, broken, broken, "안 쓰임"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1 + MAX_PLAN_REWRITES, f.direct.requests.count { it.sessionId == "m" })
        assertEquals(0, f.direct.requests.count { it.sessionId == "w1" })
        val last = f.s("m").messages.last()
        assertTrue(last.isError)
        assertTrue(last.content.contains("읽지 못했습니다"))
    }

    @Test
    fun apiWorkerCommErrorIsRetriedOnce() = runBlocking {
        val fail = AgentReply("", error = "연결 끊김")
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf(fail, "완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(2, f.direct.requests.count { it.sessionId == "w1" })
        assertEquals("완료", f.s("w1").messages.last().content)
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun workerErrorWithTextOrSecondFailureIsNotRetriedAgain() = runBlocking {
        val partial = AgentReply("절반 함", error = "도중 실패")
        val fail = AgentReply("", error = "연결 끊김")
        val script = mutableMapOf<String, MutableList<Any>>(
            "m" to mutableListOf(twoWorkerPlan, "요약"),
            "w1" to mutableListOf(partial, "안 쓰임"),
            "w2" to mutableListOf(fail, fail, "안 쓰임")
        )
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertEquals(2, f.direct.requests.count { it.sessionId == "w2" })
    }

    @Test
    fun apiWorkerGetsRulesAndVerdictLine() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf("했음\n[결과] 실패 — 빌드 안 됨"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.env.rules = "전역 규칙"
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val toW1 = f.direct.requests.single { it.sessionId == "w1" }
        assertEquals("전역 규칙", toW1.systemPrompt)
        assertTrue(toW1.prompt.endsWith(SUB_VERDICT_RULE))
        // 서브가 실패로 판정하면 완료로 보이지 않음
        assertEquals(FLOW_FAILED, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun cliWorkerGetsNoAppRules() = runBlocking {
        val cli = AiConnection(id = "a", name = "CLI", kind = ConnectionKind.TERMUX_CLI)
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf("끝"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, cli, this)
        f.env.rules = "전역 규칙"
        f.orch.run(f.s("m"), cli, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals("", f.direct.requests.single { it.sessionId == "w1" }.systemPrompt)
    }

    @Test
    fun subVerdictTakesLastLine() {
        assertEquals("완료", subVerdict("일함\n[결과] 완료 — 끝"))
        assertEquals("막힘", subVerdict("[결과] 완료 — 앞\n더 함\n`[결과] 막힘 — 권한`"))
        assertNull(subVerdict("결과는 좋음"))
    }

    @Test
    fun planWithOnlyUnknownWorkersEndsAsErrorNotRawJson() = runBlocking {
        val wrong = """{"summary":"배분","assignments":[{"sessionId":"없는서브","task":"일1","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(wrong, wrong, wrong))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1 + MAX_PLAN_REWRITES, f.direct.requests.count { it.sessionId == "m" })
        val last = f.s("m").messages.last()
        assertTrue(last.isError)
        assertTrue(last.content.contains("보내지 못했습니다"))
        assertFalse(last.content.contains("assignments"))
    }

    @Test
    fun unknownStepIdDoesNotStealAnotherWorkersTask() = runBlocking {
        // 차트에 없는 단계 id(오타·12개 상한 초과)를 두 서브가 같이 써도 서로의 일을 가로채지 않음
        val plan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일A","stepId":"zz"},{"sessionId":"w2","task":"일B","stepId":"zz"}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"), "w1" to mutableListOf("완료"), "w2" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.single { it.sessionId == "w1" }.prompt.contains("일A"))
        assertTrue(f.direct.requests.single { it.sessionId == "w2" }.prompt.contains("일B"))
    }

    @Test
    fun newWorkerNotUsedByAssignmentsIsNotCreated() = runBlocking {
        val plan = """{"summary":"배분","newWorkers":[{"key":"n1","title":"안 쓰임","role":"x"}],"assignments":[{"sessionId":"w1","task":"일1","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.env.picked.isEmpty())
        assertEquals(2, f.repo.sessions.size)
    }

    @Test
    fun usedNewWorkersKeepsOnlyAssignedKeys() {
        val specs = listOf(NewWorkerSpec("n1", "가", "a"), NewWorkerSpec("n2", "나", "b"))
        val raw = """{"newWorkers":[],"assignments":[{"sessionId":"n2","task":"t"},{"sessionId":"w1","task":"u"}]}"""
        assertEquals(listOf(specs[1]), usedNewWorkers(raw, specs))
        assertEquals(emptyList<NewWorkerSpec>(), usedNewWorkers("그냥 답", specs))
    }

    @Test
    fun workerPromptCarriesGuardRuleBeforeVerdictLine() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val p = f.direct.requests.single { it.sessionId == "w1" }
        assertTrue(p.prompt.contains("일1" + SUB_GUARD_RULE + SUB_VERDICT_RULE))
        assertTrue(p.prompt.contains("<<ASK>>") && p.prompt.contains("commit"))
        assertTrue(p.noShip)
    }

    @Test
    fun lastRoundSummaryTellsMainTheLimitWasReached() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("끝"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘", MAX_ROUNDS, onePlan)
        until { f.state.sendingMap["m"] == false }
        val summary = f.direct.requests.single { it.sessionId == "m" }.prompt
        assertTrue(summary.contains("자동 반복 한도"))
        assertFalse(summary.contains("[배분 규칙]"))
    }

    private val askText = """어느 쪽? <<ASK>>{"question":"고르기","options":["a","b"]}<</ASK>>"""
    private val failReply = AgentReply("", error = "연결 끊김")

    @Test
    fun askedWorkerDefersSummaryAndKeepsFinishedResults() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "안 쓰임"), "w1" to mutableListOf(askText), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        // 취합 요청 없이 계획 한 번뿐, 끝난 서브 결과는 상태에 보관
        assertEquals(1, f.direct.requests.count { it.sessionId == "m" })
        val d = f.state.deferredOf("m").single()
        assertEquals(setOf("w1"), d.pending)
        assertEquals("끝2", d.results["w2"])
        assertTrue(f.s("m").messages.last().content.contains("질문 답 대기 중"))
    }

    @Test
    fun deferredRoundIsSummarizedOnceWhenLastAskerFinishes() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "최종 보고"), "w1" to mutableListOf(askText), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        // 사용자가 답해 서브가 끝남 → 보관분에 합쳐 메인이 한 번만 취합 (서브에게 다시 보내지 않음)
        assertTrue(f.state.settleDeferred("m", "w1", "답 반영 끝", failed = false)!!.ready)
        f.orch.run(f.s("m"), api, "$DEFERRED_RESUME_PREFIX" + "w1' 가 마쳤습니다", "x")
        until { f.state.sendingMap["m"] == false }
        val mainReqs = f.direct.requests.filter { it.sessionId == "m" }
        assertEquals(2, mainReqs.size)
        assertTrue(mainReqs[1].prompt.contains("답 반영 끝") && mainReqs[1].prompt.contains("끝2") && mainReqs[1].prompt.contains("해줘"))
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertEquals(1, f.direct.requests.count { it.sessionId == "w2" })
        assertTrue(f.s("m").messages.last().content.endsWith("최종 보고"))
        assertTrue(f.state.deferredRounds.isEmpty())
    }

    private val twoStepPlan = """{"summary":"배분","assignments":[{"sessionId":"w1","task":"일1","stepId":"s1"},{"sessionId":"w2","task":"일2","stepId":"s2"}],"directAnswer":""}"""
    private fun twoStepChart() = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가"), FlowStep(id = "s2", title = "나")))

    @Test
    fun newInstructionKeepsDeferredRoundAndAskingRecord() = runBlocking {
        val direct = """{"summary":"","assignments":[],"directAnswer":"바로 답"}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoStepPlan, direct), "w1" to mutableListOf(askText), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true, chart = twoStepChart()), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        until { f.state.sendingMap["m"] == false }
        // 새 지시가 와도 보관분과 질문 대기 기록은 그대로
        assertEquals(setOf("w1"), f.state.deferredOf("m").single().pending)
        assertEquals(FLOW_ASKING, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun newWorkOnAskingWorkerSupersedesItInOldRoundAndOldRoundIsSummarizedSeparately() = runBlocking {
        val plan2 = """{"summary":"새","assignments":[{"sessionId":"w1","task":"새 일","stepId":"s1"}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>(
            "m" to mutableListOf(twoStepPlan, plan2, "새 라운드 요약", "예전 라운드 요약"), "w1" to mutableListOf(askText, "새 일 끝"), "w2" to mutableListOf("끝2")
        )
        val f = Fixture(listOf(session("m", main = true, chart = twoStepChart()), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        until { f.state.sendingMap["m"] == false }
        // 새 라운드는 w1 에 일을 줬으므로 예전 보관분에서 w1 은 '대체됨'으로 정리 → 보관분은 준비됨, 메인에게 이어 취합하라는 자동 글이 감
        val old = f.state.deferredOf("m").single()
        assertTrue(old.ready)
        assertEquals(SUPERSEDED_RESULT, old.results["w1"])
        assertTrue(f.env.sent.any { it.first == "m" && it.second.startsWith(DEFERRED_RESUME_PREFIX) })
        // 예전 라운드는 따로 한 번 취합: 새 라운드 결과('새 일 끝')와 섞이지 않음
        f.orch.run(f.s("m"), api, f.env.sent.last { it.first == "m" }.second, "x")
        until { f.state.sendingMap["m"] == false }
        val resumePrompt = f.direct.requests.filter { it.sessionId == "m" }.last().prompt
        assertTrue(resumePrompt.contains(SUPERSEDED_RESULT) && resumePrompt.contains("끝2"))
        assertFalse(resumePrompt.contains("새 일 끝"))
        assertTrue(f.state.deferredRounds.isEmpty())
    }

    @Test
    fun cancelFolderDropsDeferredRounds() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan), "w1" to mutableListOf(askText), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.state.deferredOf("m").size)
        f.orch.cancelFolder(f.s("m"))
        assertTrue(f.state.deferredOf("m").isEmpty())
    }

    @Test
    fun settleDeferredOnlyForPendingSubsAndReadyAfterLast() {
        val state = ChatRunState()
        state.deferredRounds["d1"] = DeferredRound("d1", "m", 1, "지시", "", mapOf("w2" to "끝2"), emptySet(), setOf("w1", "w3"))
        assertNull(state.settleDeferred("m", "w9", "x", false))
        assertNull(state.settleDeferred("zz", "w1", "x", false))
        assertEquals(false, state.settleDeferred("m", "w1", "r1", true)!!.ready)
        val last = state.settleDeferred("m", "w3", "r3", false)!!
        assertTrue(last.ready)
        assertEquals(mapOf("w2" to "끝2", "w1" to "r1", "w3" to "r3"), last.results)
        assertEquals(setOf("w1"), last.failed)
        state.forgetSession("m")
        assertTrue(state.deferredRounds.isEmpty())
    }

    @Test
    fun allWorkersFailedStopsAtThisRoundWithoutNextPlan() = runBlocking {
        val next = """{"summary":"2차","assignments":[{"sessionId":"w1","task":"또","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>(
            "m" to mutableListOf(twoWorkerPlan, next, "안 쓰임"), "w1" to mutableListOf(failReply, failReply), "w2" to mutableListOf(failReply, failReply)
        )
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val mainReqs = f.direct.requests.filter { it.sessionId == "m" }
        assertEquals(2, mainReqs.size)
        assertTrue(mainReqs[1].prompt.contains("모든 서브가 실패"))
        assertFalse(mainReqs[1].prompt.contains("[배분 규칙]"))
        // 취합 답이 배분 JSON 이어도 다음 라운드로 넘어가지 않음
        assertEquals(2, f.direct.requests.count { it.sessionId == "w1" })
        assertFalse(f.s("m").messages.any { it.content.contains("🔁 다음 라운드") })
    }

    @Test
    fun partialFailureStillContinuesToNextRound() = runBlocking {
        val next = """{"summary":"2차","assignments":[{"sessionId":"w2","task":"재작업","stepId":""}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>(
            "m" to mutableListOf(twoWorkerPlan, next, "끝"), "w1" to mutableListOf(failReply, failReply), "w2" to mutableListOf("완료", "완료")
        )
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false && f.direct.requests.count { it.sessionId == "m" } == 3 }
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.s("m").messages.any { it.content.contains("🔁 다음 라운드") })
    }

    // ---- 실패 단계 다시 보내기 (터치·자동) ----
    private fun dispatched(task: String, runId: String = "r0", subId: String = "w1") =
        ChatMessage(id = dispatchMessageId(runId, subId), role = MessageRole.USER, content = "[메인 배분 · 화면]\n$task")
    private fun failedChart(status: String = FLOW_FAILED, autoRetried: Boolean = false) = FlowChart(
        steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", status, "r0")), autoRetried = autoRetried))
    )
    private fun sub(id: String, last: ChatMessage? = null, withTask: Boolean = true) =
        session(id).copy(messages = listOfNotNull(if (withTask) dispatched("원래 일", subId = id) else null, last))

    @Test
    fun touchingFailedStepResendsSameTaskToSameWorkerAndSummarizes() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1")), script, api, this)
        assertEquals(RetryOutcome.SENT, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.single { it.sessionId == "w1" }.prompt.contains("원래 일"))
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertEquals(1, f.direct.requests.count { it.sessionId == "m" })
        assertFalse(f.s("m").flowChart!!.step("s1")!!.autoRetried)
    }

    @Test
    fun retryWhileMainIsBusyQueuesOnceBehindExistingQueueAndIsNotSentTwice() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1")), script, api, this)
        assertEquals(RetryOutcome.SENT, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        // 두 번 누름: 메인이 이미 실행 중이므로 끊거나 대체하지 않고 줄을 섬. 같은 단계는 한 번만
        assertEquals(RetryOutcome.QUEUED, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        assertEquals(RetryOutcome.QUEUED, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = true))
        assertEquals(1, f.s("m").queuedPrompts.size)
        assertTrue(isRetryQueueText(f.s("m").queuedPrompts.single()))
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        // 그 라운드가 같은 단계를 새로 배분했으므로 줄 서 있던 다시 보내기는 필요 없어 줄에서 빠짐 (두 번 보내지 않음)
        assertTrue(f.s("m").queuedPrompts.isEmpty())
        assertTrue(f.env.sent.none { it.first == "m" })
        // 서브가 응답 중이면 보내지 않음
        val f2 = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1")), mutableMapOf(), api, this)
        f2.state.sendingMap["w1"] = true
        assertEquals(RetryOutcome.NOTHING, f2.orch.retrySteps(f2.s("m"), listOf("s1"), auto = false))
        assertTrue(f2.direct.requests.isEmpty())
    }

    @Test
    fun retryBehindQueuedUserPromptDoesNotJumpTheLine() = runBlocking {
        val f = Fixture(listOf(session("m", main = true, chart = failedChart()).copy(queuedPrompts = listOf("사용자 새 지시")), sub("w1")), mutableMapOf(), api, this)
        assertEquals(RetryOutcome.QUEUED, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        assertEquals("사용자 새 지시", f.s("m").queuedPrompts.first())
        assertTrue(isRetryQueueText(f.s("m").queuedPrompts.last()))
        assertTrue(f.direct.requests.isEmpty())
        assertFalse(f.state.sendingMap["m"] == true)
    }

    @Test
    fun queuedRetryDroppedWhenStepGotNewInstructionBeforeItsTurn() = runBlocking {
        // 줄 서 있는 동안 s1 이 다른 라운드에서 새 지시를 받아 완료 → 순서가 와도 보내지 않고 다음 큐 글로 넘어감
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_DONE, "r9")))))
        val f = Fixture(listOf(session("m", main = true, chart = chart), sub("w1")), mutableMapOf(), api, this)
        val marker = retryQueueText(listOf("가"), listOf("s1"))
        f.orch.run(f.s("m"), api, marker, marker)
        assertTrue(f.direct.requests.isEmpty())
        assertFalse(f.state.sendingMap["m"] == true)
    }

    @Test
    fun assigningNewWorkToAStepRemovesItFromQueuedRetries() = runBlocking {
        val marker = retryQueueText(listOf("가"), listOf("s1"))
        val plan = """{"summary":"새","assignments":[{"sessionId":"w1","task":"새 일","stepId":"s1"}],"directAnswer":""}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(plan, "요약"), "w1" to mutableListOf("완료"))
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_FAILED, "r0")))))
        val f = Fixture(listOf(session("m", main = true, chart = chart).copy(queuedPrompts = listOf(marker)), sub("w1")), script, api, this)
        f.state.queuedPromptsMap["m"] = listOf(marker)
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.s("m").queuedPrompts.none { isRetryQueueText(it) })
    }

    @Test
    fun retryWithoutOriginalTaskIsNotSent() = runBlocking {
        val f = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1", withTask = false)), mutableMapOf(), api, this)
        assertEquals(RetryOutcome.NO_TASK, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        assertTrue(f.direct.requests.isEmpty())
        assertFalse(f.state.sendingMap["m"] == true)
    }

    @Test
    fun onlyFailedOrStoppedStepsAreRetryable() = runBlocking {
        // 진행 중 기록은 저장소에서 불러올 때 '앱 재시작으로 중단'(STOPPED)이 되므로 Fixture 대신 차트로 직접 확인
        for (st in listOf(FLOW_DONE, FLOW_ASKING)) {
            val f = Fixture(listOf(session("m", main = true, chart = failedChart(st)), sub("w1")), mutableMapOf(), api, this)
            assertEquals(RetryOutcome.NOTHING, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        }
        assertTrue(failedChart(FLOW_RUNNING).step("s1")!!.retryTask() == null)
        assertTrue(failedChart(FLOW_STOPPED).step("s1")!!.retryTask() != null)
    }

    private fun orchMain(chart: FlowChart) = session("m", main = true, chart = chart).copy(mainAiChosen = true)
    private val netError = ChatMessage(id = "e1", role = MessageRole.ASSISTANT, content = "Remote Control 서버에 연결할 수 없습니다", isError = true)
    private val loginError = ChatMessage(id = "e2", role = MessageRole.ASSISTANT, content = "입력창을 찾을 수 없습니다 (로그인 필요)", isError = true)

    @Test
    fun openingMainAutoResendsRetryableFailureOnceAndMarksIt() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(orchMain(failedChart()), sub("w1", netError)), script, api, this)
        f.orch.onSessionOpened("m")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        // 완료됐으니 표시는 풀림. 다시 실패한 상황(표시가 남은 채 실패)에서는 열어도 더 보내지 않음
        val f2 = Fixture(listOf(orchMain(failedChart(autoRetried = true)), sub("w1", netError)), mutableMapOf(), api, this)
        f2.orch.onSessionOpened("m")
        f2.orch.onSessionOpened("w1")
        assertTrue(f2.direct.requests.isEmpty())
        assertFalse(f2.state.sendingMap["m"] == true)
    }

    @Test
    fun openingSubResendsOnlyThatSubsRetryableSteps() = runBlocking {
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_FAILED, "r0"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w2", "일", FLOW_FAILED, "r0")))
        ))
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약"), "w2" to mutableListOf("완료"))
        val f = Fixture(listOf(orchMain(chart), sub("w1", netError), sub("w2", netError)), script, api, this)
        f.orch.onSessionOpened("w2")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w2" })
        assertEquals(0, f.direct.requests.count { it.sessionId == "w1" })
    }

    @Test
    fun autoResendSkipsUserActionFailuresOfflineAndBusyMain() = runBlocking {
        // 사용자 조치가 필요한 실패(로그인)
        val a = Fixture(listOf(orchMain(failedChart()), sub("w1", loginError)), mutableMapOf(), api, this)
        a.orch.onSessionOpened("m")
        assertTrue(a.direct.requests.isEmpty())
        // 인터넷 연결이 없음
        val b = Fixture(listOf(orchMain(failedChart()), sub("w1", netError)), mutableMapOf(), api, this)
        b.env.online = false
        b.orch.onSessionOpened("m")
        assertTrue(b.direct.requests.isEmpty())
        // 메인이 라운드 실행 중
        val c = Fixture(listOf(orchMain(failedChart()), sub("w1", netError)), mutableMapOf(), api, this)
        c.state.sendingMap["m"] = true
        c.orch.onSessionOpened("m")
        assertTrue(c.direct.requests.isEmpty())
        // 메인 AI 를 고르지 않은 폴더(일반 폴더)는 대상이 아님
        val d = Fixture(listOf(orchMain(failedChart()).copy(mainAiChosen = false), sub("w1", netError)), mutableMapOf(), api, this)
        d.orch.onSessionOpened("m")
        assertTrue(d.direct.requests.isEmpty())
    }

    @Test
    fun autoRetryStepIdsPicksOnlyUnmarkedRetryableFailures() {
        val subs = listOf(sub("w1", netError))
        assertEquals(listOf("s1"), autoRetryStepIds(failedChart(), subs, null) { false })
        assertEquals(emptyList<String>(), autoRetryStepIds(failedChart(autoRetried = true), subs, null) { false })
        assertEquals(emptyList<String>(), autoRetryStepIds(failedChart(), subs, "w2") { false })
        assertEquals(emptyList<String>(), autoRetryStepIds(failedChart(), subs, null) { it == "w1" })
        assertEquals(emptyList<String>(), autoRetryStepIds(failedChart(), listOf(sub("w1", loginError)), null) { false })
        assertEquals(emptyList<String>(), autoRetryStepIds(failedChart(FLOW_DONE), subs, null) { false })
    }

    private fun task(status: String = FLOW_FAILED, runId: String = "r0") = FlowTask("w1", "일", status, runId)
    private fun reply(text: String, error: Boolean = false, id: String = "a1") = ChatMessage(id = id, role = MessageRole.ASSISTANT, content = text, isError = error)

    @Test
    fun verdictSendsOnlyWhenRecordedRunIsLastDispatchAndNotFinished() {
        val interrupted = reply(com.mbta.app.model.InterruptedMessages.RESTARTED, error = true)
        assertEquals(RetryVerdict.Send("원래 일"), retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("원래 일"), interrupted))))
        // 답이 아직 없어도(끊김) 보냄. 정지 안내가 붙은 글도 보냄
        assertEquals(RetryVerdict.Send("원래 일"), retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("원래 일")))))
        assertTrue(retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("원래 일"), reply(com.mbta.app.model.InterruptedMessages.CANCELLED)))) is RetryVerdict.Send)
    }

    @Test
    fun verdictSkipsStaleOrFinishedOrUnknownRuns() {
        // 기록된 실행의 배분 글이 없음(예전 기록)
        assertTrue(retryVerdict(task(runId = "옛"), session("w1").copy(messages = listOf(dispatched("일", runId = "r0")))) is RetryVerdict.Skip)
        // 그 뒤 새 지시를 받음 → 예전 일(리눅스 서브 사건)은 다시 보내지 않음
        val newer = retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("옛 일"), reply("끝"), dispatched("새 일", runId = "r1"))))
        assertEquals(false, (newer as RetryVerdict.Skip).finished)
        // 그 뒤 서브가 일을 마침 → 보내지 않고 완료로 고쳐도 됨
        val done = retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("일"), reply("끝냈습니다"))))
        assertEquals(true, (done as RetryVerdict.Skip).finished)
        // 이어받는 중·사용자가 직접 말함
        assertTrue(retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("일"), reply(com.mbta.app.model.InterruptedMessages.CHECKING)))) is RetryVerdict.Skip)
        assertTrue(retryVerdict(task(), session("w1").copy(messages = listOf(dispatched("일"), ChatMessage(id = "u2", role = MessageRole.USER, content = "직접")))) is RetryVerdict.Skip)
    }

    @Test
    fun touchOnStaleRecordDoesNotResendOldInstruction() = runBlocking {
        // 흐름도엔 예전 실행 r0 의 정지 기록, 서브는 그 뒤 r1 지시를 받아 끝냄 → 다시 보내지 않음
        val msgs = listOf(dispatched("옛 Mermaid 제거"), reply("끝"), dispatched("새 일", runId = "r1"), reply("새 일 끝", id = "a2"))
        val f = Fixture(listOf(session("m", main = true, chart = failedChart(FLOW_STOPPED)), session("w1").copy(messages = msgs)), mutableMapOf(), api, this)
        assertEquals(RetryOutcome.NO_TASK, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        assertTrue(f.direct.requests.isEmpty())
        assertFalse(f.state.sendingMap["m"] == true)
    }

    @Test
    fun touchOnAlreadyFinishedWorkMarksStepDoneInsteadOfResending() = runBlocking {
        val f = Fixture(listOf(session("m", main = true, chart = failedChart(FLOW_STOPPED)), session("w1").copy(messages = listOf(dispatched("일"), reply("끝냈습니다")))), mutableMapOf(), api, this)
        f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false)
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun dispatchMessageIdIsStablePerRunAndWorker() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val runId = f.s("m").flowChart!!.step("s1")!!.tasks.single().runId
        assertTrue(f.s("w1").messages.any { it.id == dispatchMessageId(runId, "w1") && it.content.startsWith("[메인 배분 ·") })
    }

    @Test
    fun busyWorkerIsWaitedForThenSentThenSummarized() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.state.sendingMap["w1"] = true
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        repeat(20) { yield() }
        // 서브가 아직 다른 일을 하는 동안은 보내지도 실패로 끝내지도 않음
        assertTrue(f.direct.requests.none { it.sessionId == "w1" })
        assertEquals(true, f.state.sendingMap["m"])
        f.state.sendingMap["w1"] = false
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertFalse(f.direct.requests.last().prompt.contains(WORKER_BUSY))
    }

    @Test
    fun retryRunLabelIsNotTreatedAsThePreviousInstructionOfTheNextOne() = runBlocking {
        assertTrue(isAutoUserText("$RETRY_RUN_LABEL: 가"))
        assertTrue(isAutoUserText("$DEFERRED_RESUME_PREFIX" + "w1' 가 끝"))
        assertTrue(isAutoUserText("$RESTORED_NOTE_PREFIX 결과"))
        assertFalse(isAutoUserText("리눅스 포팅 이어서 해줘"))
        // 다시 보내기 실행 뒤 보낸 새 지시는 '직전 지시' 안내에 다시 보내기 글을 섞지 않음
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약", "직접 답"))
        val msgs = listOf(
            ChatMessage(id = "u1", role = MessageRole.USER, content = "원래 지시"),
            ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "끝"),
            ChatMessage(id = "u2", role = MessageRole.USER, content = "$RETRY_RUN_LABEL: 가"),
            ChatMessage(id = "a2", role = MessageRole.ASSISTANT, content = "❌ 오류\n\n${com.mbta.app.model.InterruptedMessages.CANCELLED}")
        )
        val f = Fixture(listOf(session("m", main = true).copy(messages = msgs), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        until { f.state.sendingMap["m"] == false }
        val prompt = f.direct.requests.first { it.sessionId == "m" }.prompt
        assertFalse(prompt.contains("직전 지시: $RETRY_RUN_LABEL"))
    }

    @Test
    fun restoredTaskStatusFollowsSubLastMessageAndLeavesRunningOnesAlone() {
        fun sub(vararg m: ChatMessage) = session("w1").copy(messages = m.toList())
        val u = ChatMessage(id = "u", role = MessageRole.USER, content = "일")
        assertEquals(null, restoredTaskStatus(sub(u, reply(com.mbta.app.model.InterruptedMessages.CHECKING)), false))
        assertEquals(null, restoredTaskStatus(sub(u, reply("끝")), true))
        assertEquals(FLOW_DONE, restoredTaskStatus(sub(u, reply("끝")), false))
        assertEquals(FLOW_FAILED, restoredTaskStatus(sub(u, reply("연결 오류", error = true)), false))
        assertEquals(FLOW_FAILED, restoredTaskStatus(sub(u, reply("했음\n[결과] 막힘 — 권한")), false))
        assertEquals(FLOW_ASKING, restoredTaskStatus(sub(u, reply(askText)), false))
        assertEquals(FLOW_STOPPED, restoredTaskStatus(sub(u), false))
        assertEquals(FLOW_STOPPED, restoredTaskStatus(null, false))
    }

    @Test
    fun reconcileSettlesRestoredRunningTaskAndHandsResultToMainOnce() = runBlocking {
        // 앱 재시작 뒤에도 서브 일은 브리지에서 돌았고 이제 끝남: 단계는 완료로, 결과는 메인 취합으로 한 번만 넘어감
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0")))))
        // 재시작 직후 서브는 '확인 중' 줄(이어받을 대화 있음)이고, 진행 기록은 그 덕에 정지로 바뀌지 않음. 새로 읽어 온 결과가 들어온 상황을 만듦
        val ph = ChatMessage(id = "p", role = MessageRole.ASSISTANT, content = "⏳ 배분된 작업을 실행 중...")
        val w1 = session("w1").copy(messages = listOf(dispatched("일"), reply("브리지에서 끝난 결과")))
        val f = Fixture(listOf(orchMain(chart), w1.copy(messages = listOf(dispatched("일"), ph), cliSessionId = "cli-1")), mutableMapOf(), api, this)
        assertEquals(FLOW_RUNNING, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        f.repo.updateSession("w1") { it.copy(messages = w1.messages) }
        f.orch.reconcileRunning()
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        val notes = f.env.sent.filter { it.first == "m" }
        assertEquals(1, notes.size)
        assertTrue(notes.single().second.startsWith(RESTORED_NOTE_PREFIX) && notes.single().second.contains("브리지에서 끝난 결과"))
        f.orch.reconcileRunning()
        assertEquals(1, f.env.sent.count { it.first == "m" })
        // 서브가 아직 응답 중이면 건드리지 않음
        val chart2 = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0")))))
        val f2 = Fixture(listOf(orchMain(chart2), w1.copy(messages = listOf(dispatched("일"), ph), cliSessionId = "cli-1")), mutableMapOf(), api, this)
        f2.repo.updateSession("w1") { it.copy(messages = w1.messages) }
        f2.state.sendingMap["w1"] = true
        f2.orch.reconcileRunning()
        assertEquals(FLOW_RUNNING, f2.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertTrue(f2.env.sent.isEmpty())
    }

    @Test
    fun restartKeepsRereadingSubRunningInsteadOfStoppingIt() {
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w2", "일", FLOW_RUNNING, "r0")))
        ))
        val u = ChatMessage(id = "u", role = MessageRole.USER, content = "[메인 배분 · x]\n일")
        val ph = ChatMessage(id = "p", role = MessageRole.ASSISTANT, content = "⏳ 배분된 작업을 실행 중...")
        val main = session("m", main = true, chart = chart)
        // w1: 브리지 대화가 있어 이어받음(CHECKING), w2: 이어받을 대화가 없어 실제로 중단됨
        val w1 = session("w1").copy(messages = listOf(u, ph), cliSessionId = "cli-1")
        val w2 = session("w2").copy(messages = listOf(u, ph))
        val original = listOf(main, w1, w2)
        val interrupted = original.map { com.mbta.app.model.InterruptedMessages.interrupt(it, com.mbta.app.model.InterruptedMessages.RESTARTED, "앱 재시작") }
        val restored = com.mbta.app.model.InterruptedMessages.keepRereadableRunning(original, interrupted)
        val c = restored.first { it.id == "m" }.flowChart!!
        assertEquals(FLOW_RUNNING, c.step("s1")!!.tasks.single().status)
        assertEquals(FLOW_STOPPED, c.step("s2")!!.tasks.single().status)
    }

    @Test
    fun finishedWorkerNotInViewIsMarkedNewResultButStoppedOneIsNot() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"), "w1" to mutableListOf("완료"), "w2" to mutableListOf(HANG))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["w1"] == false && f.direct.requests.any { it.sessionId == "w2" } }
        until { f.state.unreadDoneSessions["w1"] == true }
        f.orch.cancelFolder(f.s("m"))
        until { f.state.sendingMap["m"] == false }
        assertEquals(true, f.state.unreadDoneSessions["w1"])
        assertEquals(null, f.state.unreadDoneSessions["w2"])
    }

    @Test
    fun subRuleSaysUnverifiableThingsAreNotBlockedAndDefinesTheThreeWords() {
        assertTrue(SUB_VERDICT_RULE.contains(VERDICT_MEANING))
        assertTrue(VERDICT_MEANING.contains("이 환경에서 확인할 수 없는 것(Kotlin 컴파일·CI·폰 확인)은 막힘으로 쓰지 말고"))
        assertTrue(VERDICT_MEANING.contains("막힘은 사용자의 결정이나 외부 조치 없이는") && VERDICT_MEANING.contains("실패는 시도했지만 되지 않았을 때만"))
        // 예전 문구('확인하지 못한 것이 있으면 완료라고 쓰지 않는다')가 서브를 막힘으로 몰았음
        assertFalse(SUB_VERDICT_RULE.contains("완료라고 쓰지 않는다"))
        assertTrue(SUB_VERDICT_RULE.startsWith("\n\n■ 마지막 줄에 `[결과] 완료|막힘|실패"))
    }

    @Test
    fun usageLimitReplyIsShownAsLimitNotFailureOrBlocked() = runBlocking {
        val limit = AgentReply("", error = "You've hit your 5-hour limit · resets 8:10am (UTC)")
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(twoWorkerPlan, "요약"), "w1" to mutableListOf(limit, limit), "w2" to mutableListOf("끝2"))
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val shown = f.s("w1").messages.last()
        assertTrue(shown.content.startsWith("⏳ 사용 한도 초과") && shown.content.contains("실패·막힘이 아닙니다"))
        assertTrue(shown.content.contains("8:10am (UTC)") && shown.content.contains("5-hour limit"))
        // 메인 취합에도 그 문구가 가고, 카드 항목은 ⏳(limit) 이며 실패 라운드 판정에는 들어감
        assertTrue(f.direct.requests.last { it.sessionId == "m" }.prompt.contains("사용 한도 초과"))
        assertTrue(f.s("m").messages.any { it.content.contains("\"sessionId\":\"w1\"") && it.content.contains("\"status\":\"limit\"") })
    }

    @Test
    fun limitSourceOnlyForLimitErrorsOrShortEnglishLimitText() {
        assertEquals("You've hit your 5-hour limit", limitSourceOf("You've hit your 5-hour limit", ""))
        assertNull(limitSourceOf("연결할 수 없습니다", ""))
        assertEquals("You've hit your weekly limit · resets Mon", limitSourceOf(null, "You've hit your weekly limit · resets Mon"))
        // 한국어 '한도' 가 든 정상 답은 한도 초과로 보지 않음
        assertNull(limitSourceOf(null, "한도 설정 화면을 만들었습니다."))
        assertNull(limitSourceOf(null, "x".repeat(400) + " hit your 5-hour limit"))
        assertTrue(limitNotice("hit your 5-hour limit · resets 8:10am (UTC)").contains("리셋(8:10am (UTC))"))
    }


    /** 메인이 직접 답으로 돌려준 배분 JSON(실제 PR #34 합치기 답): directAnswer 안에 이스케이프된 질문 표식 */
    private val directAnswerPlan = """{"summary":"orch-audit-20261212 를 main 에 합치는 PR 을 만들었습니다.","newWorkers":[],"assignments":[],"chart":{"add":[],"rename":[],"link":[]},"directAnswer":"PR #34 를 만들었습니다: https://github.com/mbt030809-debug/multi-agent/pull/34\n\n- **범위:** `main` 보다 5커밋 앞서 있고 뒤처진 것은 없습니다(test229~233). 합치기 충돌 여부는 GitHub 가 아직 계산 중이라 '알 수 없음'으로 나옵니다.\n- **검증:** 브랜치에서 수동으로 돌린 CI 에서 Kotlin 단위 테스트 351건, JS 시험 119건, 릴리즈 APK 빌드가 통과했습니다. 브리지 시험 61건도 통과했습니다. 폰에서는 확인하지 못했습니다.\n- **합치기는 하지 않았습니다.** `main` 에 합치면 CI 가 `v0.8.72-test233` 릴리즈를 만들어 앱 내 업데이트에 바로 뜹니다.\n- **합친 뒤 할 일:** `scripts/mbta-bridge.py` 도 바뀌었으니 Termux 에서 브리지를 다시 시작해야 서브 지침이 반영됩니다. 돌고 있는 오케가 끊길 수 있어 작업이 없을 때 하세요.\n- **APK:** /data/data/com.termux/files/home/storage/downloads/MbtA-0.8.72-test233.apk\n\n<<ASK>>{\"question\":\"PR #34 를 어떻게 할까요?\",\"multiSelect\":false,\"options\":[\"폰에서 확인한 뒤 내가 합치기\",\"지금 main 에 합치기 (릴리즈 v0.8.72-test233 생성됨)\",\"그대로 두기\"]}<</ASK>>"}"""

    @Test
    fun directAnswerShowsOnlyTheAnswerNotTheJson() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(directAnswerPlan))
        val f = Fixture(listOf(session("m", main = true), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "지금 바로 main에 합치는 PR 만들기", "지금 바로 main에 합치는 PR 만들기")
        until { f.state.sendingMap["m"] == false }
        val shown = f.s("m").messages.last()
        assertFalse(shown.isError)
        assertTrue(shown.content.startsWith("PR #34 를 만들었습니다"))
        assertFalse(shown.content.contains("\"summary\"") || shown.content.contains("\"assignments\"") || shown.content.contains("newWorkers"))
        // 질문 표식은 정상 형식으로 남아 질문 카드가 됨
        assertTrue(com.mbta.app.agent.askMarkerRegex.containsMatchIn(shown.content))
        assertEquals(1, f.direct.requests.size)
    }

    @Test
    fun directAnswerWithoutAskAndEmptyDirectAnswerSummaryAreReadable() = runBlocking {
        val plain = """{"summary":"요약","newWorkers":[],"assignments":[],"chart":{"add":[],"rename":[],"link":[]},"directAnswer":"그냥 직접 답"}"""
        val f = Fixture(listOf(session("m", main = true)), mutableMapOf("m" to mutableListOf<Any>(plain)), api, this)
        f.orch.run(f.s("m"), api, "질문", "질문")
        until { f.state.sendingMap["m"] == false }
        assertEquals("그냥 직접 답", f.s("m").messages.last().content)
        val noAnswer = """{"summary":"요약만 있음","assignments":[],"directAnswer":""}"""
        val g = Fixture(listOf(session("m", main = true)), mutableMapOf("m" to mutableListOf<Any>(noAnswer)), api, this)
        g.orch.run(g.s("m"), api, "질문", "질문")
        until { g.state.sendingMap["m"] == false }
        assertFalse(g.s("m").messages.last().content.contains("assignments"))
    }

    @Test
    fun planWithAssignmentsStillRunsWorkersAndSummaryJsonIsReadable() = runBlocking {
        // 배분이 있는 계획은 그대로 서브에게 가고, 취합 단계에서 메인이 JSON(직접 답)으로 답해도 원문이 보고로 나가지 않음
        val summaryJson = """{"summary":"끝","assignments":[],"directAnswer":"모두 끝났습니다"}"""
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, summaryJson), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        val report = f.s("m").messages.last().content
        assertTrue(report.endsWith("모두 끝났습니다"))
        assertFalse(report.contains("\"directAnswer\""))
    }


    @Test
    fun reconcileDoesNotTakeAnOldReplyAsTheResultOfARunThatNeverStarted() = runBlocking {
        // 배분 글 기록 전에 앱이 꺼졌다면 서브의 마지막 글은 예전 답. 그것을 이번 실행 결과로 메인에 넘기면 안 됨
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0")))))
        val old = session("w1").copy(messages = listOf(ChatMessage(id = "old-u", role = MessageRole.USER, content = "옛 지시"), reply("옛 답", id = "old-a")))
        val f = Fixture(listOf(orchMain(chart), old), mutableMapOf(), api, this)
        f.orch.reconcileRunning()
        assertEquals(FLOW_STOPPED, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertTrue(f.env.sent.none { it.first == "m" })
    }

    @Test
    fun restoredProgressLineIsNotAFinishedAnswer() {
        val task = FlowTask("w1", "일", FLOW_RUNNING, "r0")
        val started = session("w1").copy(messages = listOf(dispatched("일"), reply("⏳ 배분된 작업을 실행 중...")))
        assertEquals(FLOW_STOPPED, restoredTaskStatus(started, false, task))
        // 같은 답이라도 진행 문구가 아니라 실제 답이면 완료
        assertEquals(FLOW_DONE, restoredTaskStatus(session("w1").copy(messages = listOf(dispatched("일"), reply("끝났습니다"))), false, task))
    }

    @Test
    fun reconcileNoteWaitsBehindTheUsersQueuedInstruction() = runBlocking {
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0")))))
        // 재시작 직후 서브는 '확인 중' 줄이고(진행 기록 유지), 그 뒤 새로 읽어 온 결과가 들어온 상황
        val ph = ChatMessage(id = "p", role = MessageRole.ASSISTANT, content = "⏳ 배분된 작업을 실행 중...")
        val done = listOf(dispatched("일"), reply("끝"))
        val main = orchMain(chart).copy(queuedPrompts = listOf("사용자 새 지시"))
        val f = Fixture(listOf(main, session("w1").copy(messages = listOf(dispatched("일"), ph), cliSessionId = "cli-1")), mutableMapOf(), api, this)
        f.repo.updateSession("w1") { it.copy(messages = done) }
        f.state.queuedPromptsMap["m"] = listOf("사용자 새 지시")
        f.orch.reconcileRunning()
        // 사용자 글이 먼저 나가고, 자동 결과는 줄 뒤에 남음
        assertEquals("사용자 새 지시", f.env.sent.single().second)
        assertTrue(f.s("m").queuedPrompts.single().startsWith(RESTORED_NOTE_PREFIX))
    }


    private val limitErr = AgentReply("", error = "You've hit your 5-hour limit · resets 8:10am (UTC)")

    @Test
    fun finishedAnswerAfterFailureSettlesTheStepButLimitDoesNot() = runBlocking {
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_FAILED, "r0")))))
        val done = session("w1").copy(messages = listOf(dispatched("일"), reply("직접 끝냈습니다", id = "a2")))
        val f = Fixture(listOf(orchMain(chart), done), mutableMapOf(), api, this)
        f.orch.reconcileRunning()
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        // 한도 문구가 마지막이면 완료로 보지 않음(사용자 확인·리셋 대기)
        val limited = session("w1").copy(messages = listOf(dispatched("일"), reply("You've hit your 5-hour limit · resets 8:10am (UTC)", error = true, id = "a2")))
        val g = Fixture(listOf(orchMain(chart), limited), mutableMapOf(), api, this)
        g.orch.reconcileRunning()
        assertEquals(FLOW_FAILED, g.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun subLimitIsResumedAfterResetOnce() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약", "요약2"), "w1" to mutableListOf(limitErr, "완료"))
        val f = Fixture(listOf(orchMain(chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val resumeAt = f.s("m").flowChart!!.step("s1")!!.tasks.single().resumeAt
        // 리셋 8:10am UTC 다음 날 + 90초 여유
        assertEquals(1797235890000L, resumeAt)
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        // 리셋 전에는 재개하지 않음
        f.orch.reconcileRunning()
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        // 리셋이 지나면 같은 배분 글을 다시 보내고 끝냄
        f.nowMs = resumeAt + 1
        f.orch.reconcileRunning()
        until { f.state.sendingMap["m"] == false && f.direct.requests.count { it.sessionId == "w1" } == 2 }
        assertTrue(f.direct.requests.last { it.sessionId == "w1" }.prompt.contains("일1"))
        val task = f.s("m").flowChart!!.step("s1")!!.tasks.single()
        assertEquals(FLOW_DONE, task.status)
        assertEquals(0L, task.resumeAt)
        // 한 번만: 같은 시각에 다시 점검해도 더 보내지 않음
        f.orch.reconcileRunning()
        assertEquals(2, f.direct.requests.count { it.sessionId == "w1" })
    }

    @Test
    fun mainPlanLimitIsResumedWithTheOriginalInstruction() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(limitErr, onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(orchMain(chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals("해줘", f.s("m").limitResumeText)
        val at = f.s("m").limitResumeAt
        assertTrue(at > 0L)
        f.nowMs = at + 1
        f.orch.reconcileRunning()
        until { f.state.sendingMap["m"] == false && f.direct.requests.count { it.sessionId == "w1" } == 1 }
        assertEquals(0L, f.s("m").limitResumeAt)
        assertTrue(f.s("m").messages.any { it.content.contains(LIMIT_RESUME_PREFIX) || it.content.contains("한도 해제") })
    }

    @Test
    fun newInstructionCancelsScheduledMainResume() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(limitErr, "직접 답", "요약"))
        val f = Fixture(listOf(orchMain(chartOf())), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.s("m").limitResumeAt > 0L)
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        assertEquals(0L, f.s("m").limitResumeAt)
        until { f.state.sendingMap["m"] == false }
    }


    // ---- 재시작·정지·재시도 고장 수정 ----

    /** 재시작 직후 '확인 중'으로 이어받는 서브(진행 기록 유지)를 만든 뒤 결과가 들어온 상태로 바꿈 */
    private fun restoringSub(id: String) = session(id).copy(
        messages = listOf(dispatched("일", subId = id), ChatMessage(id = "p$id", role = MessageRole.ASSISTANT, content = "⏳ 배분된 작업을 실행 중...")),
        cliSessionId = "cli-$id"
    )

    @Test
    fun askingSubDoesNotBlockForwardingRestoredResults() = runBlocking {
        // 1: 질문 대기 서브가 남아 있어도 앱 재시작 뒤 끝난 서브 결과는 메인에 넘어감 (예전에는 영영 막혀 결과를 잃음)
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w2", "일", FLOW_ASKING, "r0")))
        ))
        val f = Fixture(listOf(orchMain(chart), restoringSub("w1"), session("w2")), mutableMapOf(), api, this)
        f.repo.updateSession("w1") { it.copy(messages = listOf(dispatched("일", subId = "w1"), reply("끝난 결과"))) }
        f.orch.reconcileRunning()
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertEquals(FLOW_ASKING, f.s("m").flowChart!!.step("s2")!!.tasks.single().status)
        assertTrue(f.env.sent.single { it.first == "m" }.second.contains("끝난 결과"))
    }

    @Test
    fun restoredResultsWaitForStillRunningSubThenGoTogether() = runBlocking {
        // 1: 아직 도는 서브가 있으면 먼저 끝난 단계를 '완료'로만 바꾸고 잃지 않음 — 모두 끝날 때까지 그대로 두었다가 한꺼번에 넘김
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w3", "일", FLOW_RUNNING, "r0")))
        ))
        val f = Fixture(listOf(orchMain(chart), restoringSub("w1"), restoringSub("w3")), mutableMapOf(), api, this)
        f.repo.updateSession("w1") { it.copy(messages = listOf(dispatched("일", subId = "w1"), reply("첫 결과"))) }
        f.state.sendingMap["w3"] = true
        f.orch.reconcileRunning()
        assertEquals(FLOW_RUNNING, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
        assertTrue(f.env.sent.isEmpty())
        f.state.sendingMap["w3"] = false
        f.repo.updateSession("w3") { it.copy(messages = listOf(dispatched("일", subId = "w3"), reply("둘째 결과"))) }
        f.orch.reconcileRunning()
        val note = f.env.sent.single { it.first == "m" }.second
        assertTrue(note.contains("첫 결과") && note.contains("둘째 결과"))
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun unreattachableCliSubIsSettledStoppedAndOthersAreForwarded() = runBlocking {
        // 9: Termux CLI 서브는 다시 붙을 길이 없음. 브리지에서 돌지 않으면 중단으로 적고 단계를 정지로 — 다른 서브 결과는 메인으로
        val cli = AiConnection(id = "a", name = "CLI", kind = ConnectionKind.TERMUX_CLI)
        val chart = FlowChart(steps = listOf(
            FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0"))),
            FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w2", "일", FLOW_RUNNING, "r0")))
        ))
        val f = Fixture(listOf(orchMain(chart), restoringSub("w1"), restoringSub("w2")), mutableMapOf(), cli, this)
        assertTrue(com.mbta.app.model.InterruptedMessages.isChecking(f.s("w1").messages.last()))
        f.repo.updateSession("w2") { it.copy(messages = listOf(dispatched("일", subId = "w2"), reply("w2 결과"))) }
        f.orch.reconcileRunning()
        until { f.s("m").flowChart!!.step("s1")!!.tasks.single().status == FLOW_STOPPED }
        assertTrue(f.s("w1").messages.last().isError)
        assertEquals(com.mbta.app.model.InterruptedMessages.RESTARTED, f.s("w1").messages.last().content)
        f.orch.reconcileRunning()
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s2")!!.tasks.single().status)
        val note = f.env.sent.single { it.first == "m" }.second
        assertTrue(note.contains("w2 결과"))
    }

    @Test
    fun remoteControlSubWithPendingRequestButNoConversationKeepsRunningOnRestart() {
        // 10: 첫 배분이라 대화 ID 가 없어도 요청 ID 로 다시 붙으므로 단계를 정지로 바꾸지 않음 (다시 붙어 답이 오면 reconcile 이 메인에 넘김)
        val chart = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_RUNNING, "r0")))))
        val ph = ChatMessage(id = "p", role = MessageRole.ASSISTANT, content = "⏳ 배분된 작업을 실행 중...")
        val main = session("m", main = true, chart = chart)
        val w1 = session("w1").copy(messages = listOf(dispatched("일"), ph), pendingRequestId = "req_1")
        val original = listOf(main, w1)
        val interrupted = original.map { com.mbta.app.model.InterruptedMessages.interrupt(it, com.mbta.app.model.InterruptedMessages.RESTARTED, "앱 재시작") }
        val restored = com.mbta.app.model.InterruptedMessages.keepRereadableRunning(original, interrupted)
        assertTrue(com.mbta.app.model.InterruptedMessages.isChecking(restored.first { it.id == "w1" }.messages.last()))
        assertEquals(FLOW_RUNNING, restored.first { it.id == "m" }.flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun stopAndNewInstructionCancelScheduledStepResumes() = runBlocking {
        // 7: 정지·새 지시는 한도로 멈춘 서브 단계의 재개 예약도 취소
        val limited = FlowChart(steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_FAILED, "r0", resumeAt = 5L)))))
        val f = Fixture(listOf(orchMain(limited), sub("w1")), mutableMapOf(), api, this)
        f.orch.cancelFolder(f.s("m"))
        assertEquals(0L, f.s("m").flowChart!!.step("s1")!!.tasks.single().resumeAt)
        val g = Fixture(listOf(orchMain(limited), sub("w1")), mutableMapOf("m" to mutableListOf<Any>("직접 답")), api, this)
        g.orch.run(g.s("m"), api, "새 지시", "새 지시")
        assertEquals(0L, g.s("m").flowChart!!.step("s1")!!.tasks.single().resumeAt)
        until { g.state.sendingMap["m"] == false }
        // 리셋 시각이 지나도 다시 보내지 않음
        g.nowMs = Long.MAX_VALUE / 2
        g.orch.reconcileRunning()
        assertTrue(g.direct.requests.none { it.sessionId == "w1" })
    }

    @Test
    fun stopDropsAutoRetryMarkersButKeepsUserQueue() = runBlocking {
        // 8: 정지 뒤 큐를 이어 보낼 때 앱이 줄 세운 자동 다시 보내기가 실행되지 않게 함
        val auto = retryQueueText(listOf("가"), listOf("s1"), auto = true)
        val manual = retryQueueText(listOf("나"), listOf("s2"))
        val q = listOf("사용자 글", auto, manual)
        val f = Fixture(listOf(orchMain(failedChart()).copy(queuedPrompts = q), sub("w1")), mutableMapOf(), api, this)
        f.state.queuedPromptsMap["m"] = q
        f.orch.cancelFolder(f.s("m"))
        assertEquals(listOf("사용자 글", manual), f.s("m").queuedPrompts)
        assertEquals(listOf("사용자 글", manual), f.state.queuedPromptsMap["m"])
    }

    @Test
    fun skippedBusyStepCanBeRetriedWithItsInstruction() = runBlocking {
        // 11: 서브가 바빠 배분 글을 넣지 못한 단계도 터치로 다시 보낼 수 있음 (예전에는 '배분 글을 찾을 수 없음'으로 늘 건너뜀)
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, "요약", "요약2"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this, busyWaitMs = 30L)
        f.state.sendingMap["w1"] = true
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        val task = f.s("m").flowChart!!.step("s1")!!.tasks.single()
        assertEquals(FLOW_FAILED, task.status)
        assertEquals("일1", task.undelivered)
        assertEquals(RetryVerdict.Send("일1"), retryVerdict(task, f.s("w1")))
        f.state.sendingMap["w1"] = false
        assertEquals(RetryOutcome.SENT, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        until { f.state.sendingMap["m"] == false && f.direct.requests.any { it.sessionId == "w1" } }
        until { f.state.sendingMap["m"] == false }
        assertTrue(f.direct.requests.single { it.sessionId == "w1" }.prompt.contains("일1"))
        assertEquals(FLOW_DONE, f.s("m").flowChart!!.step("s1")!!.tasks.single().status)
    }

    @Test
    fun mainCommErrorIsRetriedOnce() = runBlocking {
        // 12: 메인 계획 요청이 한 번 통신 오류로 끝나도 다시 보내 이어 감
        val fail = AgentReply("", error = "연결 끊김")
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(fail, onePlan, "요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(3, f.direct.requests.count { it.sessionId == "m" })
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        assertFalse(f.s("m").messages.last().isError)
    }

    @Test
    fun failedCollectKeepsSubResultsInQueueWithoutResendingAtOnce() = runBlocking {
        // 12: 재시도 뒤에도 취합이 실패하면 서브 결과를 다시 취합할 글로 큐에 남김 (바로 다시 보내지는 않음)
        val fail = AgentReply("", error = "연결 끊김")
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(onePlan, fail, fail), "w1" to mutableListOf("서브가 한 일"))
        val f = Fixture(listOf(session("m", main = true, chart = chartOf()), session("w1")), script, api, this)
        f.orch.run(f.s("m"), api, "해줘", "해줘")
        until { f.state.sendingMap["m"] == false }
        assertEquals(3, f.direct.requests.count { it.sessionId == "m" })
        val last = f.s("m").messages.last()
        assertTrue(last.isError && last.content.contains("취합 오류") && last.content.contains(RECOLLECT_KEPT_NOTICE))
        val queued = f.s("m").queuedPrompts.single()
        assertTrue(queued.startsWith(RECOLLECT_NOTE_PREFIX) && queued.contains("서브가 한 일"))
        assertTrue(isAutoUserText(queued))
        assertTrue(f.env.sent.isEmpty())
    }

    @Test
    fun lateEndOfStoppedRunDoesNotClearTheNewRunsFlags() = runBlocking {
        // 31: 정지한 예전 실행이 늦게 끝나며 새 실행의 '전송 중'을 지우면 오케가 둘 돌 수 있음
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf(HANG, HANG))
        val f = Fixture(listOf(session("m", main = true)), script, api, this)
        f.orch.run(f.s("m"), api, "첫 지시", "첫 지시")
        until { f.direct.requests.size == 1 }
        // 화면의 정지(ChatRunner.cancelSessionTask)처럼 실행을 빼고 취소한 뒤 바로 새 지시
        val old = f.state.activeJobs.remove("m")!!
        old.cancel()
        f.state.sendingMap["m"] = false
        f.orch.run(f.s("m"), api, "새 지시", "새 지시")
        val current = f.state.activeJobs["m"]!!
        until { old.isCompleted && f.direct.requests.size == 2 }
        assertTrue(f.state.activeJobs["m"] === current)
        assertEquals(true, f.state.sendingMap["m"])
        current.cancel()
        until { f.state.sendingMap["m"] == false }
    }

    @Test
    fun orphanedCheckingSubIsSettledEvenWhenNoStepIsRunning() = runBlocking {
        // 흐름도에 진행 중 단계가 없어도 서브에 낡은 '답 이어받는 중'이 남았으면 정리돼 폴더 배지가 파랑으로 고정되지 않음
        val checkingMsg = ChatMessage(
            id = "chk1",
            role = MessageRole.ASSISTANT,
            content = com.mbta.app.model.InterruptedMessages.CHECKING
        )
        val chart = FlowChart(steps = listOf(FlowStep("s1", "가", tasks = listOf(FlowTask("w1", "일", FLOW_DONE, "r1")))))
        val f = Fixture(listOf(orchMain(chart), session("w1").copy(messages = listOf(checkingMsg))), mutableMapOf(), api, this)
        f.orch.reconcileRunning()
        until { f.s("w1").messages.last().content == com.mbta.app.model.InterruptedMessages.RESTARTED }
        assertEquals(true, f.s("w1").messages.last().isError)
    }

    @Test
    fun newWorkerAiFieldIsParsedWithConnectionIdAlias() {
        val specs = parseNewWorkers("""{"newWorkers":[{"key":"a","ai":" Claude Code "},{"key":"b","connectionId":"c9"},{"key":"c","ai":null},{"key":"d"}],"assignments":[]}""")
        assertEquals(listOf("Claude Code", "c9", "", ""), specs.map { it.ai })
    }

    @Test
    fun newWorkerOpensWithAiNamedByMainAndFallsBackToFolderDefault() = runBlocking {
        val main = orchMain(FlowChart()).copy(subConnectionId = "a", subModel = "sub-model-x", subEffort = "high")
        val plan = """{"summary":"배분","newWorkers":[{"key":"k1","title":"검토","role":"검토","ai":"claude code"},{"key":"k2","title":"기본","role":"구현"},{"key":"k3","title":"없음","role":"기타","ai":"없는AI"}],"assignments":[{"sessionId":"k1","task":"일1"},{"sessionId":"k2","task":"일2"},{"sessionId":"k3","task":"일3"}]}"""
        val f = Fixture(listOf(main), mutableMapOf("m" to mutableListOf<Any>(plan, "취합 완료")), api, this)
        f.env.others = listOf(AiConnection(id = "cc", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL, model = "opus"))
        f.orch.run(main, api, "지시", "지시")
        until { f.state.sendingMap["m"] == false }
        val made = f.repo.sessions.filter { !it.isFolderMain }.associateBy { it.title }
        assertEquals(Triple("cc", "opus", ""), made.getValue("검토").let { Triple(it.connectionId, it.selectedModel, it.selectedEffort) })
        listOf("기본", "없음").forEach { t ->
            assertEquals(Triple("a", "sub-model-x", "high"), made.getValue(t).let { Triple(it.connectionId, it.selectedModel, it.selectedEffort) })
        }
        assertTrue(f.direct.requests.first().prompt.contains("- \"Claude Code\""))
    }

    @Test
    fun newSubSessionUsesFolderSubModelDefaults() = runBlocking {
        val main = orchMain(FlowChart()).copy(
            selectedModel = "main-model",
            subConnectionId = "a",
            subModel = "sub-model-x",
            subEffort = "high"
        )
        val plan = """
            {
              "summary": "새 서브 생성",
              "newWorkers": [{"key": "k1", "title": "새서브", "role": "구현"}],
              "assignments": [{"sessionId": "k1", "task": "일1", "stepId": ""}],
              "directAnswer": ""
            }
        """.trimIndent()
        val script = mutableMapOf<String, MutableList<Any>>(
            "m" to mutableListOf(plan, "취합 완료")
        )
        val f = Fixture(listOf(main), script, api, this)
        f.orch.run(main, api, "지시", "지시")
        until { f.repo.sessions.any { !it.isFolderMain } }
        val created = f.repo.sessions.first { !it.isFolderMain }
        assertEquals("a", created.connectionId)
        assertEquals("sub-model-x", created.selectedModel)
        assertEquals("high", created.selectedEffort)
        until { f.state.sendingMap["m"] == false }
    }

    @Test
    fun activePlanForDisplayShowsOnlyActiveAndDedupsBySession() {
        val donePlan = FolderPlanView(
            state = "done",
            summary = "끝",
            items = listOf(FolderPlanItem("s1", "서브1", "r", "AI", "일1", status = "done"))
        )
        assertNull(activePlanForDisplay(donePlan))

        val mixedPlan = FolderPlanView(
            state = "running",
            summary = "진행",
            items = listOf(
                FolderPlanItem("s1", "서브1", "r", "AI", "완료된 일", status = "done"),
                FolderPlanItem("s1", "서브1", "r", "AI", "대기 일", status = "pending"),
                FolderPlanItem("s1", "서브1", "r", "AI", "지금 하는 일", status = "running"),
                FolderPlanItem("s2", "서브2", "r", "AI", "오류 일", status = "error"),
                FolderPlanItem("s3", "서브3", "r", "AI", "첫 대기", status = "pending"),
                FolderPlanItem("s3", "서브3", "r", "AI", "최신 대기", status = "pending")
            )
        )
        val filtered = activePlanForDisplay(mixedPlan)!!
        assertEquals(listOf("s1" to "지금 하는 일", "s3" to "최신 대기"), filtered.items.map { it.sessionId to it.task })

        val onlyFinishedItems = FolderPlanView(
            state = "running",
            summary = "모두 끝남",
            items = listOf(FolderPlanItem("s1", "서브1", "r", "AI", "일1", status = "done"))
        )
        assertNull(activePlanForDisplay(onlyFinishedItems))
    }

}

private const val HANG = "__HANG__"
