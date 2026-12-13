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
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FlowChart
import com.mbta.app.model.FlowStep
import com.mbta.app.model.FlowTask
import com.mbta.app.model.Project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 질문 답을 받고 끝난 서브의 결과를 메인에 넘기기 (`FolderOrchestrator.handSubResultToMain`) */
class SubAnswerHandOffTest {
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

    private class NoDirect : DirectPort {
        override suspend fun send(request: AgentRequest): AgentReply = error("보내면 안 됨")
        override suspend fun progress(sessionId: String): List<String> = emptyList()
    }

    private class FakeEnv(private val conn: AiConnection) : OrchEnv {
        val sent = mutableListOf<Pair<String, String>>()
        override fun connectionList() = listOf(conn)
        override fun enabledConnections() = listOf(conn)
        override fun projectFor(session: AgentSession) = Project(id = "p", name = "p", workDir = "/d")
        override fun projectContextOn() = false
        override fun currentActiveSessionId() = "m"
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) {}
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) {}
        override fun sendNextQueued(session: AgentSession, conn: AiConnection, prompt: String) { sent.add(session.id to prompt) }
    }

    private fun session(id: String, main: Boolean = false) =
        AgentSession(id = id, projectId = "p", title = id, connectionId = "a", workDir = "/d", isFolderMain = main, mainAiChosen = main)

    private inner class Fixture(chart: FlowChart?) {
        val repo = SessionRepository(FakeStorage(listOf(session("m", main = true), session("w1"), session("w2"))))
        val state = ChatRunState()
        val env = FakeEnv(api)
        val orch = FolderOrchestrator(repo, state, AgentGateway(NoWeb(), NoDirect()), CoroutineScope(Dispatchers.Unconfined), env, {}, {})
        init { repo.updateSession("m") { it.copy(flowChart = chart) } }
        fun queue() = repo.sessions.single { it.id == "m" }.queuedPrompts
    }

    private fun chart(w2Status: String) = FlowChart(steps = listOf(
        FlowStep(id = "s1", title = "가", tasks = listOf(FlowTask("w1", "일", FLOW_DONE, "r0"))),
        FlowStep(id = "s2", title = "나", tasks = listOf(FlowTask("w2", "일", w2Status, "r0")))
    ))

    @Test
    fun idleMainWithNoActiveSubGetsTheResultRightAway() {
        val f = Fixture(chart(FLOW_DONE))
        f.orch.handSubResultToMain("m", "결과1")
        assertEquals(listOf("m" to "결과1"), f.env.sent)
        assertTrue(f.queue().isEmpty())
    }

    @Test
    fun busyMainKeepsEveryResultInItsQueueInsteadOfDroppingThem() {
        val f = Fixture(chart(FLOW_DONE))
        f.state.sendingMap["m"] = true
        f.orch.handSubResultToMain("m", "결과1")
        f.orch.handSubResultToMain("m", "결과2")
        // 예전에는 둘 다 버려졌음: 메인 라운드가 끝날 때 큐에서 차례로 보냄
        assertTrue(f.env.sent.isEmpty())
        assertEquals(listOf("결과1", "결과2"), f.queue())
        assertEquals(listOf("결과1", "결과2"), f.state.queuedPromptsMap["m"])
    }

    @Test
    fun twoWaitingSubsAreBothForwardedNotOnlyTheLast() {
        val f = Fixture(chart(FLOW_ASKING))
        // w1 이 먼저 끝났지만 w2 가 아직 질문 대기: 보내지 않고 큐에 둠
        f.orch.handSubResultToMain("m", "w1 결과")
        assertTrue(f.env.sent.isEmpty())
        assertEquals(listOf("w1 결과"), f.queue())
        // w2 도 끝남: 먼저 온 w1 결과부터 보내고 w2 결과는 다음 차례로 남음 (메인 라운드가 끝나면 이어 보냄)
        f.repo.updateSession("m") { it.copy(flowChart = chart(FLOW_DONE)) }
        f.orch.handSubResultToMain("m", "w2 결과")
        assertEquals(listOf("m" to "w1 결과"), f.env.sent)
        assertEquals(listOf("w2 결과"), f.queue())
    }

    @Test
    fun usersQueuedInstructionStaysAhead() {
        val f = Fixture(chart(FLOW_DONE))
        f.state.queuedPromptsMap["m"] = listOf("사용자 지시")
        f.repo.updateSession("m") { it.copy(queuedPrompts = listOf("사용자 지시")) }
        f.orch.handSubResultToMain("m", "결과1")
        assertEquals(listOf("m" to "사용자 지시"), f.env.sent)
        assertEquals(listOf("결과1"), f.queue())
    }
}
