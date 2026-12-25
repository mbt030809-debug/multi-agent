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
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.IMPORTED_ID_PREFIX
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

class HandoffRunnerTest {
    private val old = AiConnection(id = "old", name = "OLD", kind = ConnectionKind.CLAUDE_API)
    private val next = AiConnection(id = "new", name = "NEW", kind = ConnectionKind.OPENAI_API)
    private val helper = AiConnection(id = "help", name = "HELP", kind = ConnectionKind.GEMINI_API)
    private val cli = AiConnection(id = "cli", name = "CLI", kind = ConnectionKind.TERMUX_CLI)
    private val webConn = AiConnection(id = "web", name = "CLAUDE_WEB", kind = ConnectionKind.CLAUDE_WEB, endpointUrl = "https://claude.ai/new")
    private val bridgeConn = AiConnection(id = "rc", name = "CLAUDE_RC", kind = ConnectionKind.REMOTE_CONTROL)

    private val summary = "목표: 앱 수정\n파일 경로: /home/a/Main.kt\n남은 일: 빌드"

    private val talk = (1..6).map {
        ChatMessage(id = "m$it", role = if (it % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT, content = "글$it")
    }

    private val earlier = listOf(ChatMessage(id = "e1", role = MessageRole.USER, content = "받는 쪽의 이전 글"))

    private class FakeStorage(var stored: List<AgentSession>) : SessionStorage {
        override fun loadSessions(): List<AgentSession> = stored
        override fun saveSessions(sessions: List<AgentSession>) { stored = sessions }
    }

    private class FakeWeb : WebPort {
        var attachOk = true
        val attachedFiles = mutableListOf<Pair<String, String>>()
        val requests = mutableListOf<AgentRequest>()
        val replies = mutableListOf<CompletableDeferred<AgentReply>>()
        override suspend fun ensureLoaded(key: String, url: String) {}
        override suspend fun readQuestion(key: String): String? = null
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String = "{}"
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply {
            val reply = CompletableDeferred<AgentReply>()
            requests.add(request)
            replies.add(reply)
            return reply.await()
        }
        override suspend fun attachFile(
            key: String,
            url: String,
            conversationUrl: String,
            filename: String,
            mimeType: String,
            bytes: ByteArray,
            contentUri: String?
        ): Boolean {
            attachedFiles.add(filename to bytes.toString(Charsets.UTF_8))
            return attachOk
        }
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 5L
    }

    private class ManualDirect : DirectPort {
        var uploadPath: String? = "/home/mbta-uploads/handoff_t.txt"
        val uploadedFiles = mutableListOf<Pair<String, String>>()
        val requests = mutableListOf<AgentRequest>()
        val replies = mutableListOf<CompletableDeferred<AgentReply>>()
        override suspend fun send(request: AgentRequest): AgentReply {
            val reply = CompletableDeferred<AgentReply>()
            requests.add(request)
            replies.add(reply)
            return reply.await()
        }
        override suspend fun progress(sessionId: String): List<String> = emptyList()
        override suspend fun uploadFile(filename: String, bytes: ByteArray): String? {
            uploadedFiles.add(filename to bytes.toString(Charsets.UTF_8))
            return uploadPath
        }
    }

    private class FakeEnv(private val all: List<AiConnection>) : ChatEnv, HandoffEnv {
        var failure: Triple<HandoffRequest, AiConnection?, String>? = null
        var deliveredTo: String? = null
        val toasts = mutableListOf<String>()
        override fun connectionList() = all
        override fun enabledConnections() = all
        override fun projectFor(session: AgentSession) = Project(id = "p", name = "프로젝트")
        override fun projectContextOn() = false
        override fun currentActiveSessionId() = "s"
        override fun toast(message: String, long: Boolean) { toasts.add(message) }
        override fun notifyEvent(sessionId: String, title: String, body: String, isUrgent: Boolean, actions: List<String>) {}
        override fun recordReplyUsage(conn: AiConnection, reply: AgentReply) {}
        override fun cancelWebRequest(key: String) {}
        override suspend fun cancelBridgeSession(sessionId: String) {}
        override val webCancelDelayMs = 0L
        override val webAttachDelayMs = 0L
        override suspend fun gitSnapshot(dir: String) = ""
        override fun releaseWeb(key: String) {}
        override fun onDelivering(sourceId: String, targetId: String) { deliveredTo = targetId }
        override fun onSummaryFailed(request: HandoffRequest, failed: AiConnection?, reason: String) {
            failure = Triple(request, failed, reason)
        }
    }

    private inner class Fixture(
        scope: CoroutineScope,
        from: AiConnection = old,
        to: AiConnection = next,
        sourceMessages: List<ChatMessage> = talk
    ) {
        val repo = SessionRepository(
            FakeStorage(
                listOf(
                    AgentSession(id = "s", projectId = "p", title = "t", connectionId = from.id, messages = sourceMessages),
                    AgentSession(id = "r", projectId = "p", title = "받는 세션", connectionId = to.id, messages = earlier)
                )
            )
        )
        val state = ChatRunState()
        val web = FakeWeb()
        val direct = ManualDirect()
        val env = FakeEnv(listOf(old, next, helper, cli, webConn, bridgeConn))
        private val gateway = AgentGateway(web, direct)
        val chat = ChatRunner(repo, state, gateway, scope, env)
        val runner = HandoffRunner(repo, state, gateway, scope, chat, env, env)
        val session get() = repo.sessions.single { it.id == "s" }
        val receiver get() = repo.sessions.single { it.id == "r" }
        fun request(smart: Boolean = true, summarizer: AiConnection? = null, autoSend: Boolean = true) =
            HandoffRequest("s", "r", smartSummary = smart, includeGit = false, autoSend = autoSend, summarizer = summarizer)
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(5000L) { while (!condition()) yield() }

    @Test
    fun oldAiSummarizesThenNewAiGetsSummaryAndRecentOriginals() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request())
        until { f.direct.replies.size == 1 }
        assertEquals("old", f.direct.requests[0].connection.id)
        assertEquals(talk, f.direct.requests[0].history)
        assertTrue(f.direct.requests[0].prompt.startsWith(HandoffText.REQUEST_TAG))
        assertEquals("old", f.session.connectionId)
        f.direct.replies[0].complete(AgentReply(summary))
        until { f.direct.replies.size == 2 }
        val body = f.direct.requests[1].prompt
        assertEquals("new", f.direct.requests[1].connection.id)
        assertTrue(body.contains("/home/a/Main.kt"))
        assertTrue(body.contains("글3") && body.contains("글6"))
        assertFalse(body.contains("글2"))
        assertEquals("r", f.env.deliveredTo)
        assertEquals(false, f.state.sendingMap["s"])
        f.direct.replies[1].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
        // 원래 세션은 그대로, 받는 세션은 이전 대화 뒤에 붙음
        assertEquals("old", f.session.connectionId)
        assertEquals(talk, f.session.messages)
        assertEquals(earlier, f.receiver.messages.take(1))
        assertTrue(f.receiver.messages.any { it.role == MessageRole.ASSISTANT && it.content.contains("확인") })
    }

