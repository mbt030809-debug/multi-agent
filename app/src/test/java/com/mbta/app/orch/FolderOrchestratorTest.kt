package com.mbta.app.orch

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.DEFERRED_RESUME_PREFIX
import com.mbta.app.chat.DeferredRound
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
        override fun connectionList() = listOf(conn)
        override fun enabledConnections() = listOf(conn)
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
            mainSessionId: String, specs: List<NewWorkerSpec>, mainConn: AiConnection, mainModel: String
        ): List<Pair<AiConnection, String>> {
            picked.add(specs)
            return specs.map { mainConn to (pickModel ?: mainModel) }
        }
    }

    private fun session(id: String, main: Boolean = false, chart: FlowChart? = null) =
        AgentSession(id = id, projectId = "p", title = id, connectionId = "a", workDir = "/d", isFolderMain = main, flowChart = chart)

    private class Fixture(sessions: List<AgentSession>, script: Map<String, MutableList<Any>>, conn: AiConnection, scope: kotlinx.coroutines.CoroutineScope) {
        val repo = SessionRepository(FakeStorage(sessions))
        val state = ChatRunState()
        val direct = ScriptedDirect(script)
        val env = FakeEnv(conn)
        val cancelledWeb = mutableListOf<String>()
        val orch = FolderOrchestrator(repo, state, AgentGateway(NoWeb(), direct), scope, env, { cancelledWeb.add(it) }, {})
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
        val f = Fixture(listOf(session("m", main = true), session("w1"), session("w2")), script, api, this)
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
    private fun dispatched(task: String) = ChatMessage(id = "u1", role = MessageRole.USER, content = "[메인 배분 · 화면]\n$task")
    private fun failedChart(status: String = FLOW_FAILED, autoRetried: Boolean = false) = FlowChart(
        steps = listOf(FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", status, "r0")), autoRetried = autoRetried))
    )
    private fun sub(id: String, last: ChatMessage? = null, withTask: Boolean = true) =
        session(id).copy(messages = listOfNotNull(if (withTask) dispatched("원래 일") else null, last))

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
    fun retryIsNotSentTwiceWhileMainOrWorkerIsBusy() = runBlocking {
        val script = mutableMapOf<String, MutableList<Any>>("m" to mutableListOf("요약"), "w1" to mutableListOf("완료"))
        val f = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1")), script, api, this)
        assertEquals(RetryOutcome.SENT, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        // 두 번 누름: 메인이 이미 실행 중
        assertEquals(RetryOutcome.BUSY, f.orch.retrySteps(f.s("m"), listOf("s1"), auto = false))
        until { f.state.sendingMap["m"] == false }
        assertEquals(1, f.direct.requests.count { it.sessionId == "w1" })
        // 서브가 응답 중이면 보내지 않음
        val f2 = Fixture(listOf(session("m", main = true, chart = failedChart()), sub("w1")), mutableMapOf(), api, this)
        f2.state.sendingMap["w1"] = true
        assertEquals(RetryOutcome.NOTHING, f2.orch.retrySteps(f2.s("m"), listOf("s1"), auto = false))
        assertTrue(f2.direct.requests.isEmpty())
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

    @Test
    fun lastDispatchedTaskReadsLatestOrchestratorMessage() {
        val msgs = listOf(dispatched("옛 일"), ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = "답"), dispatched("새 일\n둘째 줄"))
        assertEquals("새 일\n둘째 줄", lastDispatchedTask(msgs))
        assertNull(lastDispatchedTask(listOf(ChatMessage(id = "x", role = MessageRole.USER, content = "그냥 말"))))
    }
}

private const val HANG = "__HANG__"
