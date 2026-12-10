package com.mbta.app.chat

import com.mbta.app.model.InterruptedMessages
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.SessionStorage
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRunnerTest {
    private val api = AiConnection(id = "a", name = "API", kind = ConnectionKind.CLAUDE_API)
    private val agy = AiConnection(id = "y", name = "agy", kind = ConnectionKind.REMOTE_CONTROL, endpointUrl = "http://127.0.0.1:8765/agy")
    private val bridge = AiConnection(id = "b", name = "브릿지", kind = ConnectionKind.REMOTE_CONTROL, endpointUrl = "http://127.0.0.1:8765/claude")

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

    /** 보낸 요청마다 답을 시험이 직접 정함 */
    private class ManualDirect : DirectPort {
        val requests = mutableListOf<AgentRequest>()
        val replies = mutableListOf<CompletableDeferred<AgentReply>>()
        override suspend fun send(request: AgentRequest): AgentReply {
            val reply = CompletableDeferred<AgentReply>()
            requests.add(request)
            replies.add(reply)
            return reply.await()
        }
        override suspend fun progress(sessionId: String): List<String> = emptyList()
    }

    private class FakeEnv(private val conn: AiConnection) : ChatEnv {
        val notices = mutableListOf<String>()
        val usage = mutableListOf<AgentReply>()
        val orchestrated = mutableListOf<String>()
        var projects = mapOf("p" to Project(id = "p", name = "내 프로젝트", memoryText = "세션 프로젝트 지침"))
        var contextOn = false
        var wiki = ""
        var wikiOn = false
        val wikiQueries = mutableListOf<String>()
        var globalRules = ""
        var skills = mapOf<String, String>()
        override fun wikiRagOn() = wikiOn
        override suspend fun wikiContext(query: String, workDir: String, sessionId: String, explicit: Boolean): String { wikiQueries.add(query); return wiki }
        override suspend fun fetchGlobalRules(): String = globalRules
        override suspend fun fetchSkillContent(name: String): String = skills[name].orEmpty()
        override fun connectionList() = listOf(conn)
        override fun enabledConnections() = listOf(conn)
        override fun projectFor(session: AgentSession) = projects.getValue(session.projectId)
        override fun projectContextOn() = contextOn
        override fun currentActiveSessionId() = "다른 세션"
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) { notices.add(title) }
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) { usage.add(reply) }
        override fun cancelWebRequest(key: String) {}
        var acceptInsert = false
        val inserted = mutableListOf<String>()
        override suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean {
            if (acceptInsert) inserted.add(text)
            return acceptInsert
        }
        override suspend fun cancelBridgeSession(sessionId: String) {}
        override fun startOrchestration(session: AgentSession, conn: AiConnection, textRaw: String, text: String) { orchestrated.add(text) }
        override val webCancelDelayMs = 0L
    }

    /** 웹 답을 시험이 조금씩 흘려보냄 */
    private class ManualWeb : WebPort {
        val prompts = mutableListOf<String>()
        var chunk: (String) -> Unit = {}
        var reply = CompletableDeferred<AgentReply>()
        override suspend fun ensureLoaded(key: String, url: String) {}
        override suspend fun readQuestion(key: String): String? = null
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String) = ""
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply {
            prompts.add(request.prompt)
            chunk = onChunk
            reply = CompletableDeferred()
            return reply.await()
        }
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 5L
    }

    private class Fixture(
        scope: CoroutineScope,
        conn: AiConnection,
        orchestration: Boolean = false,
        web: WebPort = NoWeb(),
        initial: AgentSession? = null
    ) {
        val repo = SessionRepository(FakeStorage(listOf(initial ?: AgentSession(id = "s", projectId = "p", title = "t", connectionId = conn.id, isOrchestration = orchestration))))
        val state = ChatRunState()
        val direct = ManualDirect()
        val env = FakeEnv(conn)
        val runner = ChatRunner(repo, state, AgentGateway(web, direct), scope, env)
        /** 화면이 다시 그려질 때처럼 같은 상태로 새로 만든 실행기 */
        val redrawn = { ChatRunner(repo, state, AgentGateway(web, direct), scope, env) }
        val session get() = repo.sessions.single()
        val texts get() = session.messages.map { it.content }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5000L) { while (!condition()) yield() }

    @Test
    fun sendNowStopsAndSendsAheadOfQueueWhenInsertIsNotPossible() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "대기")
        until { f.direct.replies.size == 1 }
        f.runner.sendNow(f.session, api, "Keep going")
        until { f.direct.replies.size == 2 }
        assertEquals("Keep going", f.direct.requests[1].prompt)
        assertEquals(listOf("대기"), f.state.queuedPromptsMap["s"])
        assertTrue(f.texts.contains(InterruptedMessages.REPLACED))
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("답3"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("하나", "Keep going", "대기"), f.direct.requests.map { it.prompt })
    }

    @Test
    fun sendNowInsertsIntoRunningWebAnswerAndSplitsBubbles() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.REMOTE_WEB, endpointUrl = "https://claude.ai/code")
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.acceptInsert = true
        f.runner.send(f.session, webConn, "하나")
        until { web.prompts.size == 1 }
        web.chunk("앞부분")
        until { f.texts.last() == "앞부분" }
        // 답을 받는 동안 화면이 다시 그려져도 끼워넣어야 함
        f.redrawn().sendNow(f.session, webConn, "추가")
        until { f.texts.size == 4 }
        assertEquals(listOf("추가"), f.env.inserted)
        // 웹이 새 글을 올리기 전에는 앞의 답이 그대로 읽힘
        web.chunk("앞부분")
        web.chunk("앞부분\n이어서")
        until { f.texts.last() == "이어서" }
        web.reply.complete(AgentReply("새 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("하나", "앞부분", "추가", "새 답"), f.texts)
        assertEquals(1, web.prompts.size)
    }

    @Test
    fun queuedMessageIsSentEvenWhenTheAnswerLooksLikeAQuestion() = runBlocking {
        val gemini = AiConnection(id = "g", name = "Gemini", kind = ConnectionKind.GEMINI_WEB, endpointUrl = "https://gemini.google.com/app")
        val web = ManualWeb()
        val f = Fixture(this, gemini, web = web)
        f.runner.send(f.session, gemini, "하나")
        until { web.prompts.size == 1 }
        f.runner.send(f.session, gemini, "대기")
        assertEquals(listOf("대기"), f.state.queuedPromptsMap["s"])
        // 선택지와 질문으로 끝나는 답: 글 모양으로 보류하지 않고 바로 다음 글을 보냄
        web.reply.complete(AgentReply("1. 가\n2. 나\n어느 쪽으로 진행할까요?"))
        until { web.prompts.size == 2 }
        assertEquals(listOf("하나", "대기"), web.prompts)
        // 두 번째 글의 답도 끝내야 시험이 기다리지 않고 끝남
        web.reply.complete(AgentReply("끝"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun messagesWaitWhileQuestionIsOpenAndFollowItInOrder() = runBlocking {
        val f = Fixture(this, api)
        f.runner.onWebQuestion("s", "{\"question\":\"q\"}")
        f.runner.send(f.session, api, "첫째")
        f.runner.send(f.session, api, "둘째")
        assertEquals(listOf("첫째", "둘째"), f.state.queuedPromptsMap["s"])
        assertTrue(f.direct.requests.isEmpty())
        f.runner.onWebQuestion("s", null)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답1"))
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("첫째", "둘째"), f.direct.requests.map { it.prompt })
    }

    @Test
    fun replyIsAppendedAndStateCleared() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        assertEquals(true, f.state.sendingMap["s"])
        f.direct.replies[0].complete(AgentReply("답", inputTokens = 1, outputTokens = 2))
        until { f.state.activeJobs.isEmpty() && f.state.sendingMap["s"] == false }
        assertEquals(listOf("질문", "답"), f.texts)
        assertEquals(1, f.env.usage.size)
        assertEquals(true, f.state.unreadDoneSessions["s"])
        assertEquals(1, f.env.notices.size)
    }

    @Test
    fun messagesSentWhileBusyAreQueuedAndSentInOrder() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "둘")
        f.runner.send(f.session, api, "셋")
        assertEquals(listOf("둘", "셋"), f.state.queuedPromptsMap["s"])
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답1"))
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("답3"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("하나", "둘", "셋"), f.direct.requests.map { it.prompt })
        assertEquals(listOf("하나", "답1", "둘", "답2", "셋", "답3"), f.texts)
    }

    @Test
    fun cancelLeavesNoteAndContinuesWithQueue() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "둘")
        until { f.direct.replies.size == 1 }
        f.runner.cancelSessionTask(f.session, api)
        until { f.direct.replies.size == 2 }
        assertTrue(f.texts.contains(InterruptedMessages.CANCELLED))
        assertEquals("둘", f.direct.requests[1].prompt)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("답2", f.texts.last())
    }

    @Test
    fun sendQueuedNowStopsCurrentAndSendsThatItem() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "둘")
        f.runner.send(f.session, api, "셋")
        until { f.direct.replies.size == 1 }
        f.runner.sendQueuedNow(f.session, api, 1)
        until { f.direct.replies.size == 2 }
        assertEquals("셋", f.direct.requests[1].prompt)
        assertEquals(listOf("둘"), f.state.queuedPromptsMap["s"])
        assertTrue(f.texts.contains(InterruptedMessages.REPLACED))
        assertFalse(f.texts.contains(InterruptedMessages.CANCELLED))
        f.direct.replies[1].complete(AgentReply("답3"))
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun sendQueuedNowSendsOnFirstClickEvenWhenTheStoppedJobClearsSendingItself() = runBlocking {
        // 오케처럼 멈춘 작업이 취소를 받으면 스스로 sendingMap 을 내리는 경우
        val f = Fixture(this, api)
        f.state.sendingMap["s"] = true
        f.state.activeJobs["s"] = launch {
            try { awaitCancellation() } finally { f.state.sendingMap["s"] = false }
        }
        f.runner.setQueue("s", listOf("대기 글"))
        f.runner.sendQueuedNow(f.session, api, 0)
        until { f.direct.replies.size == 1 }
        assertEquals("대기 글", f.direct.requests[0].prompt)
        assertEquals(null, f.state.queuedPromptsMap["s"])
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun sendQueuedNowKeepsTheItemQueuedWhenTheUserPressesStopWhileWaiting() = runBlocking {
        val f = Fixture(this, api)
        f.state.sendingMap["s"] = true
        val gate = CompletableDeferred<Unit>()
        f.state.activeJobs["s"] = launch {
            try { awaitCancellation() } finally { withContext(NonCancellable) { gate.await() } }
        }
        f.runner.setQueue("s", listOf("대기 글"))
        f.runner.sendQueuedNow(f.session, api, 0)
        repeat(20) { yield() }
        // 기다리는 사이 사용자가 정지
        f.runner.cancelSessionTask(f.session, api, drainQueue = false)
        gate.complete(Unit)
        until { f.state.queuedPromptsMap["s"] == listOf("대기 글") }
        assertEquals(0, f.direct.requests.size)
    }

    @Test
    fun deliveredRequestIsNeverResentAutomaticallyEvenIfTheAnswerFails() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = "429 rate limit"))
        until { f.state.sendingMap["s"] == false }
        repeat(200) { yield() }
        assertEquals(listOf("질문"), f.direct.requests.map { it.prompt })
        assertTrue(f.session.messages.last().isError)
    }

    @Test
    fun permanentErrorDoesNotRetry() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = "invalid api key"))
        until { f.state.sendingMap["s"] == false }
        repeat(200) { yield() }
        assertEquals(1, f.direct.requests.size)
    }

    @Test
    fun wikiHintIsPrependedButNothingIsFetchedUntilTheAiAsks() = runBlocking {
        val f = Fixture(this, agy)
        f.env.wikiOn = true
        f.runner.send(f.session, agy, "질문")
        until { f.direct.replies.size == 1 }
        assertEquals(WikiLookup.HINT + "\n\n질문", f.direct.requests[0].prompt)
        assertTrue(f.env.wikiQueries.isEmpty())
        assertEquals("질문", f.session.messages.first { it.role == MessageRole.USER }.content)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }
    @Test
    fun nativeToolConnectionsGetWikiToolsInsteadOfTheTextHint() = runBlocking {
        for (conn in listOf(api, bridge)) {
            val f = Fixture(this, conn)
            f.env.wikiOn = true
            f.runner.send(f.session, conn, "질문")
            until { f.direct.replies.size == 1 }
            assertEquals("질문", f.direct.requests[0].prompt)
            assertTrue(f.direct.requests[0].wikiTools)
            f.direct.replies[0].complete(AgentReply("답"))
            until { f.state.sendingMap["s"] == false }
        }
        val a = Fixture(this, agy)  // agy 는 도구가 없어 표식 안내를 씀
        a.env.wikiOn = true
        a.runner.send(a.session, agy, "질문")
        until { a.direct.replies.size == 1 }
        assertFalse(a.direct.requests[0].wikiTools)
        a.direct.replies[0].complete(AgentReply("답"))
        until { a.state.sendingMap["s"] == false }
    }
    @Test
    fun noWikiToolsWhenTheSettingIsOff() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        assertFalse(f.direct.requests[0].wikiTools)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }
    @Test
    fun noWikiHintWhenTheSettingIsOff() = runBlocking {
        val f = Fixture(this, agy)
        f.runner.send(f.session, agy, "질문")
        until { f.direct.replies.size == 1 }
        assertEquals("질문", f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("[[WIKI: 배터리]]"))  // 꺼져 있으면 조회하지 않고 그대로 보여줌
        until { f.state.sendingMap["s"] == false }
        assertEquals(1, f.direct.requests.size)
        assertTrue(f.env.wikiQueries.isEmpty())
    }
    @Test
    fun bridgeSessionGetsTheWikiHintOnlyOncePerRun() = runBlocking {
        val f = Fixture(this, agy)
        f.env.wikiOn = true
        f.runner.send(f.session, agy, "하나")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답1"))
        until { f.state.sendingMap["s"] == false }
        f.runner.send(f.session, agy, "둘")
        until { f.direct.replies.size == 2 }
        assertTrue(f.direct.requests[0].prompt.startsWith(WikiLookup.HINT))
        assertEquals("둘", f.direct.requests[1].prompt)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }
    @Test
    fun aiAskedLookupFetchesTheWikiAndSendsTheResultByItself() = runBlocking {
        val f = Fixture(this, agy)
        f.env.wikiOn = true
        f.env.wiki = "[작업 위키: 참고]\n- 배터리 기록"
        f.runner.send(f.session, agy, "배터리 왜 닳아?")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("[[WIKI: 배터리 절전]]"))
        until { f.direct.replies.size == 2 }
        assertEquals(listOf("배터리 절전"), f.env.wikiQueries)
        val second = f.direct.requests[1].prompt
        assertTrue(second.contains("[위키 조회 결과: 배터리 절전]") && second.contains("- 배터리 기록"))
        // 한 턴에 한 번만: 조회 결과를 받은 뒤 또 조회를 요청해도 되풀이하지 않고 그 답을 보여줌
        f.direct.replies[1].complete(AgentReply("[[WIKI: 또 조회]]"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(2, f.direct.requests.size)
        assertEquals(listOf("배터리 절전"), f.env.wikiQueries)
    }
    @Test
    fun lookupWithNoRecordsStillAnswersInsteadOfStalling() = runBlocking {
        val f = Fixture(this, agy)
        f.env.wikiOn = true
        f.runner.send(f.session, agy, "질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("[[WIKI: 없는 주제]]"))
        until { f.direct.replies.size == 2 }
        assertTrue(f.direct.requests[1].prompt.contains("관련 기록 없음"))
        f.direct.replies[1].complete(AgentReply("모르겠습니다"))
        until { f.state.sendingMap["s"] == false }
    }
    @Test
    fun projectContextComesFromTheSessionsProject() = runBlocking {
        val f = Fixture(this, api)
        f.env.contextOn = true
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        assertTrue(f.direct.requests[0].prompt.contains("세션 프로젝트 지침"))
        assertEquals("질문", f.session.messages.first { it.role == MessageRole.USER }.content)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun orchestrationSessionIsHandedOverAndAttachmentMarkerIsRemoved() = runBlocking {
        val f = Fixture(this, api, orchestration = true)
        f.runner.send(f.session, api, "해줘<<ATT>>파일 본문<</ATT>>")
        assertEquals(listOf("해줘"), f.env.orchestrated)
        assertTrue(f.direct.requests.isEmpty())
        assertFalse(f.state.sendingMap["s"] == true)
    }

    @Test
    fun bridgeSendCarriesRequestIdAndKeepsItUntilTheAnswerArrives() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "안녕")
        until { f.direct.replies.size == 1 }
        val id = f.direct.requests[0].requestId
        assertTrue(id.isNotBlank())
        assertFalse(f.direct.requests[0].reattach)
        // 응답을 기다리는 동안 세션에 남아 있어야 앱을 다시 켜도 같은 작업에 붙을 수 있음
        assertEquals(id, f.session.pendingRequestId)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("", f.session.pendingRequestId)
    }

    @Test
    fun eachBridgeSendGetsItsOwnRequestId() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "하나")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답1"))
        until { f.state.sendingMap["s"] == false }
        f.runner.send(f.session, bridge, "둘")
        until { f.direct.replies.size == 2 }
        assertTrue(f.direct.requests[0].requestId != f.direct.requests[1].requestId)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun apiSendHasNoRequestId() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "안녕")
        until { f.direct.replies.size == 1 }
        assertEquals("", f.direct.requests[0].requestId)
        assertEquals("", f.session.pendingRequestId)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun cancellingClearsPendingRequestId() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "안녕")
        until { f.direct.replies.size == 1 }
        f.runner.cancelSessionTask(f.session, bridge)
        assertEquals("", f.session.pendingRequestId)
    }

    private fun interruptedBridgeSession(requestId: String) = AgentSession(
        id = "s", projectId = "p", title = "t", connectionId = bridge.id, cliSessionId = "cli",
        pendingRequestId = requestId,
        messages = listOf(
            com.mbta.app.model.ChatMessage(id = "u1", role = MessageRole.USER, content = "강제설치"),
            com.mbta.app.model.ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = InterruptedMessages.CHECKING)
        )
    )

    @Test
    fun reattachAsksTheSameRequestInsteadOfSendingAgain() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_x"))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        val req = f.direct.requests.single()
        assertTrue(req.reattach)
        assertEquals("req_x", req.requestId)
        assertEquals("", req.prompt)
        assertEquals(true, f.state.sendingMap["s"])
        f.direct.replies[0].complete(AgentReply("설치 끝"))
        until { f.state.sendingMap["s"] == false }
        // 글이 새로 생기지 않고 기존 답 칸이 채워짐
        assertEquals(listOf("강제설치", "설치 끝"), f.texts)
        assertEquals("", f.session.pendingRequestId)
        assertTrue(f.env.notices.any { it.contains("응답 완료") })
        assertEquals(1, f.direct.requests.size)
    }

    @Test
    fun reattachOfOrchestrationShowsMainsAnswerWithoutBlockAndExplainsTheStop() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_o").copy(isOrchestration = true))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("먼저 조사하겠습니다.\n[[SUBAGENTS]]\n[{\"id\":\"s1\",\"task\":\"조사\"}]\n[[/SUBAGENTS]]"))
        until { f.state.sendingMap["s"] == false }
        val shown = f.texts.last()
        assertTrue(shown.startsWith("먼저 조사하겠습니다."))
        assertTrue(!shown.contains("SUBAGENTS") && shown.contains("'계속'"))
        assertEquals("", f.session.pendingRequestId)
    }

    @Test
    fun reattachWithoutPendingRequestDoesNothing() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession(""))
        f.runner.reattach(f.session, bridge)
        yield()
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(null, f.state.sendingMap["s"])
    }

    @Test
    fun reattachWhenBridgeLostTheJobShowsRetryNoticeAndClears() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_y"))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply(text = "", error = "job not found"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("⚠️ 응답을 받지 못했습니다. 다시 시도해 주세요.", f.texts.last())
        assertTrue(f.session.messages.last().isError)
        assertEquals("", f.session.pendingRequestId)
        assertEquals(1, f.direct.requests.size)
    }

    @Test
    fun reattachAddsAnswerBubbleWhenNoneWasSaved() = runBlocking {
        val noAnswer = interruptedBridgeSession("req_z").let { it.copy(messages = it.messages.take(1)) }
        val f = Fixture(this, bridge, initial = noAnswer)
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("늦게 온 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("강제설치", "늦게 온 답"), f.texts)
    }

    @Test
    fun reattachTransientFailureKeepsRequestIdForRetry() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_t"))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply(text = "", error = "로컬 브릿지 상태 조회가 연속 25회 실패해 중단했습니다."))
        until { f.state.sendingMap["s"] == false }
        // 답이 브릿지에 남아 있을 수 있으므로 요청 ID 를 지우지 않고 '이어받는 중' 으로 되돌림
        assertEquals("req_t", f.session.pendingRequestId)
        assertEquals(InterruptedMessages.CHECKING, f.texts.last())
        assertFalse(f.session.messages.last().isError)
        // 다시 열면 같은 요청으로 다시 붙고, 이번에는 답을 받음
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 2 }
        assertEquals("req_t", f.direct.requests[1].requestId)
        f.direct.replies[1].complete(AgentReply("받은 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("받은 답", f.texts.last())
        assertEquals("", f.session.pendingRequestId)
    }

    @Test
    fun messageQueuedDuringReattachIsSentEvenWhenReattachFailsTemporarily() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_q"))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, bridge, "다음 글")
        assertEquals(listOf("다음 글"), f.state.queuedPromptsMap["s"])
        f.direct.replies[0].complete(AgentReply(text = "", error = "로컬 브릿지 상태 조회가 연속 25회 실패해 중단했습니다."))
        until { f.direct.replies.size == 2 }
        assertEquals("다음 글", f.direct.requests[1].prompt)
        assertFalse(f.direct.requests[1].reattach)
        f.direct.replies[1].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun cancelRightAfterSendThenSendAgainRunsOnlyTheNewOne() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "첫 글")
        until { f.direct.replies.size == 1 }
        f.runner.cancelSessionTask(f.session, bridge)?.join()
        f.runner.send(f.session, bridge, "새 글")
        until { f.direct.replies.size == 2 }
        // 취소된 첫 요청의 늦은 답이 와도 새 요청 상태를 건드리지 않음
        f.direct.replies[0].complete(AgentReply("늦게 온 첫 답"))
        f.direct.replies[1].complete(AgentReply("새 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("새 답", f.texts.last())
        assertFalse(f.texts.contains("늦게 온 첫 답"))
        assertTrue(f.direct.requests[0].requestId != f.direct.requests[1].requestId)
    }

    @Test
    fun rapidConsecutiveSendsAreSentInOrderOneAtATime() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "1")
        f.runner.send(f.session, bridge, "2")
        f.runner.send(f.session, bridge, "3")
        until { f.direct.replies.size == 1 }
        assertEquals(1, f.direct.requests.size)
        f.direct.replies[0].complete(AgentReply("a1"))
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("a2"))
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("a3"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("1", "2", "3"), f.direct.requests.map { it.prompt })
        assertEquals(listOf("1", "a1", "2", "a2", "3", "a3"), f.texts)
    }

    @Test
    fun bridgeReplySavesCliSessionIdOnSession() = runBlocking {
        val f = Fixture(this, bridge)
        assertEquals("", f.session.cliSessionId)
        f.runner.send(f.session, bridge, "안녕")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답변", cliSessionId = "cli-conv-123"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("cli-conv-123", f.session.cliSessionId)
    }

    @Test
    fun queuedPromptsPersistInSessionAndSurviveFreshRunState() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "대기1")
        f.runner.send(f.session, api, "대기2")
        until { f.direct.replies.size == 1 }
        assertEquals(listOf("대기1", "대기2"), f.session.queuedPrompts)
        f.runner.removeQueued("s", 0)
        assertEquals(listOf("대기2"), f.session.queuedPrompts)

        // 앱 강제 종료처럼 기존 실행 코루틴이 사라진 뒤 새 ChatRunState 로 생성해도 세션에 저장된 대기열을 읽어 전송할 수 있음
        f.state.activeJobs.remove("s")?.cancel()
        val restartedState = ChatRunState()
        val restartedRunner = ChatRunner(f.repo, restartedState, AgentGateway(ManualWeb(), f.direct), this, f.env)
        assertEquals(listOf("대기2"), restartedRunner.queueOf("s"))
        restartedRunner.sendNextInQueue("s", api)
        until { f.direct.replies.size == 2 }
        assertEquals("대기2", f.direct.requests[1].prompt)
        assertEquals(emptyList<String>(), f.session.queuedPrompts)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { restartedState.sendingMap["s"] == false }
    }

    @Test
    fun slashCommandSkipsProjectContextAndWikiHint() = runBlocking {
        val f = Fixture(this, agy)
        f.env.contextOn = true
        f.env.wikiOn = true
        f.runner.send(f.session, agy, "/compact")
        until { f.direct.replies.size == 1 }
        assertEquals("/compact", f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("압축됨"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun globalRulesApplyToApiSystemPromptAndWebFirstTurnOnlyNotCli() = runBlocking {
        val rules = "# 전역 규칙\n짧게 답해라"

        // 1) API 연결: systemPrompt 에 실림
        val apiF = Fixture(this, api)
        apiF.env.globalRules = rules
        apiF.runner.send(apiF.session, api, "안녕")
        until { apiF.direct.replies.size == 1 }
        assertEquals(rules, apiF.direct.requests[0].systemPrompt)
        assertEquals("안녕", apiF.direct.requests[0].prompt)
        apiF.direct.replies[0].complete(AgentReply("응"))
        until { apiF.state.sendingMap["s"] == false }

        // 2) 웹 AI 연결: 첫 턴에만 [전역 지침] 이 붙고 두 번째 턴에는 안 붙음
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val webF = Fixture(this, webConn, web = web)
        webF.env.globalRules = rules
        webF.runner.send(webF.session, webConn, "첫 질문")
        until { web.prompts.size == 1 }
        assertTrue(web.prompts[0].startsWith("[전역 지침]\n$rules"))
        assertTrue(web.prompts[0].endsWith("첫 질문"))
        web.reply.complete(AgentReply("첫 답"))
        until { webF.state.sendingMap["s"] == false }

        webF.runner.send(webF.session, webConn, "둘째 질문")
        until { web.prompts.size == 2 }
        assertEquals("둘째 질문", web.prompts[1])
        web.reply.complete(AgentReply("둘째 답"))
        until { webF.state.sendingMap["s"] == false }

        // 3) CLI(agy) 연결: 자체 파일로 읽으므로 중복 주입하지 않음
        val cliF = Fixture(this, agy)
        cliF.env.globalRules = rules
        cliF.runner.send(cliF.session, agy, "안녕")
        until { cliF.direct.replies.size == 1 }
        assertEquals("", cliF.direct.requests[0].systemPrompt)
        assertEquals("안녕", cliF.direct.requests[0].prompt)
        cliF.direct.replies[0].complete(AgentReply("응"))
        until { cliF.state.sendingMap["s"] == false }
    }

    @Test
    fun localSkillExpandsOnApiAndWebButStaysRawOnCli() = runBlocking {
        // 1) API 연결: /my-blog 가 SKILL.md 본문으로 확장됨
        val apiF = Fixture(this, api)
        apiF.env.skills = mapOf("my-blog" to "블로그 작성 지침")
        apiF.runner.send(apiF.session, api, "/my-blog 커피 리뷰 써줘")
        until { apiF.direct.replies.size == 1 }
        assertEquals("[스킬: my-blog]\n블로그 작성 지침\n\n커피 리뷰 써줘", apiF.direct.requests[0].prompt)
        apiF.direct.replies[0].complete(AgentReply("완료"))
        until { apiF.state.sendingMap["s"] == false }

        // 2) CLI(agy) 연결: 자체 스킬 로더가 있으므로 /my-blog 그대로 전달
        val cliF = Fixture(this, agy)
        cliF.env.skills = mapOf("my-blog" to "블로그 작성 지침")
        cliF.runner.send(cliF.session, agy, "/my-blog 커피 리뷰 써줘")
        until { cliF.direct.replies.size == 1 }
        assertEquals("/my-blog 커피 리뷰 써줘", cliF.direct.requests[0].prompt)
        cliF.direct.replies[0].complete(AgentReply("완료"))
        until { cliF.state.sendingMap["s"] == false }
    }

    /** 질문 카드가 떠 있는 웹 (보내지 않고 보류됨) */
    private class QuestionWeb : WebPort {
        override suspend fun ensureLoaded(key: String, url: String) {}
        override suspend fun readQuestion(key: String): String? = "{\"q\":\"질문\"}"
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String) = ""
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply = error("보내면 안 됨")
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 5L
    }

    @Test
    fun heldForQuestionLeavesNoActiveJob() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.REMOTE_WEB, endpointUrl = "https://claude.ai/code")
        val f = Fixture(this, webConn, web = QuestionWeb())
        f.runner.send(f.session, webConn, "하나")
        until { f.state.sendingMap["s"] == false }
        assertFalse(f.state.activeJobs.containsKey("s"))
        assertEquals(listOf("하나"), f.state.queuedPromptsMap["s"])
    }

    @Test
    fun unexpectedExceptionUnlocksSendingAndShowsSafeError() = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "하나")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].completeExceptionally(IllegalStateException("token=sk-secret /data/data/x"))
        until { f.state.sendingMap["s"] == false }
        assertFalse(f.state.activeJobs.containsKey("s"))
        val last = f.session.messages.last()
        assertTrue(last.isError)
        assertTrue(last.content.contains("앱 내부 오류"))
        assertFalse(last.content.contains("sk-secret"))
        assertFalse(last.content.contains("/data/"))
    }

    @Test
    fun forgetSessionCancelsJobAndClearsMaps() {
        val state = ChatRunState()
        val job = kotlinx.coroutines.Job()
        state.activeJobs["s"] = job
        state.sendingMap["s"] = true
        state.queuedPromptsMap["s"] = listOf("대기")
        state.webQuestionMap["s"] = "{}"
        state.webActivityMap["s"] = "{}"
        state.unreadDoneSessions["s"] = true
        state.stopCounts["s"] = 2
        state.folderActiveWorkerIds["s"] = setOf("w")
        state.folderActiveWorkerIds["m"] = setOf("s", "w")
        state.sendingMap["다른"] = true
        state.forgetSession("s")
        assertTrue(job.isCancelled)
        assertFalse(state.activeJobs.containsKey("s"))
        assertFalse(state.sendingMap.containsKey("s"))
        assertFalse(state.queuedPromptsMap.containsKey("s"))
        assertFalse(state.webQuestionMap.containsKey("s"))
        assertFalse(state.webActivityMap.containsKey("s"))
        assertFalse(state.unreadDoneSessions.containsKey("s"))
        assertFalse(state.stopCounts.containsKey("s"))
        assertFalse(state.folderActiveWorkerIds.containsKey("s"))
        assertEquals(setOf("w"), state.folderActiveWorkerIds["m"])
        assertEquals(true, state.sendingMap["다른"])
    }
}
