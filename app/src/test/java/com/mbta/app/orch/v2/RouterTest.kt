package com.mbta.app.orch.v2

import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.chat.v2.OpenTask
import com.mbta.app.chat.v2.Route
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.orch2.TaskState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterTest {
    private val ids = setOf("t1")

    private class Fake(private val answer: String = "", private val delayMs: Long = 0, private val fail: Boolean = false) : RouterBackend {
        var lastSystem = ""
        var lastUser = ""
        override suspend fun complete(system: String, user: String): String {
            lastSystem = system
            lastUser = user
            if (delayMs > 0) delay(delayMs)
            if (fail) throw IllegalStateException("브리지 꺼짐")
            return answer
        }
    }

    private val input = RouterInput("그 작업 어떻게 됐어", listOf(OpenTask("t1", TaskState.RUNNING)), listOf("앞 대화"))

    @Test
    fun parsesCleanJson() {
        val d = parseRouterReply("""{"route":"chat","task_id":"","conf":0.92}""", ids)
        assertEquals(Route.CHAT, d.route)
        assertTrue(d.parsed)
        assertEquals(0.92, d.conf, 1e-9)
    }

    @Test
    fun parsesJsonWrappedInProseAndCode() {
        val d = parseRouterReply("결과입니다:\n```json\n{\"route\":\"new\",\"conf\":0.8}\n```", ids)
        assertEquals(Route.NEW, d.route)
        assertTrue(d.parsed)
    }

    @Test
    fun followWithKnownTaskIdKeepsTaskId() {
        val d = parseRouterReply("""{"route":"follow","task_id":"t1","conf":0.95}""", ids)
        assertEquals(Route.FOLLOW, d.route)
        assertEquals("t1", d.taskId)
    }

    @Test
    fun brokenJsonBecomesUnsureNotParsed() {
        listOf("그냥 글", "{\"route\":", "{route:chat}", "").forEach {
            val d = parseRouterReply(it, ids)
            assertEquals(it, Route.UNSURE, d.route)
            assertFalse(it, d.parsed)
        }
    }

    @Test
    fun routeOutOfRangeBecomesUnsure() {
        val d = parseRouterReply("""{"route":"delete","conf":0.99}""", ids)
        assertEquals(Route.UNSURE, d.route)
        assertTrue(d.parsed.not())
    }

    @Test
    fun lowConfidenceBecomesUnsure() {
        val d = parseRouterReply("""{"route":"new","conf":0.69}""", ids)
        assertEquals(Route.UNSURE, d.route)
        assertTrue(d.parsed)
        assertEquals(Route.NEW, parseRouterReply("""{"route":"new","conf":0.7}""", ids).route)
    }

    @Test
    fun confMissingOrOutOfRangeBecomesUnsure() {
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"new"}""", ids).route)
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"new","conf":1.5}""", ids).route)
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"new","conf":-0.1}""", ids).route)
    }

    @Test
    fun followWithoutTaskIdOrUnknownIdBecomesUnsure() {
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"follow","conf":0.9}""", ids).route)
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"follow","task_id":"","conf":0.9}""", ids).route)
        assertEquals(Route.UNSURE, parseRouterReply("""{"route":"follow","task_id":"t9","conf":0.9}""", ids).route)
    }

    @Test
    fun timeoutBecomesUnsure() = runBlocking {
        val r = Router(Fake(answer = """{"route":"new","conf":0.9}""", delayMs = 200), timeoutMs = 30)
        val d = r.route(input)
        assertEquals(Route.UNSURE, d.route)
        assertFalse(d.parsed)
        assertEquals("제한 시간 초과", d.reason)
    }

    @Test
    fun backendErrorBecomesUnsureWithoutRetry() = runBlocking {
        val fake = Fake(fail = true)
        val d = Router(fake).route(input)
        assertEquals(Route.UNSURE, d.route)
        assertFalse(d.parsed)
    }

    @Test
    fun normalAnswerThroughFakeBackend() = runBlocking {
        val fake = Fake(answer = """{"route":"follow","task_id":"t1","conf":0.9}""")
        val d = Router(fake).route(input)
        assertEquals(Route.FOLLOW, d.route)
        assertEquals("t1", d.taskId)
        assertEquals(ROUTER_SYSTEM_PROMPT, fake.lastSystem)
        assertTrue(fake.lastUser.contains("[열린 작업]"))
    }

    @Test
    fun userPromptKeepsLimitsAndFormat() {
        val many = (1..25).map { OpenTask("t$it", TaskState.QUEUED) }
        val p = buildRouterUserPrompt(RouterInput("질문", many, listOf("1", "2", "3", "4", "5")))
        assertEquals(ROUTER_MAX_TASKS, p.lines().count { it.startsWith("- t") })
        assertEquals(ROUTER_MAX_RECENT, p.lines().count { it.startsWith("- ") && !it.startsWith("- t") })
        assertTrue(p.contains("- t1 | queued"))
    }

    @Test
    fun systemPromptNamesWorkRoutesAndJsonOnly() {
        listOf("new", "follow", "ack", "unsure").forEach { assertTrue(ROUTER_SYSTEM_PROMPT.contains(it)) }
        assertTrue(ROUTER_SYSTEM_PROMPT.contains("\"route\":\"new|follow|ack|unsure\""))
        assertTrue(ROUTER_SYSTEM_PROMPT.contains("JSON"))
        assertTrue(ROUTER_SYSTEM_PROMPT.contains("도구"))
    }

    @Test
    fun bridgeRouterUsesDefaultHaikuWhenNotOverridden() = runBlocking {
        var captured: AgentRequest? = null
        val backend = BridgeRouterBackend { req ->
            captured = req
            AgentReply(text = """{"route":"new","conf":0.9}""")
        }
        val out = backend.complete("sys", "usr")
        assertTrue(out.contains("new"))
        val req = captured!!
        assertEquals("haiku", req.connection.model)
        assertEquals("plan", req.connection.permissionMode)
        assertEquals("low", req.effort)
    }

    @Test
    fun bridgeRouterSupportsApiConnectionWithoutCliEffort() = runBlocking {
        var captured: AgentRequest? = null
        val apiConn = AiConnection(
            id = "gemini-api-1",
            name = "Gemini API",
            kind = ConnectionKind.GEMINI_API,
            model = "gemini-2.5-flash",
            endpointUrl = "https://generativelanguage.googleapis.com",
        )
        val backend = BridgeRouterBackend(resolveConn = { apiConn }) { req ->
            captured = req
            AgentReply(text = """{"route":"ack","conf":0.95}""")
        }
        backend.complete("sys", "usr")
        val req = captured!!
        assertEquals(ConnectionKind.GEMINI_API, req.connection.kind)
        assertEquals("gemini-2.5-flash", req.connection.model)
        assertEquals("", req.effort)
        assertEquals("", req.webKey)
    }
}