    @Test
    fun receivingSessionTakesSourceTitle() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request(smart = false, autoSend = false))
        until { f.env.deliveredTo != null && f.receiver.messages.size == earlier.size + 1 + talk.size }
        assertEquals("t", f.receiver.title)
        assertEquals("t", f.session.title)
    }

    @Test
    fun withoutAutoSendHandoffIsOnlyShownInReceivingSession() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request(smart = false, autoSend = false))
        // 받는 쪽의 이전 글 + 안내(전문 포함) + 이전 대화 복사본
        until { f.env.deliveredTo != null && f.receiver.messages.size == earlier.size + 1 + talk.size }
        assertTrue(f.receiver.messages[earlier.size].content.contains("글6"))
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(talk, f.session.messages)
    }

    @Test
    fun closedReceivingSessionGetsNothing() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request())
        until { f.direct.replies.size == 1 }
        f.repo.update { list -> list.filterNot { it.id == "r" } }
        f.direct.replies[0].complete(AgentReply(summary))
        until { f.state.sendingMap["s"] == false }
        yield()
        assertEquals(1, f.direct.requests.size)
        assertEquals(null, f.env.deliveredTo)
        assertEquals(talk, f.session.messages)
    }

    @Test
    fun busyReceivingSessionQueuesHandoff() = runBlocking {
        val f = Fixture(this)
        f.state.sendingMap["r"] = true
        f.runner.start(f.request(smart = false))
        until { f.state.queuedPromptsMap["r"].orEmpty().isNotEmpty() }
        assertTrue(f.state.queuedPromptsMap.getValue("r").single().contains("글6"))
        assertTrue(f.direct.requests.isEmpty())
    }

    @Test
    fun failureKeepsConversationAndAnotherAiCanSummarizeFromSavedMessages() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request())
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("", error = "limit"))
        until { f.env.failure != null }
        assertEquals("old", f.session.connectionId)
        assertEquals(talk, f.session.messages)
        assertEquals(false, f.state.sendingMap["s"])
        assertEquals("old", f.env.failure?.second?.id)

        f.runner.start(f.env.failure!!.first.copy(summarizer = helper))
        until { f.direct.replies.size == 2 }
        assertEquals("help", f.direct.requests[1].connection.id)
        assertTrue(f.direct.requests[1].history.isEmpty())
        assertTrue(f.direct.requests[1].prompt.contains("글1"))
        f.direct.replies[1].complete(AgentReply(summary))
        until { f.direct.replies.size == 3 }
        assertEquals("new", f.direct.requests[2].connection.id)
        assertEquals("old", f.session.connectionId)
        f.direct.replies[2].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun replyThatIsNotASummaryKeepsConversation() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request())
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("사용 한도에 도달했습니다"))
        until { f.env.failure != null }
        assertEquals(talk, f.session.messages)
        assertEquals(1, f.direct.requests.size)
    }

    @Test
    fun cancelKeepsConversationAndDoesNotSwitch() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request())
        until { f.direct.replies.size == 1 }
        val job = f.state.activeJobs.getValue("s")
        f.chat.cancelSessionTask(f.session, old)
        job.join()
        assertEquals("old", f.session.connectionId)
        assertEquals(talk, f.session.messages.filter { it.role != MessageRole.SYSTEM })
        assertTrue(f.session.messages.none { it.content.startsWith(HandoffText.PROGRESS_PREFIX) })
        assertEquals(null, f.env.failure)
    }

    @Test
    fun termuxIsNeverAskedToSummarize() = runBlocking {
        val f = Fixture(this, from = cli)
        f.runner.start(f.request())
        until { f.env.failure != null }
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(talk, f.session.messages)
    }

    @Test
    fun fullModeSendsEveryMessageWithoutSummaryRequest() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request(smart = false))
        until { f.direct.replies.size == 1 }
        assertEquals("new", f.direct.requests[0].connection.id)
        assertTrue(f.direct.requests[0].prompt.contains("글1") && f.direct.requests[0].prompt.contains("글6"))
        f.direct.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun previousConversationIsCopiedAsBubblesButNotSentAgain() = runBlocking {
        val f = Fixture(this)
        f.runner.start(f.request(smart = false))
        until { f.direct.replies.size == 1 }
        val copies = f.receiver.messages.filter { it.id.startsWith(IMPORTED_ID_PREFIX) }
        // 화면에는 이전 대화가 같은 순서·같은 글·같은 말하는 사람으로 보임
        assertEquals(talk.map { it.content to it.role }, copies.map { it.content to it.role })
        // 새 AI 에게는 전문이 한 번만 가고, 복사본이 대화 기록으로 또 가지 않음
        assertTrue(f.direct.requests[0].history.none { it.id.startsWith(IMPORTED_ID_PREFIX) })
        assertEquals(1, f.direct.requests.size)
        f.direct.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
        // 원래 세션은 그대로
        assertEquals(talk, f.session.messages)
    }

    @Test
    fun summaryExchangeIsDroppedFromRefetchedHistory() {
        val fetched = talk + listOf(
            ChatMessage(id = "q", role = MessageRole.USER, content = HandoffText.summaryPrompt("")),
            ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = summary)
        )
        assertEquals(talk, HandoffText.withoutSummaryExchange(fetched))
    }

    @Test
    fun compactionExchangeIsDroppedFromRefetchedCliHistory() {
        val request = ContextCompaction.buildCachedSummarizePrompt()
        val fetched = talk + listOf(
            ChatMessage(id = "q", role = MessageRole.USER, content = "\n\n<pasted_content id=\"3c13\">\n$request\n</pasted_content id=\"3c13\">\n"),
            ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = summary)
        )
        assertEquals(talk, HandoffText.withoutSummaryExchange(fetched))
        // 요청 글을 인용한 사용자 글과 그 답은 남김
        val quoted = talk + listOf(
            ChatMessage(id = "q", role = MessageRole.USER, content = "[이전 대화 요약]\n$request\n\n[이번 요청]\n검토해"),
            ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = "검토했습니다")
        )
        assertEquals(quoted, HandoffText.withoutSummaryExchange(quoted))
    }

    @Test
    fun leftoverProgressNoticeIsClosedAfterRestart() {
        val session = AgentSession(
            id = "s", projectId = "p", title = "t", connectionId = "old",
            messages = talk + ChatMessage(id = "w", role = MessageRole.SYSTEM, content = HandoffText.PROGRESS_PREFIX + " — OLD")
        )
        val closed = InterruptedMessages.interrupt(session, InterruptedMessages.RESTARTED, "중단")
        assertFalse(closed.messages.last().content.startsWith(HandoffText.PROGRESS_PREFIX))
        assertEquals(talk, closed.messages.dropLast(1))
    }

    @Test
    fun chainedHandoffDoesNotDuplicateImportedBubblesOrNestHeaders() = runBlocking {
        val f = Fixture(this)
        // 1차 전달: s -> r (전체 원문)
        f.runner.start(f.request(smart = false))
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("숙지했습니다"))
        until { f.state.sendingMap["r"] == false }

        // r 에서 추가 대화 뒤 3번째 세션 c 로 2차 전달
        f.repo.update { list ->
            list.map {
                if (it.id == "r") it.copy(
                    messages = it.messages + ChatMessage(id = "u_next", role = MessageRole.USER, content = "추가 질문")
                ) else it
            } + AgentSession(id = "c", projectId = "p", title = "세션 C", connectionId = helper.id)
        }
        f.runner.start(HandoffRequest("r", "c", smartSummary = false, includeGit = false, autoSend = true))
        until { f.direct.replies.size == 2 }
        val secondPrompt = f.direct.requests[1].prompt
        // [세션 인수인계 — 머리말이 한 번만 나와야 함
        assertEquals(1, Regex(Regex.escape(HandoffText.CONTEXT_PREFIX)).findAll(secondPrompt).count())
        // 원본 글1·글6·추가 질문이 각각 한 번씩만 포함되어야 함
        assertEquals(1, Regex("글1").findAll(secondPrompt).count())
        assertEquals(1, Regex("글6").findAll(secondPrompt).count())
        assertTrue(secondPrompt.contains("추가 질문"))
        f.direct.replies[1].complete(AgentReply("확인"))
        until { f.state.sendingMap["c"] == false }
    }

    @Test
    fun nestedHandoffFromWebHistoryIsUnwrapped() {
        val inner = HandoffText.context(
            sessionTitle = "세션 1", fromName = "A", toName = "B",
            projectName = "P", workDir = "", messages = talk.take(2),
            summary = null, summaryAuthor = "", gitSnapshot = ""
        )
        val outer = HandoffText.context(
            sessionTitle = "세션 2", fromName = "B", toName = "C",
            projectName = "P", workDir = "",
            messages = listOf(
                ChatMessage(id = "w1", role = MessageRole.USER, content = inner),
                ChatMessage(id = "w2", role = MessageRole.ASSISTANT, content = "숙지했습니다"),
                ChatMessage(id = "w3", role = MessageRole.USER, content = "후속 질문")
            ),
            summary = null, summaryAuthor = "", gitSnapshot = ""
        )
        assertEquals(1, Regex(Regex.escape(HandoffText.CONTEXT_PREFIX)).findAll(outer).count())
        assertTrue(outer.contains("[User]: 글1"))
        assertTrue(outer.contains("[Assistant]: 글2"))
        assertTrue(outer.contains("[User]: 후속 질문"))
    }

    private val longTalk = listOf(
        ChatMessage(id = "l1", role = MessageRole.USER, content = "긴본문".repeat(2200)),
        ChatMessage(id = "l2", role = MessageRole.ASSISTANT, content = "긴답변")
    )

    @Test
    fun longHandoffToWebAttachesTxtFileAndSendsShortPrompt() = runBlocking {
        val f = Fixture(this, from = old, to = webConn, sourceMessages = longTalk)
        f.runner.start(f.request(smart = false))
        until { f.web.replies.size == 1 }
        assertEquals(1, f.web.attachedFiles.size)
        val (filename, content) = f.web.attachedFiles[0]
        assertTrue(filename.startsWith("handoff_") && filename.endsWith(".txt"))
        assertTrue(content.length > HandoffText.TXT_THRESHOLD)
        val sentPrompt = f.web.requests[0].prompt
        assertTrue(sentPrompt.length < 1000)
        assertTrue(sentPrompt.contains(filename))
        assertTrue(f.receiver.messages[earlier.size].content.contains("txt 첨부"))
        f.web.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun longHandoffToWebAbortsWhenAttachFails() = runBlocking {
        val f = Fixture(this, from = old, to = webConn, sourceMessages = longTalk)
        f.web.attachOk = false
        f.runner.start(f.request(smart = false))
        until { f.state.sendingMap["s"] == false && f.env.toasts.isNotEmpty() }
        assertEquals(null, f.env.deliveredTo)
        assertTrue(f.web.requests.isEmpty())
        assertEquals(earlier, f.receiver.messages)
        assertTrue(f.env.toasts.any { it.contains("첨부에 실패") })
    }

    @Test
    fun longHandoffToBusyWebAbortsWithoutSending() = runBlocking {
        val f = Fixture(this, from = old, to = webConn, sourceMessages = longTalk)
        f.state.sendingMap["r"] = true
        f.runner.start(f.request(smart = false))
        until { f.state.sendingMap["s"] == false && f.env.toasts.isNotEmpty() }
        assertEquals(null, f.env.deliveredTo)
        assertTrue(f.web.attachedFiles.isEmpty())
        assertTrue(f.env.toasts.any { it.contains("응답 중") })
    }

    @Test
    fun longHandoffToBridgeUploadsTxtAndSendsPathPrompt() = runBlocking {
        val f = Fixture(this, from = old, to = bridgeConn, sourceMessages = longTalk)
        f.runner.start(f.request(smart = false))
        until { f.direct.replies.size == 1 }
        assertEquals(1, f.direct.uploadedFiles.size)
        val sentPrompt = f.direct.requests[0].prompt
        assertTrue(sentPrompt.length < 1000)
        assertTrue(sentPrompt.contains("/home/mbta-uploads/handoff_t.txt"))
        assertTrue(f.receiver.messages[earlier.size].content.contains("txt 첨부"))
        f.direct.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun longHandoffToBridgeAbortsWhenUploadFails() = runBlocking {
        val f = Fixture(this, from = old, to = bridgeConn, sourceMessages = longTalk)
        f.direct.uploadPath = null
        f.runner.start(f.request(smart = false))
        until { f.state.sendingMap["s"] == false && f.env.toasts.isNotEmpty() }
        assertEquals(null, f.env.deliveredTo)
        assertTrue(f.direct.requests.isEmpty())
        assertEquals(earlier, f.receiver.messages)
        assertTrue(f.env.toasts.any { it.contains("업로드에 실패") })
    }

    @Test
    fun longHandoffToApiStillSendsFullTextDirectly() = runBlocking {
        val f = Fixture(this, from = old, to = next, sourceMessages = longTalk)
        f.runner.start(f.request(smart = false))
        until { f.direct.replies.size == 1 }
        assertTrue(f.direct.uploadedFiles.isEmpty())
        assertTrue(f.web.attachedFiles.isEmpty())
        assertTrue(f.direct.requests[0].prompt.length > HandoffText.TXT_THRESHOLD)
        f.direct.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun txtFilenameSanitizesSpecialCharacters() {
        assertEquals("handoff_세션_1_테스트.txt", HandoffText.txtFilename("세션 1 / 테스트!"))
        assertEquals("handoff_session.txt", HandoffText.txtFilename("   ///   "))
    }

    @Test
    fun longSummaryViaBridgeUploadsTxtFile() = runBlocking {
        val f = Fixture(this, from = old, to = next, sourceMessages = longTalk)
        f.runner.start(f.request(smart = true, summarizer = bridgeConn))
        until { f.direct.replies.size == 1 }
        assertEquals(1, f.direct.uploadedFiles.size)
        val prompt = f.direct.requests[0].prompt
        assertTrue(prompt.startsWith(HandoffText.REQUEST_TAG))
        assertTrue(prompt.length < 1200)
        assertTrue(prompt.contains("/home/mbta-uploads/handoff_t.txt"))
        f.direct.replies[0].complete(AgentReply(summary))
        until { f.direct.replies.size == 2 }
        f.direct.replies[1].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }

    @Test
    fun longSummaryViaWebAttachesTxtFile() = runBlocking {
        val f = Fixture(this, from = old, to = next, sourceMessages = longTalk)
        f.runner.start(f.request(smart = true, summarizer = webConn))
        until { f.web.replies.size == 1 }
        assertEquals(1, f.web.attachedFiles.size)
        val prompt = f.web.requests[0].prompt
        assertTrue(prompt.startsWith(HandoffText.REQUEST_TAG))
        assertTrue(prompt.length < 1200)
        f.web.replies[0].complete(AgentReply(summary))
        until { f.direct.replies.size == 1 }
        f.direct.replies[0].complete(AgentReply("확인"))
        until { f.state.sendingMap["r"] == false }
    }
}
