package com.mbta.app.orch

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.chat.ChatRunState
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.SessionStorage
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.MessageRole
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FLOW_STOPPED
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.Project
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        override fun connectionList() = listOf(conn)
        override fun enabledConnections() = listOf(conn)
        override fun projectFor(session: AgentSession) = Project(id = "p", name = "p", workDir = "/d")
        override fun projectContextOn() = false
        override fun currentActiveSessionId() = "m"
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) { notices.add(title) }
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) {}
        override fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String) { sent.add(session.id to prompt) }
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
}

private const val HANG = "__HANG__"
