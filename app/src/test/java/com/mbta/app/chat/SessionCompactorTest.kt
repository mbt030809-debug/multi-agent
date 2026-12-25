package com.mbta.app.chat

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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCompactorTest {
    private val api = AiConnection(id = "a", name = "API", kind = ConnectionKind.CLAUDE_API)
    private val termux = AiConnection(id = "t", name = "Termux", kind = ConnectionKind.TERMUX_CLI)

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
        override suspend fun uploadFile(filename: String, bytes: ByteArray): String? = "/home/mbta-uploads/$filename"
    }

    private class Env(private val conn: AiConnection) : ChatEnv {
        override fun connectionList() = listOf(conn)
        override fun enabledConnections() = listOf(conn)
        override fun projectFor(session: AgentSession) = Project(id = "p", name = "프로젝트")
        override fun projectContextOn() = false
        override fun currentActiveSessionId() = "s"
        override fun toast(message: String, long: Boolean) {}
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) {}
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) {}
        override fun cancelWebRequest(key: String) {}
        override suspend fun cancelBridgeSession(sessionId: String) {}
        override val webCancelDelayMs = 0L
    }

    private val talk = (1..6).map { i ->
        ChatMessage(id = "m$i", role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT, content = "글 $i")
    }

    private class Fixture(scope: CoroutineScope, conn: AiConnection, connectionFor: AiConnection?) {
        val repo = SessionRepository(FakeStorage(listOf(
            AgentSession(id = "s", projectId = "p", title = "t", connectionId = conn.id, webConversationUrl = "https://x/c/1", cliSessionId = "cli")
        )))
        val state = ChatRunState()
        val direct = ManualDirect()
        val gateway = AgentGateway(NoWeb(), direct)
        val released = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val compactor = SessionCompactor(
            repo = repo, state = state, gateway = gateway, scope = scope,
            connectionFor = { connectionFor }, workDirFor = { "" }, toast = { _, _ -> },
            onFinished = { finished.add(it) }, releaseWeb = { released.add(it) }
        )
        val runner = ChatRunner(repo, state, gateway, scope, Env(conn))
        val session get() = repo.sessions.single()
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5000L) { while (!condition()) yield() }

    @Test
    fun termuxIsNeverAskedToSummarizeAndLocalCompactionIsUsed() = runBlocking {
        val f = Fixture(this, termux, termux)
        f.repo.updateSession("s") { it.copy(messages = talk) }
        f.compactor.compact("s")?.join()
        assertTrue(f.direct.requests.isEmpty())
        assertTrue(f.session.messages.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
        assertTrue(f.session.freshConversation)
        assertEquals("", f.session.webConversationUrl)
        assertEquals("", f.session.cliSessionId)
        assertEquals(listOf("t#s"), f.released)
        assertEquals(false, f.state.sendingMap["s"])
        assertEquals(listOf("s"), f.finished)
    }

    @Test
    fun messagesAddedWhileSummarizingAreKept() = runBlocking {
        val f = Fixture(this, api, api)
        f.repo.updateSession("s") { it.copy(messages = talk) }
        val job = f.compactor.compact("s")
        until { f.direct.replies.size == 1 }
        assertTrue(f.state.activeJobs["s"] === job)
        f.repo.updateSession("s") { it.copy(messages = it.messages + ChatMessage(id = "n1", role = MessageRole.SYSTEM, content = "그 사이 글")) }
        f.direct.replies[0].complete(AgentReply("요약"))
        job?.join()
        assertEquals(listOf("m5", "m6", "n1"), f.session.messages.drop(1).map { it.id })
        assertTrue(f.session.freshConversation)
        assertFalse(f.state.activeJobs.containsKey("s"))
    }

    @Test
    fun stopCancelsCompactionWithoutApplyingALossySummary() = runBlocking {
        val f = Fixture(this, api, api)
        f.repo.updateSession("s") { it.copy(messages = talk) }
        val job = f.compactor.compact("s")
        until { f.direct.replies.size == 1 }
        f.runner.cancelSessionTask(f.session, api)
        job?.join()
        assertTrue(job?.isCancelled == true)
        // 요약 실패로 바꿔 로컬 압축을 적용하지 않음: 원래 대화가 그대로
        assertEquals(talk.map { it.id }, f.session.messages.filter { it.role != MessageRole.SYSTEM }.map { it.id })
        assertFalse(f.session.freshConversation)
        assertEquals(false, f.state.sendingMap["s"])
        assertFalse(f.state.compactingSince.containsKey("s"))
        // 정지한 압축은 끝날 때 대기열 처리(onFinished)를 다시 하지 않음 (정지 쪽이 함)
        assertTrue(f.finished.isEmpty())
    }

    @Test
    fun remoteControlReusesCliSessionIdForPromptCacheHit() = runBlocking {
        val remote = AiConnection(id = "r", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL)
        val f = Fixture(this, remote, remote)
        f.repo.updateSession("s") { it.copy(messages = talk, cliSessionId = "cli-live-123", freshConversation = false) }
        val job = f.compactor.compact("s")
        until { f.direct.replies.size == 1 }
        assertEquals("s", f.direct.requests[0].sessionId)
        assertEquals("cli-live-123", f.direct.requests[0].cliSessionId)
        assertFalse(f.direct.requests[0].newConversation)
        assertEquals(ContextCompaction.buildCachedSummarizePrompt(), f.direct.requests[0].prompt)
        f.direct.replies[0].complete(AgentReply("캐시 요약 완료"))
        job?.join()
        assertTrue(f.session.messages.first().content.contains("캐시 요약 완료"))
        assertTrue(f.session.freshConversation)
        assertEquals("", f.session.cliSessionId)
    }

    @Test
    fun compactIdleOnlyCompactsStaleEligibleSessions() = runBlocking {
        val remote = AiConnection(id = "r", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL)
        val f = Fixture(this, remote, remote)
        val now = 10_000_000L
        val idleMs = 55 * 60_000L
        val oldTalk = talk.mapIndexed { i, m -> m.copy(timestamp = now - idleMs - 1_000L + i) }
        val freshTalk = talk.mapIndexed { i, m -> m.copy(timestamp = now - 60_000L + i) }
        f.repo.updateSession("s") { it.copy(messages = freshTalk) }
        assertTrue(f.compactor.compactIdle(now, idleMs).isEmpty())

        f.repo.updateSession("s") { it.copy(messages = oldTalk, cliSessionId = "cli-idle-1") }
        val jobs = f.compactor.compactIdle(now, idleMs)
        assertEquals(1, jobs.size)
        until { f.direct.replies.size == 1 }
        assertEquals("s", f.direct.requests[0].sessionId)
        assertEquals("cli-idle-1", f.direct.requests[0].cliSessionId)
        f.direct.replies[0].complete(AgentReply("유휴 자동 요약"))
        jobs.forEach { it.join() }
        assertTrue(f.session.messages.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
        assertEquals(null, ContextCompaction.nextIdleCompactAtMs(f.repo.sessions, now, idleMs, emptySet()))
    }

    @Test
    fun compactIdleUsesTheMeasuredSizeAndSkipsSessionsWaitingForBackgroundWork() = runBlocking {
        val remote = AiConnection(id = "r", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL)
        val f = Fixture(this, remote, remote)
        val now = 20_000_000L
        val idleMs = 55 * 60_000L
        val minTokens = ContextCompaction.minTokensFromK(50)
        f.repo.updateSession("s") { it.copy(messages = talk.mapIndexed { i, m -> m.copy(timestamp = now - idleMs - 1_000L + i) }, cliSessionId = "cli-1") }
        assertTrue(f.compactor.compactIdle(now, idleMs, minTokens).isEmpty())
        val measured = mapOf("s" to 957_000L)
        assertTrue(f.compactor.compactIdle(now, idleMs, minTokens, measured, waitingIds = setOf("s")).isEmpty())
        val jobs = f.compactor.compactIdle(now, idleMs, minTokens, measured)
        assertEquals(1, jobs.size)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("요약"))
        jobs.forEach { it.join() }
        assertTrue(f.session.messages.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
    }

    @Test
    fun compactIdleRespectsMinTokensThreshold() = runBlocking {
        val remote = AiConnection(id = "r", name = "Claude Code", kind = ConnectionKind.REMOTE_CONTROL)
        val f = Fixture(this, remote, remote)
        val now = 20_000_000L
        val idleMs = 55 * 60_000L
        val minTokens = ContextCompaction.minTokensFromK(30)

        val smallTalk = (1..4).map { i ->
            ChatMessage(
                id = "sm$i",
                role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                content = "a".repeat(3_000),
                timestamp = now - idleMs - 5_000L + i
            )
        }
        f.repo.updateSession("s") { it.copy(messages = smallTalk, cliSessionId = "cli-small") }
        assertTrue(f.compactor.compactIdle(now, idleMs, minTokens).isEmpty())

        val largeTalk = (1..4).map { i ->
            ChatMessage(
                id = "lg$i",
                role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                content = "a".repeat(25_000),
                timestamp = now - idleMs - 5_000L + i
            )
        }
        f.repo.updateSession("s") { it.copy(messages = largeTalk, cliSessionId = "cli-large") }
        val jobs = f.compactor.compactIdle(now, idleMs, minTokens)
        assertEquals(1, jobs.size)
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("30K 이상 요약"))
        jobs.forEach { it.join() }
        assertTrue(f.session.messages.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
    }

    @Test
    fun syncCompactedFromStorageMergesHeadlessResultWithoutOverwritingBusySessions() {
        val s1 = AgentSession(id = "s1", projectId = "p", title = "1", messages = talk, cliSessionId = "cli-1")
        val s2 = AgentSession(id = "s2", projectId = "p", title = "2", messages = talk, cliSessionId = "cli-2")
        val storage = FakeStorage(listOf(s1, s2))
        val uiRepo = SessionRepository(storage, restoreInterrupted = false)

        // 백그라운드 헤드리스 저장소가 s1, s2 를 압축해 디스크에 저장한 상황 시뮬레이션
        val compactedMsg = ChatMessage(
            id = "${ContextCompaction.COMPACT_ID_PREFIX}999999",
            role = MessageRole.ASSISTANT,
            content = "헤드리스 요약"
        )
        storage.saveSessions(
            listOf(
                s1.copy(messages = listOf(compactedMsg) + talk.takeLast(2), cliSessionId = "", freshConversation = true),
                s2.copy(messages = listOf(compactedMsg) + talk.takeLast(2), cliSessionId = "", freshConversation = true)
            )
        )

        // s2 는 포그라운드에서 실행 중(busy)이므로 덮어쓰지 않고 s1 만 동기화되어야 함
        val synced = uiRepo.syncCompactedFromStorage(compactedIds = setOf("s1", "s2"), busyIds = setOf("s2"))
        assertEquals(1, synced)
        val uiS1 = uiRepo.sessions.first { it.id == "s1" }
        val uiS2 = uiRepo.sessions.first { it.id == "s2" }
        assertTrue(uiS1.messages.first().id.startsWith(ContextCompaction.COMPACT_ID_PREFIX))
        assertTrue(uiS1.freshConversation)
        assertEquals("", uiS1.cliSessionId)
        assertEquals(talk, uiS2.messages)
        assertEquals("cli-2", uiS2.cliSessionId)
    }
}
