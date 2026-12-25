package com.mbta.app.chat

import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.isUserRequest
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.SessionStorage
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.MessageRole
import com.mbta.app.model.Project
import com.mbta.app.model.webSessionKey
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
        /** 오케 v2 진입점 (기본 없음 = 기존 경로만) */
        var v2: com.mbta.app.chat.v2.OrchV2Entry? = null
        override fun orchV2(): com.mbta.app.chat.v2.OrchV2Entry? = v2
        var orchBusy = false
        override fun isOrchBusy(sessionId: String): Boolean = orchBusy
        var orchMainBusy = false
        override fun isOrchMainBusy(sessionId: String): Boolean = orchMainBusy
        val usage = mutableListOf<AgentReply>()
        var projects = mapOf("p" to Project(id = "p", name = "내 프로젝트", memoryText = "세션 프로젝트 지침"))
        var contextOn = false
        var globalRules = ""
        var skills = mapOf<String, String>()
        override suspend fun fetchGlobalRules(): String = globalRules
        override suspend fun fetchSkillContent(name: String): String = skills[name].orEmpty()
        /** 시험 중에 바꿔 고를 다른 AI */
        var extra = emptyList<AiConnection>()
        override fun connectionList() = listOf(conn) + extra
        override fun enabledConnections() = listOf(conn) + extra
        override fun projectFor(session: AgentSession) = projects.getValue(session.projectId)
        override fun projectContextOn() = contextOn
        var activeId = "다른 세션"
        var foreground = true
        override fun currentActiveSessionId() = activeId
        override fun isAppForeground() = foreground
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) { notices.add(title) }
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) { usage.add(reply) }
        val cancelledWebKeys = mutableListOf<String>()
        override fun cancelWebRequest(key: String) { cancelledWebKeys.add(key) }
        var acceptInsert = false
        val inserted = mutableListOf<String>()
        /** 끼워넣는 순간에 일어날 일 (예: 그 사이 답이 끝남) */
        var onInsert: () -> Unit = {}
        override suspend fun insertWhileAnswering(key: String, kind: ConnectionKind, text: String): Boolean {
            if (acceptInsert) inserted.add(text)
            onInsert()
            return acceptInsert
        }
        /** 정해 두면 CLI 중지가 이 신호를 받을 때까지 끝나지 않음 */
        var cancelGate: CompletableDeferred<Unit>? = null
        /** CLI 정지를 부른 순간에 할 일 */
        var onCancelBridge: () -> Unit = {}
        override suspend fun cancelBridgeSession(sessionId: String) { onCancelBridge(); cancelGate?.await() }
        override val webCancelDelayMs = 0L
        /** 이름 짓기를 켬 (기본 꺼짐: 다른 시험에서 요약 요청이 섞이지 않게) */
        var naming = false
        var ownTitle = ""
        override fun autoInferRoleOnReply() = naming
        override suspend fun conversationTitle(session: AgentSession, conn: AiConnection) = ownTitle
        var wiki = false
        val wikiQueries = mutableListOf<String>()
        val wikiRecords = mutableListOf<WikiLookup.Record>()
        override fun wikiOn() = wiki
        val wikiAutoSaved = mutableListOf<Pair<String, String>>()
        override fun wikiAutoSave(question: String, answer: String) { wikiAutoSaved.add(question to answer) }
        override suspend fun wikiSearch(query: String): String { wikiQueries.add(query); return "브리지 | [f1] 포트 8765" }
        override suspend fun wikiRecord(record: WikiLookup.Record): String { wikiRecords.add(record); return "기록" }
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
        web: WebPort = NoWeb(),
        initial: AgentSession? = null
    ) {
        val repo = SessionRepository(FakeStorage(listOf(initial ?: AgentSession(id = "s", projectId = "p", title = "t", connectionId = conn.id))))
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

    private suspend fun finishOne(f: Fixture, scope: CoroutineScope) {
        f.runner.send(f.session, api, "짧은 질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun queueContinuesAfterDeferredAnswerIsSettledOutsideTheSend() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "첫 글")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, bridge, "둘째 글")
        f.direct.replies[0].complete(AgentReply(""))
        until { f.state.sendingMap["s"] == false }
        assertTrue(InterruptedMessages.isChecking(f.session.messages.last()))
        f.runner.sendQueuedIfSettled("s")
        assertEquals(listOf("둘째 글"), f.runner.queueOf("s"))

        // 새로고침이 답을 읽어 확정한 상태
        f.repo.updateSession("s") { s ->
            s.copy(messages = s.messages.dropLast(1) + s.messages.last().copy(content = "답"), pendingRequestId = "")
        }
        f.runner.sendQueuedIfSettled("s")
        f.runner.sendQueuedIfSettled("s")
        until { f.direct.replies.size == 2 }
        assertTrue(f.runner.queueOf("s").isEmpty())
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(2, f.direct.replies.size)
    }

    @Test
    fun changingAiCancelsRunningWebSendAndContinuesQueueOnNewAi() = runBlocking {
        val gemini = AiConnection(id = "g", name = "Gemini", kind = ConnectionKind.GEMINI_WEB, endpointUrl = "https://gemini.google.com/app")
        val web = ManualWeb()
        val f = Fixture(this, gemini, web = web)
        f.env.extra = listOf(api)
        f.runner.send(f.session, gemini, "하나")
        until { web.prompts.size == 1 }
        f.runner.send(f.session, gemini, "대기")
        val oldReply = web.reply
        f.repo.updateSession("s") { it.copy(connectionId = api.id) }
        f.runner.cancelWebRunForAiChange("s", api)
        until { f.direct.replies.size == 1 }
        assertEquals(listOf(webSessionKey(gemini.id, "s")), f.env.cancelledWebKeys.distinct())
        oldReply.complete(AgentReply("옛 AI 의 답"))
        f.direct.replies[0].complete(AgentReply("새 답"))
        until { f.state.sendingMap["s"] == false }
        assertTrue("옛 AI 의 답" !in f.texts)
        assertEquals("새 답", f.texts.last())
        assertEquals(1, web.prompts.size)
    }

    private fun named(title: String, scope: CoroutineScope, conn: AiConnection = bridge, ownTitle: String = "") =
        Fixture(scope, conn, initial = AgentSession(id = "s", projectId = "p", title = title, connectionId = conn.id)).also { it.env.naming = true; it.env.ownTitle = ownTitle }

    private suspend fun answer(f: Fixture, conn: AiConnection, text: String) {
        val at = f.direct.replies.size
        f.runner.send(f.session, conn, text)
        until { f.direct.replies.size == at + 1 }
        f.direct.replies[at].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
        repeat(20) { yield() }
    }

    @Test
    fun defaultNameBecomesTheTitleTheAiGaveTheConversation() = runBlocking {
        val f = named("세션 10", this, ownTitle = "주식 앱 실행 오류")
        answer(f, bridge, "ㅎㅇ")
        assertEquals("주식 앱 실행 오류" to "주식 앱 실행 오류", f.session.title to f.session.role)
        // 한 번 정한 뒤에는 이야기가 바뀌어도 이름이 바뀌지 않음
        f.env.ownTitle = "다른 이야기"
        answer(f, bridge, "이제 다른 이야기를 하자")
        assertEquals("주식 앱 실행 오류", f.session.title)
    }

    @Test
    fun nameChosenByTheUserIsKept() = runBlocking {
        val f = named("주식", this, ownTitle = "주식 앱 실행 오류")
        answer(f, bridge, "실행이 안 됨")
        assertEquals("주식" to "주식 앱 실행 오류", f.session.title to f.session.role)
    }

    @Test
    fun nameFromTheFirstRequestIsReplacedWhenATitleAppearsButNotAfterTheUserRenames() = runBlocking {
        val f = named("세션 3", this)
        answer(f, bridge, "웹툰 뷰어가 멈추는 문제를 고쳐 줘")
        assertEquals("웹툰 뷰어가 멈추는 문제를 고쳐 줘", f.session.title)
        f.env.ownTitle = "웹툰 뷰어 멈춤"
        answer(f, bridge, "계속")
        assertEquals("웹툰 뷰어 멈춤", f.session.title)

        val g = named("세션 4", this)
        answer(g, bridge, "웹툰 뷰어가 멈추는 문제를 고쳐 줘")
        g.repo.updateSession("s") { it.copy(title = "내 이름") }
        g.env.ownTitle = "웹툰 뷰어 멈춤"
        answer(g, bridge, "계속")
        assertEquals("내 이름", g.session.title)
    }

    @Test
    fun untitledSessionsAreNamedWhenTheAppStartsWithoutAskingAnAi() = runBlocking {
        val talk = listOf(ChatMessage(id = "u", role = MessageRole.USER, content = "안녕"), ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = "네"))
        val f = Fixture(this, api, initial = AgentSession(id = "s", projectId = "p", title = "세션 10", connectionId = api.id, messages = talk))
        f.env.naming = true
        f.runner.nameUntitledSessions()
        repeat(20) { yield() }
        assertEquals("세션 10" to 0, f.session.title to f.direct.requests.size)
        f.env.ownTitle = "스레드 글 정리"
        f.runner.nameUntitledSessions()
        until { f.session.title == "스레드 글 정리" }
        assertEquals(0, f.direct.requests.size)
    }

    @Test
    fun stopReachesTheCliBeforeTheSendingJobIsCancelled() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "글")
        until { f.direct.replies.size == 1 }
        val job = f.state.runningSends.getValue("s").job
        var activeAtStop: Boolean? = null
        f.env.onCancelBridge = { activeAtStop = job.isActive }
        f.runner.cancelSessionTask(f.session, bridge)
        // 돌아오기 전에 이미 보냈고, 그때 작업은 아직 살아 있었음
        assertEquals(true, activeAtStop)
        until { !job.isActive }
        assertEquals(InterruptedMessages.CANCELLED, f.texts.last())
    }

    @Test
    fun queuedPromptWaitsForCliCancelToFinish() = runBlocking {
        val f = Fixture(this, bridge)
        val gate = CompletableDeferred<Unit>()
        f.env.cancelGate = gate
        f.runner.send(f.session, bridge, "첫 글")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, bridge, "둘째 글")
        f.runner.cancelSessionTask(f.session, bridge)
        repeat(50) { yield() }
        assertEquals(1, f.direct.replies.size)
        gate.complete(Unit)
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun orchV2EntryThatDeclinesKeepsOldPath() = runBlocking {
        val f = Fixture(this, api)
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = false
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) = error("호출되면 안 됨")
        }
        f.runner.send(f.session, api, "짧은 질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun orchSendQueuesWhileDirectIsRunningAndDispatchesToOrchAfterFinish() = runBlocking {
        val folder = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, isFolderMain = true)
        val f = Fixture(this, api, initial = folder)
        val got = mutableListOf<String>()
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = session.isFolderMain
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { got += textRaw }
        }
        // 일반 보내기가 실행 중일 때 오케 보내기는 대기열에 줄 섬
        f.runner.sendDirect(f.session, api, "일반 질문")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, api, "새 오케 지시")
        assertTrue(got.isEmpty())
        assertEquals(listOf("새 오케 지시"), f.runner.queueOf("s"))

        // 일반 보내기가 끝나면 대기 중이던 오케 지시가 자동으로 오케로 전달됨
        f.direct.replies[0].complete(AgentReply("일반 답"))
        until { got == listOf("새 오케 지시") }
        assertTrue(f.runner.queueOf("s").isEmpty())
        assertEquals(1, f.direct.replies.size)
    }

    @Test
    fun directSendQueuesWhileOrchIsBusyAndDrainsWhenOrchFinishes() = runBlocking {
        val folder = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, isFolderMain = true)
        val f = Fixture(this, api, initial = folder)
        val got = mutableListOf<String>()
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = session.isFolderMain
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { got += textRaw }
        }
        // 오케 실행 중: 오케 후속 지시는 바로 들어가고, 일반 보내기는 대기열에 줄 섬
        f.env.orchBusy = true
        f.runner.send(f.session, api, "오케 후속")
        assertEquals(listOf("오케 후속"), got)

        f.runner.sendDirect(f.session, api, "일반 질문")
        assertTrue(f.direct.replies.isEmpty())
        assertEquals(listOf("일반 질문"), f.runner.queueOf("s"))

        // 오케가 끝나면 대기 중이던 일반 질문이 자동으로 실행됨
        f.env.orchBusy = false
        f.runner.sendQueuedIfSettled("s")
        until { f.direct.replies.size == 1 }
        assertEquals("일반 질문", f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("일반 답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun finishedAnswerOfSessionNotInViewIsMarkedAsNewResult() = runBlocking {
        val f = Fixture(this, api)
        finishOne(f, this)
        assertEquals(true, f.state.unreadDoneSessions["s"])
    }

    @Test
    fun finishedAnswerOfSessionBeingWatchedIsNotMarked() = runBlocking {
        val f = Fixture(this, api)
        f.env.activeId = "s"
        finishOne(f, this)
        assertEquals(null, f.state.unreadDoneSessions["s"])
    }

    @Test
    fun finishedAnswerWhileAppIsInBackgroundIsMarkedEvenIfSessionIsSelected() = runBlocking {
        val f = Fixture(this, api)
        f.env.activeId = "s"
        f.env.foreground = false
        finishOne(f, this)
        assertEquals(true, f.state.unreadDoneSessions["s"])
    }

    @Test
    fun afterSwitchingAiTheFirstSendCarriesTranscriptOnceThenStops() = runBlocking {
        val old = listOf(
            ChatMessage(id = "u1", role = MessageRole.USER, content = "앞 질문"),
            ChatMessage(id = "a1", role = MessageRole.ASSISTANT, content = "앞 답", agentName = "GPT")
        )
        val f = Fixture(this, api, initial = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, messages = old, carryTranscript = true))
        f.runner.send(f.session, api, "이어서")
        until { f.direct.replies.size == 1 }
        val first = f.direct.requests[0].prompt
        assertTrue(first.startsWith("[이전 대화 원문"))
        assertTrue(first.contains("[User]: 앞 질문") && first.contains("[GPT]: 앞 답"))
        assertTrue(first.endsWith("[이번 요청]\n이어서"))
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(false, f.session.carryTranscript)
        f.runner.send(f.session, api, "다음")
        until { f.direct.replies.size == 2 }
        assertEquals("다음", f.direct.requests[1].prompt)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun failedSendAfterSwitchingAiKeepsTranscriptForTheNextTry() = runBlocking {
        val old = listOf(ChatMessage(id = "u1", role = MessageRole.USER, content = "앞 질문"))
        val f = Fixture(this, api, initial = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, messages = old, carryTranscript = true))
        f.runner.send(f.session, api, "이어서")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = "연결 실패"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(true, f.session.carryTranscript)
    }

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
    fun sameCardActionIsNotQueuedTwice() = runBlocking {
        val f = Fixture(this, api)
        val action = "[A2UI 액션: 설치해]"
        f.runner.send(f.session, api, action)
        f.runner.send(f.session, api, action)
        f.runner.send(f.session, api, "다른 글")
        f.runner.send(f.session, api, "[A2UI 액션: 병합해]")
        f.runner.send(f.session, api, "[A2UI 액션: 병합해]")
        assertEquals(listOf("다른 글", "[A2UI 액션: 병합해]"), f.state.queuedPromptsMap["s"])
        repeat(3) { i ->
            until { f.direct.replies.size == i + 1 }
            f.direct.replies[i].complete(AgentReply("답"))
        }
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf(action, "다른 글", "[A2UI 액션: 병합해]"), f.direct.requests.map { it.prompt })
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
    fun emptyAnswerFromApiIsAnErrorNotACompletion(): Unit = runBlocking {
        val f = Fixture(this, api)
        f.runner.send(f.session, api, "질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = null))
        until { f.state.sendingMap["s"] == false }
        val last = f.session.messages.last()
        assertTrue(last.isError)
        assertTrue(last.content.contains("응답을 받지 못했습니다"))
    }

    @Test
    fun emptyAnswerFromBridgeStaysCheckingAndIsNotMarkedDone(): Unit = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "질문")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = null))
        until { f.state.sendingMap["s"] == false }
        val last = f.session.messages.last()
        assertEquals(InterruptedMessages.CHECKING, last.content)
        assertTrue(!last.isError)
        assertTrue(f.state.unreadDoneSessions["s"] != true)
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
    fun reattachOfFolderMainShowsPlainReply() = runBlocking {
        val main = interruptedBridgeSession("req_m").copy(isFolderMain = true)
        val f = Fixture(this, bridge, initial = main)
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("직접 답입니다"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("강제설치", "직접 답입니다"), f.texts)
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
    fun reattachTerminalBridgeErrorClearsPendingAndDoesNotStickInChecking() = runBlocking {
        val f = Fixture(this, bridge, initial = interruptedBridgeSession("req_err"))
        f.runner.reattach(f.session, bridge)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply(text = "", error = "로컬 브릿지 실행 오류"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("⚠️ 로컬 브릿지 실행 오류", f.texts.last())
        assertTrue(f.session.messages.last().isError)
        assertFalse(InterruptedMessages.isChecking(f.session.messages.last()))
        assertEquals("", f.session.pendingRequestId)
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
        // 다음 글로 넘어가며 앞의 '답 이어받는 중' 자리를 끝맺음 (영영 ⏳ 로 남지 않게)
        assertFalse(f.session.messages.any { InterruptedMessages.isChecking(it) })
        assertTrue(f.texts.contains(UNSETTLED_REPLY_NOTE))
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
    fun queuedOrchFlagsSurviveSaveAndRestart() = runBlocking {
        val folder = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, isFolderMain = true)
        val f = Fixture(this, api, initial = folder)
        val got = mutableListOf<String>()
        val entry = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = session.isFolderMain
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { got += textRaw }
        }
        f.env.v2 = entry
        f.runner.sendDirect(f.session, api, "일반 질문")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, api, "오케 글")
        f.runner.sendDirect(f.session, api, "일반 글")
        assertEquals(listOf("오케 글", "일반 글"), f.session.queuedPrompts)
        assertEquals(listOf(true, false), f.session.queuedOrchFlags)

        // 저장한 글자를 다시 읽어 새 상태로 시작 (앱 재시작)
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val saved = json.encodeToString(AgentSession.serializer(), f.session.copy(messages = emptyList()))
        f.state.activeJobs.remove("s")?.cancel()
        val g = Fixture(this, api, initial = json.decodeFromString(AgentSession.serializer(), saved))
        g.env.v2 = entry
        g.state.queuedPromptsMap["s"] = g.session.queuedPrompts
        g.runner.drainRestoredQueues()
        assertEquals(listOf("오케 글"), got)
        assertEquals(listOf("일반 글"), g.session.queuedPrompts)
        assertEquals(listOf(false), g.session.queuedOrchFlags)
        assertTrue(g.direct.replies.isEmpty())

        g.runner.sendQueuedIfSettled("s")
        until { g.direct.replies.size == 1 }
        assertEquals("일반 글", g.direct.requests[0].prompt)
        assertEquals(listOf("오케 글"), got)
        assertEquals(emptyList<Boolean>(), g.session.queuedOrchFlags)
        g.direct.replies[0].complete(AgentReply("답"))
        until { g.state.sendingMap["s"] == false }
    }

    @Test
    fun queueSavedWithoutOrchFlagsIsReadAsDirect() = runBlocking {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val old = """{"id":"s","projectId":"p","title":"t","connectionId":"${api.id}","isFolderMain":true,"queuedPrompts":["옛 글","둘째"]}"""
        val f = Fixture(this, api, initial = json.decodeFromString(AgentSession.serializer(), old))
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = true
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) = error("호출되면 안 됨")
        }
        assertEquals(emptyList<Boolean>(), f.session.queuedOrchFlags)
        f.runner.drainRestoredQueues()
        until { f.direct.replies.size == 1 }
        assertEquals("옛 글", f.direct.requests[0].prompt)
        assertEquals(listOf(false), f.session.queuedOrchFlags)
        // 표시가 글보다 길거나 짧아도 글 수에 맞춤
        f.runner.setQueue("s", listOf("가"), listOf(false, true))
        assertEquals(listOf(false), f.session.queuedOrchFlags)
        f.runner.setQueue("s", listOf("가", "나"), listOf(false))
        assertEquals(listOf(false, false), f.session.queuedOrchFlags)
        f.runner.setQueue("s", emptyList())
        assertEquals(emptyList<Boolean>(), f.session.queuedOrchFlags)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun slashCommandSkipsProjectContext() = runBlocking {
        val f = Fixture(this, agy)
        f.env.contextOn = true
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
        val waiting = kotlinx.coroutines.Job()
        state.pendingSendNow["s"] = waiting
        state.sendingMap["다른"] = true
        state.forgetSession("s")
        assertTrue(job.isCancelled)
        assertFalse(state.activeJobs.containsKey("s"))
        assertFalse(state.sendingMap.containsKey("s"))
        assertFalse(state.queuedPromptsMap.containsKey("s"))
        assertFalse(state.webQuestionMap.containsKey("s"))
        assertFalse(state.webActivityMap.containsKey("s"))
        assertFalse(state.unreadDoneSessions.containsKey("s"))
        assertTrue(waiting.isCancelled)
        assertFalse(state.pendingSendNow.containsKey("s"))
        assertEquals(true, state.sendingMap["다른"])
    }

    @Test
    fun modelMismatchComparesFamilies() {
        assertTrue(modelMismatch("opus", "claude-sonnet-5-5"))
        assertFalse(modelMismatch("sonnet", "claude-sonnet-5-5"))
        assertFalse(modelMismatch("", "claude-sonnet-5-5"))
    }

    @Test
    fun webGetsTextAsTypedAndAnswerGoesToWikiAutoSave() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.wiki = true
        f.runner.send(f.session, webConn, "내 글")
        until { web.prompts.size == 1 }
        assertEquals("내 글", web.prompts[0])
        web.reply.complete(AgentReply("웹 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("내 글" to "웹 답"), f.env.wikiAutoSaved)
    }

    @Test
    fun wikiHintGoesToApiEveryTimeToBridgeCliOnceAndNotToClaudeCode() = runBlocking {
        val apiF = Fixture(this, api)
        apiF.env.wiki = true
        repeat(2) { i ->
            apiF.runner.send(apiF.session, api, "질문$i")
            until { apiF.direct.replies.size == i + 1 }
            assertTrue(apiF.direct.requests[i].prompt.startsWith(WikiLookup.HINT))
            apiF.direct.replies[i].complete(AgentReply("답"))
            until { apiF.state.sendingMap["s"] == false }
        }

        val agyF = Fixture(this, agy)
        agyF.env.wiki = true
        repeat(2) { i ->
            agyF.runner.send(agyF.session, agy, "질문$i")
            until { agyF.direct.replies.size == i + 1 }
            agyF.direct.replies[i].complete(AgentReply("답"))
            until { agyF.state.sendingMap["s"] == false }
        }
        assertTrue(agyF.direct.requests[0].prompt.startsWith(WikiLookup.HINT))
        assertEquals("질문1", agyF.direct.requests[1].prompt)

        val claudeF = Fixture(this, bridge)
        claudeF.env.wiki = true
        claudeF.runner.send(claudeF.session, bridge, "질문")
        until { claudeF.direct.replies.size == 1 }
        assertEquals("질문", claudeF.direct.requests[0].prompt)
        claudeF.direct.replies[0].complete(AgentReply("답"))
        until { claudeF.state.sendingMap["s"] == false }
    }

    @Test
    fun wikiReadMarkerSendsResultOnceAndWriteMarkerRecords() = runBlocking {
        val f = Fixture(this, agy)
        f.env.wiki = true
        f.runner.send(f.session, agy, "포트 몇이야")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("[[WIKI: 브리지 포트]]"))
        until { f.direct.replies.size == 2 }
        assertEquals(listOf("브리지 포트"), f.env.wikiQueries)
        assertTrue(f.direct.requests[1].prompt.startsWith("[위키 조회 결과: 브리지 포트]\n브리지 | [f1] 포트 8765"))
        // 결과를 받고도 또 조회하면 되풀이하지 않음
        f.direct.replies[1].complete(AgentReply("[[WIKI: 또]]"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(1, f.env.wikiQueries.size)

        f.runner.send(f.session, agy, "기록해")
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("남겼다\n[[WIKI+ 브리지 | 포트 9000, [[앱]] 이 씀 | 커밋 abc | f1]]"))
        until { f.env.wikiRecords.size == 1 }
        assertEquals(WikiLookup.Record("브리지", "포트 9000, [[앱]] 이 씀", "커밋 abc", "f1"), f.env.wikiRecords[0])
    }

    private val compactSummary = ChatMessage(id = "${ContextCompaction.COMPACT_ID_PREFIX}1", role = MessageRole.ASSISTANT, content = "요약 본문", agentName = "컨텍스트 압축")

    @Test
    fun firstSendAfterCompactionStartsNewBridgeConversationWithSummaryThenStops() = runBlocking {
        val compacted = AgentSession(
            id = "s", projectId = "p", title = "t", connectionId = bridge.id, freshConversation = true,
            messages = listOf(compactSummary, ChatMessage(id = "u9", role = MessageRole.USER, content = "최근 질문"), ChatMessage(id = "a9", role = MessageRole.ASSISTANT, content = "최근 답"))
        )
        val f = Fixture(this, bridge, initial = compacted)
        f.runner.send(f.session, bridge, "이어서")
        until { f.direct.replies.size == 1 }
        val first = f.direct.requests[0]
        assertTrue(first.newConversation)
        assertTrue(first.prompt.startsWith("[이전 대화 요약"))
        assertTrue(first.prompt.contains("요약 본문") && first.prompt.contains("최근 질문") && first.prompt.contains("최근 답"))
        assertTrue(first.prompt.endsWith("[이번 요청]\n이어서"))
        f.direct.replies[0].complete(AgentReply("답", cliSessionId = "새대화"))
        until { f.state.sendingMap["s"] == false }
        assertFalse(f.session.freshConversation)
        f.runner.send(f.session, bridge, "다음")
        until { f.direct.replies.size == 2 }
        assertFalse(f.direct.requests[1].newConversation)
        assertEquals("다음", f.direct.requests[1].prompt)
        assertEquals("새대화", f.direct.requests[1].cliSessionId)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun failedFirstSendAfterCompactionKeepsNewConversationForTheNextTry() = runBlocking {
        val compacted = AgentSession(id = "s", projectId = "p", title = "t", connectionId = bridge.id, freshConversation = true, messages = listOf(compactSummary))
        val f = Fixture(this, bridge, initial = compacted)
        f.env.activeId = "s" // 보고 있는 세션: 오류를 미루지 않음
        f.runner.send(f.session, bridge, "이어서")
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = "연결 실패"))
        until { f.state.sendingMap["s"] == false }
        assertTrue(f.session.freshConversation)
    }

    @Test
    fun reattachedReplyEndsNewConversationOnlyWhenItWasSentAfterCompaction() = runBlocking {
        fun session(compactedAt: Long) = AgentSession(
            id = "s", projectId = "p", title = "t", connectionId = bridge.id, freshConversation = true, pendingRequestId = "req_1",
            messages = listOf(compactSummary.copy(timestamp = compactedAt), ChatMessage(id = "u", role = MessageRole.USER, content = "이어서", timestamp = 2_000L))
        )
        for ((compactedAt, stillFresh) in listOf(1_000L to false, 3_000L to true)) {
            val f = Fixture(this, bridge, initial = session(compactedAt))
            f.runner.reattach(f.session, bridge)
            until { f.direct.replies.size == 1 }
            f.direct.replies[0].complete(AgentReply("답"))
            until { f.state.sendingMap["s"] == false }
            assertEquals(stillFresh, f.session.freshConversation)
        }
    }

    @Test
    fun apiAfterCompactionGetsSummaryThroughHistoryNotPrompt() = runBlocking {
        val compacted = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, freshConversation = true, messages = listOf(compactSummary))
        val f = Fixture(this, api, initial = compacted)
        f.runner.send(f.session, api, "이어서")
        until { f.direct.replies.size == 1 }
        assertEquals("이어서", f.direct.requests[0].prompt)
        assertEquals(listOf(compactSummary.id), f.direct.requests[0].history.map { it.id })
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun sendBuildsRequestFromLatestSavedSessionNotCallersCopy() = runBlocking {
        val f = Fixture(this, bridge, initial = AgentSession(id = "s", projectId = "p", title = "t", connectionId = bridge.id, cliSessionId = "옛대화"))
        val stale = f.session
        f.repo.updateSession("s") { it.copy(cliSessionId = "새대화") }
        f.runner.send(stale, bridge, "안녕")
        until { f.direct.replies.size == 1 }
        assertEquals("새대화", f.direct.requests[0].cliSessionId)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun stopWhileSendNowWaitsKeepsBothMessagesAndSendsNothing() = runBlocking {
        val f = Fixture(this, api)
        f.state.sendingMap["s"] = true
        val gate = CompletableDeferred<Unit>()
        f.state.activeJobs["s"] = launch {
            try { awaitCancellation() } finally { withContext(NonCancellable) { gate.await() } }
        }
        f.runner.setQueue("s", listOf("대기"))
        f.runner.sendNow(f.session, api, "지금")
        until { f.state.pendingSendNow.containsKey("s") }
        // 기다리는 사이 사용자가 정지(화면의 정지는 대기열 처리도 요청함)
        f.runner.cancelSessionTask(f.session, api)
        gate.complete(Unit)
        until { f.runner.queueOf("s") == listOf("지금", "대기") }
        repeat(50) { yield() }
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(false, f.state.sendingMap["s"])
        assertFalse(f.state.activeJobs.containsKey("s"))
    }

    @Test
    fun webErrorStillSendsTheNextQueuedMessage() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.activeId = "s"
        f.runner.send(f.session, webConn, "하나")
        until { web.prompts.size == 1 }
        f.runner.send(f.session, webConn, "둘")
        web.reply.complete(AgentReply("", error = "전송 실패"))
        until { web.prompts.size == 2 }
        assertEquals("둘", web.prompts[1])
        web.reply.complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun deferredBridgeErrorWaitsForReattachAndNextSendSettlesTheOldReply() = runBlocking {
        val f = Fixture(this, bridge) // 보고 있지 않은 세션: 오류를 미룸
        f.runner.send(f.session, bridge, "하나")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, bridge, "둘")
        val firstId = f.direct.requests[0].requestId
        f.direct.replies[0].complete(AgentReply("", error = "연결 끊김"))
        until { f.state.sendingMap["s"] == false }
        repeat(50) { yield() }
        // 다시 붙을 요청이 있으니 대기열을 보내지 않음 (보내면 요청 ID 가 덮임)
        assertEquals(1, f.direct.requests.size)
        assertEquals(firstId, f.session.pendingRequestId)
        assertEquals(listOf("둘"), f.runner.queueOf("s"))
        assertTrue(InterruptedMessages.isChecking(f.session.messages.last()))
        // 사용자가 새 글을 보내면 대기열 뒤에 서고, 맨 앞 글부터 나가며 앞 자리는 끝맺음
        f.runner.send(f.session, bridge, "셋")
        until { f.direct.replies.size == 2 }
        assertEquals("둘", f.direct.requests[1].prompt)
        assertEquals(listOf("셋"), f.runner.queueOf("s"))
        assertFalse(f.session.messages.any { InterruptedMessages.isChecking(it) })
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.direct.replies.size == 3 }
        f.direct.replies[2].complete(AgentReply("답3"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun newMessageGoesBehindLeftoverQueueEvenWhenIdle() = runBlocking {
        val f = Fixture(this, api, initial = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, queuedPrompts = listOf("남은 글")))
        f.runner.send(f.session, api, "새 글")
        until { f.direct.replies.size == 1 }
        assertEquals("남은 글", f.direct.requests[0].prompt)
        assertEquals(listOf("새 글"), f.runner.queueOf("s"))
        f.direct.replies[0].complete(AgentReply("답1"))
        until { f.direct.replies.size == 2 }
        assertEquals("새 글", f.direct.requests[1].prompt)
        f.direct.replies[1].complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun restoredQueueIsSentAfterRestartButNotForSessionsAwaitingReattach() = runBlocking {
        val f = Fixture(this, api, initial = AgentSession(id = "s", projectId = "p", title = "t", connectionId = api.id, queuedPrompts = listOf("남은 글")))
        f.runner.drainRestoredQueues()
        until { f.direct.replies.size == 1 }
        assertEquals("남은 글", f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }

        val g = Fixture(this, bridge, initial = interruptedBridgeSession("req_r").copy(queuedPrompts = listOf("기다림")))
        g.runner.drainRestoredQueues()
        repeat(50) { yield() }
        assertTrue(g.direct.requests.isEmpty())
        assertEquals(listOf("기다림"), g.runner.queueOf("s"))
    }

    @Test
    fun webGlobalRulesAreSentAgainWhenTheFirstSendFailed() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.activeId = "s"
        f.env.globalRules = "규칙"
        f.runner.send(f.session, webConn, "첫")
        until { web.prompts.size == 1 }
        assertTrue(web.prompts[0].startsWith("[전역 지침]\n규칙"))
        web.reply.complete(AgentReply("", error = "전송 실패"))
        until { f.state.sendingMap["s"] == false }
        f.runner.send(f.session, webConn, "다시")
        until { web.prompts.size == 2 }
        assertTrue(web.prompts[1].startsWith("[전역 지침]\n규칙"))
        web.reply.complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
        f.runner.send(f.session, webConn, "셋째")
        until { web.prompts.size == 3 }
        assertEquals("셋째", web.prompts[2])
        web.reply.complete(AgentReply("답3"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun webUserActionErrorInBackgroundIsNotDeferredAndNotifiesFailure() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.activeId = "s"
        f.env.foreground = false
        f.runner.send(f.session, webConn, "첫")
        until { web.prompts.size == 1 }
        web.reply.complete(AgentReply("", error = "입력창을 찾을 수 없습니다 (로그인 필요)"))
        until { f.state.sendingMap["s"] == false }
        assertTrue(f.env.notices.any { it.contains("❌") })
        val last = f.repo.sessions.first { it.id == "s" }.messages.last()
        assertTrue(last.isError)
        assertFalse(last.content == InterruptedMessages.CHECKING)
    }

    @Test
    fun clearedWebConversationGetsGlobalRulesAgain() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.globalRules = "규칙"
        f.runner.send(f.session, webConn, "첫")
        until { web.prompts.size == 1 }
        web.reply.complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
        // 화면의 '대화 비우기'
        f.repo.updateSession("s") { it.copy(messages = emptyList(), webConversationUrl = "", freshConversation = true) }
        f.runner.send(f.session, webConn, "새로")
        until { web.prompts.size == 2 }
        assertTrue(web.prompts[1].startsWith("[전역 지침]\n규칙"))
        web.reply.complete(AgentReply("답2"))
        until { f.state.sendingMap["s"] == false }
        assertFalse(f.session.freshConversation)
    }

    @Test
    fun insertAcceptedRightAsTheAnswerEndsStillKeepsTheUserMessage() = runBlocking {
        val webConn = AiConnection(id = "w", name = "웹", kind = ConnectionKind.REMOTE_WEB, endpointUrl = "https://claude.ai/code")
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        f.env.acceptInsert = true
        f.runner.send(f.session, webConn, "하나")
        until { web.prompts.size == 1 }
        // 끼워넣는 사이 답이 끝남
        f.env.onInsert = { f.state.liveWebRuns.remove("s") }
        f.runner.sendNow(f.session, webConn, "추가")
        until { f.texts.contains("추가") }
        assertEquals(MessageRole.USER, f.session.messages.last().role)
        web.reply.complete(AgentReply("답"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun sendDirectOnFolderMainSkipsOrchestrationEvenWhenQueued() = runBlocking {
        val folder = AgentSession(id = "s", projectId = "p", title = "메인", connectionId = api.id, isFolderMain = false)
        val f = Fixture(this, api, initial = folder)
        val v2Calls = mutableListOf<String>()
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = true
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { v2Calls += textRaw }
        }
        f.runner.sendDirect(f.session, api, "첫 글")
        until { f.direct.replies.size == 1 }
        f.runner.sendDirect(f.session, api, "둘째 글")
        f.runner.send(f.session, api, "오케 지시")
        f.direct.replies[0].complete(AgentReply("첫 답"))
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("둘째 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("오케 지시"), v2Calls)
        assertEquals("둘째 답", f.session.messages.last().content)
    }

    @Test
    fun webConnectionSkipsOrchestrationEvenOnSend() = runBlocking {
        val webConn = AiConnection(id = "w", name = "Claude Web", kind = ConnectionKind.CLAUDE_WEB)
        val web = ManualWeb()
        val f = Fixture(this, webConn, web = web)
        val v2Calls = mutableListOf<String>()
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = true
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { v2Calls += textRaw }
        }
        f.runner.send(f.session, webConn, "웹 질문")
        until { web.prompts.size == 1 }
        web.reply.complete(AgentReply("웹 답"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(emptyList<String>(), v2Calls)
        assertEquals("웹 답", f.session.messages.last().content)
    }

    @Test
    fun aiChangedMidAnswerKeepsTheNewSettingAndQueueUsesIt() = runBlocking {
        val other = bridge.copy(id = "b2", name = "다른 브릿지")
        val f = Fixture(this, bridge)
        f.env.extra = listOf(other)
        f.runner.send(f.session, bridge, "첫 글")
        until { f.direct.replies.size == 1 }
        f.runner.send(f.session, bridge, "둘째 글")
        f.repo.updateSession("s") { it.copy(connectionId = other.id, cliSessionId = "") }
        f.direct.replies[0].complete(AgentReply("답", cliSessionId = "old-cli"))
        until { f.direct.requests.size == 2 }
        assertEquals("", f.session.cliSessionId)
        assertEquals(other.id, f.direct.requests[1].connection.id)
        f.direct.replies[1].complete(AgentReply("답2", cliSessionId = "new-cli"))
        until { f.state.sendingMap["s"] == false }
        assertEquals("new-cli", f.session.cliSessionId)
    }

    @Test
    fun sendNowDefaultsToDirectMainEvenWhenOrchV2Accepts() = runBlocking {
        val f = Fixture(this, api)
        val v2Calls = mutableListOf<String>()
        f.env.v2 = object : com.mbta.app.chat.v2.OrchV2Entry {
            override fun accepts(session: AgentSession): Boolean = true
            override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) { v2Calls += textRaw }
        }
        // 기본 sendNow(Keep going)는 오케 정지 뒤·일반 채팅에서 오케로 오라우팅되지 않고 메인 직접 전송
        f.runner.sendNow(f.session, api, "Keep going")
        until { f.direct.replies.size == 1 }
        assertEquals(emptyList<String>(), v2Calls)
        assertEquals("Keep going", f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("메인 답"))
        until { f.state.sendingMap["s"] == false }

        // 오케가 활성 상태일 때 directMain=false 로 명시하면 오케로 전달
        f.runner.sendNow(f.session, api, "오케 이어가", directMain = false)
        assertEquals(listOf("오케 이어가"), v2Calls)
    }

    @Test
    fun questionAnswerBecomesMyBubbleAboveTheRunningReply() = runBlocking {
        val f = Fixture(this, bridge)
        f.runner.send(f.session, bridge, "작업해")
        until { f.direct.replies.size == 1 }
        f.runner.recordQuestionAnswer("s", "▪ 어느 쪽?\n→ 가")
        assertEquals(1, f.direct.requests.size)
        f.direct.replies[0].complete(AgentReply("끝"))
        until { f.state.sendingMap["s"] == false }
        assertEquals(listOf("작업해", "▪ 어느 쪽?\n→ 가", "끝"), f.texts)
        assertEquals(listOf(MessageRole.USER, MessageRole.USER, MessageRole.ASSISTANT), f.session.messages.map { it.role })
        // 재시도가 다시 보낼 글은 질문 답이 아니라 원래 요청
        assertEquals("작업해", f.session.messages.last { it.isUserRequest }.content)
    }

    // ---- 오케 보내기 대기열: 메인이 답을 쓰는 동안만 기다림 ----

    /** 오케로 넘어간 글을 모음. [busyAfterSubmit] 이면 실제 엔진처럼 받는 즉시 메인이 바빠짐 */
    private class OrchCatcher(private val env: FakeEnv, private val busyAfterSubmit: Boolean = false) : com.mbta.app.chat.v2.OrchV2Entry {
        val got = mutableListOf<String>()
        override fun accepts(session: AgentSession): Boolean = true
        override fun submit(session: AgentSession, conn: AiConnection, textRaw: String) {
            got += textRaw
            if (busyAfterSubmit) { env.orchMainBusy = true; env.orchBusy = true }
        }
    }

    private fun FakeEnv.catchOrch(busyAfterSubmit: Boolean = false) = OrchCatcher(this, busyAfterSubmit).also { v2 = it }

    @Test
    fun orchSendWaitsWhileMainIsWritingAndGoesToOrchAfterwards() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.orchMainBusy = true
        f.env.orchBusy = true
        f.runner.send(f.session, api, "둘째 지시")
        f.runner.sendQueuedIfSettled("s")
        assertTrue(orch.got.isEmpty())
        assertEquals(listOf("둘째 지시"), f.runner.queueOf("s"))
        assertTrue("대기 중에는 말풍선이 없음", f.texts.isEmpty())
        // 메인은 끝났고 워커는 아직 도는 중
        f.env.orchMainBusy = false
        f.runner.sendQueuedIfSettled("s")
        assertEquals(listOf("둘째 지시"), orch.got)
        assertTrue(f.runner.queueOf("s").isEmpty())
        assertTrue(f.direct.requests.isEmpty())
    }

    @Test
    fun orchSendGoesAtOnceWhenOnlyWorkersRun() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.orchBusy = true
        f.runner.send(f.session, api, "추가 지시")
        assertEquals(listOf("추가 지시"), orch.got)
        assertTrue(f.runner.queueOf("s").isEmpty())
    }

    @Test
    fun orchSendPassesDirectPromptThatWaitsForWorkers() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.orchBusy = true
        f.runner.sendDirect(f.session, api, "일반 글")
        f.runner.send(f.session, api, "오케 답")
        assertEquals(listOf("오케 답"), orch.got)
        assertEquals(listOf("일반 글"), f.runner.queueOf("s"))
        assertEquals(listOf(false), f.session.queuedOrchFlags)
        assertTrue(f.direct.requests.isEmpty())
    }

    @Test
    fun waitingOrchPromptsLeaveOneAtATime() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch(busyAfterSubmit = true)
        f.env.orchMainBusy = true
        f.runner.send(f.session, api, "하나")
        f.runner.send(f.session, api, "둘")
        f.env.orchMainBusy = false
        f.runner.sendQueuedIfSettled("s")
        f.runner.sendQueuedIfSettled("s")
        assertEquals(listOf("하나"), orch.got)
        assertEquals(listOf("둘"), f.runner.queueOf("s"))
        f.env.orchMainBusy = false
        f.runner.sendQueuedIfSettled("s")
        assertEquals(listOf("하나", "둘"), orch.got)
    }

    @Test
    fun mixedQueueKeepsOrderAndKindWhenEverythingIsIdle() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch(busyAfterSubmit = true)
        f.env.orchMainBusy = true
        f.env.orchBusy = true
        f.runner.sendDirect(f.session, api, "일반 1")
        f.runner.send(f.session, api, "오케 2")
        f.runner.sendDirect(f.session, api, "일반 3")
        assertEquals(listOf("일반 1", "오케 2", "일반 3"), f.runner.queueOf("s"))
        f.env.orchMainBusy = false
        f.env.orchBusy = false
        f.runner.sendQueuedIfSettled("s")
        until { f.direct.replies.size == 1 }
        assertTrue(orch.got.isEmpty())
        f.direct.replies[0].complete(AgentReply("답 1"))
        until { orch.got == listOf("오케 2") }
        assertEquals(1, f.direct.requests.size)
        assertEquals(listOf("일반 3"), f.runner.queueOf("s"))
        f.env.orchMainBusy = false
        f.env.orchBusy = false
        f.runner.sendQueuedIfSettled("s")
        until { f.direct.replies.size == 2 }
        assertEquals(listOf("일반 1", "일반 3"), f.direct.requests.map { it.prompt })
        f.direct.replies[1].complete(AgentReply("답 3"))
        until { f.state.sendingMap["s"] == false }
    }

    @Test
    fun sendNowButtonsHandOrchPromptOverEvenWhileMainIsWriting() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.orchMainBusy = true
        f.env.orchBusy = true
        f.runner.send(f.session, api, "먼저")
        f.runner.send(f.session, api, "나중")
        f.runner.sendQueuedNow(f.session, api, 1)
        assertEquals(listOf("나중"), orch.got)
        assertEquals(listOf("먼저"), f.runner.queueOf("s"))
        f.runner.sendNow(f.session, api, "채찍", directMain = false)
        assertEquals(listOf("나중", "채찍"), orch.got)
        assertEquals(listOf("먼저"), f.runner.queueOf("s"))
    }

    @Test
    fun restoredOrchPromptWaitsForMainThenGoesToOrch() = runBlocking {
        val saved = AgentSession(
            id = "s", projectId = "p", title = "t", connectionId = api.id,
            queuedPrompts = listOf("저장된 지시"), queuedOrchFlags = listOf(true),
        )
        val f = Fixture(this, api, initial = saved)
        val orch = f.env.catchOrch()
        f.env.orchMainBusy = true
        f.runner.drainRestoredQueues()
        assertTrue(orch.got.isEmpty())
        assertEquals(listOf("저장된 지시"), f.runner.queueOf("s"))
        f.env.orchMainBusy = false
        f.runner.sendQueuedIfSettled("s")
        assertEquals(listOf("저장된 지시"), orch.got)
        assertTrue(f.direct.requests.isEmpty())
    }

    @Test
    fun sameCardActionIsQueuedOnceWhileMainIsWriting() = runBlocking {
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.orchMainBusy = true
        repeat(2) { f.runner.send(f.session, api, "[A2UI 액션: 진행해]") }
        assertEquals(listOf("[A2UI 액션: 진행해]"), f.runner.queueOf("s"))
        assertTrue(orch.got.isEmpty())
    }

    @Test
    fun orchPromptWaitsLikeDirectOneAfterSwitchingToAiWithoutOrch() = runBlocking {
        val webConn = AiConnection(id = "w", name = "Claude Web", kind = ConnectionKind.CLAUDE_WEB)
        val f = Fixture(this, api)
        val orch = f.env.catchOrch()
        f.env.extra = listOf(webConn)
        f.env.orchMainBusy = true
        f.env.orchBusy = true
        f.runner.send(f.session, api, "오케 글")
        f.repo.updateSession("s") { it.copy(connectionId = webConn.id) }
        f.env.orchMainBusy = false
        f.runner.sendQueuedIfSettled("s")
        // 워커가 도는 동안 자리와 오케 표시를 지킴
        assertEquals(listOf("오케 글"), f.runner.queueOf("s"))
        assertEquals(listOf(true), f.session.queuedOrchFlags)
        assertTrue(orch.got.isEmpty())
    }
}
