package com.mbta.app.agent

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentGatewayTest {
    private val gemini = AiConnection(id = "g", name = "Gemini", kind = ConnectionKind.GEMINI_WEB, endpointUrl = "https://gemini.google.com/app")
    private val api = AiConnection(id = "a", name = "API", kind = ConnectionKind.CLAUDE_API)

    private class FakeWeb : WebPort {
        val calls = mutableListOf<String>()
        var switchJson = "{\"clicked\":\"Neon\",\"after\":\"Neon\",\"picker\":\"Old\"}"
        var leftoverCard: String? = null
        var url = "https://gemini.google.com/app/abc123"
        var gate: CompletableDeferred<Unit>? = null
        var sendCancelled = false
        /** 새로고침을 막고 있는 창 수 */
        var holds = 0
        override fun beginUse(key: String) { holds++ }
        override fun endUse(key: String) { holds-- }
        override suspend fun ensureLoaded(key: String, url: String) { calls.add("load $url") }
        override suspend fun readQuestion(key: String): String? { questionReads++; return leftoverCard }
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String { calls.add("switch $value"); return switchJson }
        /** showsModel 이 차례로 돌려줄 값. 비면 true */
        val shown = ArrayDeque<Boolean?>()
        override suspend fun showsModel(key: String, model: String): Boolean? = if (shown.isEmpty()) true else shown.removeFirst()
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply {
            calls.add("send ${request.prompt}")
            onChunk("부분")
            try { gate?.await() } catch (e: Throwable) { sendCancelled = true; throw e }
            return AgentReply("답", inputTokens = 3, outputTokens = 4)
        }
        override fun currentUrl(key: String) = url
        var interval = 5L
        var questionReads = 0
        override fun checkIntervalMs(key: String) = interval
        override fun cancelRequest(key: String) { calls.add("cancel $key") }
        override suspend fun insertWhileAnswering(key: String, kindName: String, text: String): Boolean {
            calls.add("insert $key $kindName $text")
            return true
        }
        override fun answerQuestion(key: String, title: String, indices: List<Int>, customText: String, onResult: (Boolean) -> Unit) {
            calls.add("answer $key $title $indices $customText")
            onResult(true)
        }
        override fun skipQuestion(key: String, onResult: (Boolean) -> Unit) {
            calls.add("skip $key")
            onResult(true)
        }
        override fun clickActionButton(key: String, label: String, onResult: (Boolean) -> Unit) {
            calls.add("click $key $label")
            onResult(true)
        }
        override fun diagnostics(): WebDiagnostics = object : WebDiagnostics {
            override fun getLogsText(): String { calls.add("diag logs"); return "LOG" }
            override fun dumpDom(key: String, onResult: (String) -> Unit) { calls.add("diag dom $key"); onResult("DOM") }
            override fun dumpSidebar(key: String, onResult: (String) -> Unit) { calls.add("diag sidebar $key"); onResult("SIDE") }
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
            calls.add("attach $key $filename $mimeType ${contentUri.orEmpty()}")
            return true
        }
    }

    private class FakeDirect : DirectPort {
        var last: AgentRequest? = null
        var progressCalls = 0
        var delayMs = 0L
        override suspend fun send(request: AgentRequest): AgentReply { last = request; delay(delayMs); return AgentReply("api답") }
        override suspend fun progress(sessionId: String): List<String> { progressCalls++; return listOf("💬 a", "⚙️ tool", "💬 a") }
    }

    @Test
    fun workIsMeasuredWhileAskingAndWrittenOnTheReply() = runBlocking {
        var now = 1_000L
        val sent = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var recovered = false
        val direct = object : DirectPort {
            override suspend fun send(request: AgentRequest): AgentReply { sent.complete(Unit); gate.await(); return AgentReply("답", recovered = recovered) }
            override suspend fun progress(sessionId: String): List<String> = emptyList()
            override fun outputTokens(sessionId: String): Long = 420L
        }
        val gateway = AgentGateway(FakeWeb(), direct, clock = { now })
        val api = AiConnection(id = "a", name = "API", kind = ConnectionKind.REMOTE_CONTROL)
        val job = async { gateway.ask(AgentRequest(api, "p", "", sessionId = "s1")) }
        sent.await()
        now = 66_000L
        assertEquals(com.mbta.app.model.WorkStat(65_000L, 420L), gateway.work("s1"))
        assertNull(gateway.work("s2"))
        gate.complete(Unit)
        assertEquals(65_000L, job.await().elapsedMs)
        assertNull(gateway.work("s1"))
        // 이어받기는 원래 보낸 때부터 셈. 이미 끝나 있던 답은 언제 끝났는지 몰라 적지 않음
        assertEquals(46_000L, gateway.ask(AgentRequest(api, "", "", sessionId = "s1", reattach = true, startedAtMs = 20_000L)).elapsedMs)
        recovered = true
        assertEquals(0L, gateway.ask(AgentRequest(api, "", "", sessionId = "s1", reattach = true, startedAtMs = 20_000L)).elapsedMs)
    }

    @Test
    fun webPreparesThenSendsAndReturnsSavableUrl() = runBlocking {
        val web = FakeWeb()
        val partials = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val reply = AgentGateway(web, FakeDirect()).ask(
            AgentRequest(gemini, "안녕", "g#1", webModel = "Neon"),
            object : AgentListener {
                override fun onPartial(text: String) { partials.add(text) }
                override fun onNotice(message: String, long: Boolean) { notices.add(message) }
            }
        )
        assertEquals(listOf("load https://gemini.google.com/app", "switch Neon", "send 안녕"), web.calls)
        assertEquals("답", reply.text)
        assertEquals("https://gemini.google.com/app/abc123", reply.conversationUrl)
        assertEquals(listOf("부분"), partials)
        assertTrue(reply.warnings.isEmpty())
        assertTrue(notices.isEmpty()) // 전환 성공은 알리지 않음
    }

    @Test
    fun unansweredQuestionCardIsNotClosedAndNothingIsSent() = runBlocking {
        val web = FakeWeb().apply { leftoverCard = "{\"question\":\"q\"}" }
        val cards = mutableListOf<String?>()
        val reply = AgentGateway(web, FakeDirect()).ask(
            AgentRequest(gemini, "안녕", "g#1", webModel = "Neon"),
            object : AgentListener {
                override fun onQuestion(json: String?) { cards.add(json) }
            }
        )
        assertTrue(reply.heldForQuestion)
        assertEquals(listOf<String?>(web.leftoverCard), cards)
        assertEquals(listOf("load https://gemini.google.com/app"), web.calls)
        assertEquals(0, web.holds)
    }

    @Test
    fun webWindowIsHeldWhileAskingAndReleasedAfterCancel() = runBlocking {
        val web = FakeWeb().apply { gate = CompletableDeferred() }
        val job = launch { AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1")) }
        while (web.calls.none { it.startsWith("send") }) delay(5)
        assertEquals(1, web.holds)
        job.cancelAndJoin()
        assertEquals(0, web.holds)
    }

    @Test
    fun questionIsCheckedRightAwayWhenViewingStarts() = runBlocking {
        val web = FakeWeb().apply { interval = 60_000L; gate = CompletableDeferred() }
        val remote = AiConnection(id = "r", name = "Remote", kind = ConnectionKind.REMOTE_WEB, endpointUrl = "https://claude.ai/code")
        val job = launch { AgentGateway(web, FakeDirect()).ask(AgentRequest(remote, "p", "r#1")) }
        // 남은 질문 확인 1번 + 첫 감시 확인 1번 뒤에는 60초 대기
        withTimeout(AgentGateway.QUESTION_FIRST_CHECK_MS + 3000L) { while (web.questionReads < 2) delay(20) }
        delay(500)
        assertEquals(2, web.questionReads)
        web.interval = 3_000L
        withTimeout(AgentGateway.WAKE_STEP_MS + 1500L) { while (web.questionReads < 3) delay(20) }
        job.cancelAndJoin()
    }

    @Test
    fun appliedModelIsNotSwitchedAgainUntilForgotten() = runBlocking {
        val web = FakeWeb()
        val gateway = AgentGateway(web, FakeDirect())
        val request = AgentRequest(gemini, "p", "g#1", webModel = "Neon")
        gateway.ask(request)
        gateway.ask(request)
        assertEquals(1, web.calls.count { it == "switch Neon" })
        gateway.forgetWebSettings("g#1")
        gateway.ask(request)
        assertEquals(2, web.calls.count { it == "switch Neon" })
    }

    @Test
    fun failedModelAndEffortSwitchShowOneCombinedNotice() = runBlocking {
        val claude = AiConnection(id = "c", name = "Claude", kind = ConnectionKind.CLAUDE_WEB, endpointUrl = "https://claude.ai/new")
        val web = FakeWeb().apply { switchJson = "{\"error\":\"nopicker\"}" }
        val notices = mutableListOf<String>()
        val listener = object : AgentListener {
            override fun onNotice(message: String, long: Boolean) { notices.add(message) }
        }
        AgentGateway(web, FakeDirect()).ask(AgentRequest(claude, "p", "c#1", webModel = "Neon", webEffort = "높음"), listener)
        assertEquals(1, notices.size)
        assertTrue(notices.single().contains("모델") && notices.single().contains("effort"))
    }

    @Test
    fun successfulSwitchShowsNoNotice() = runBlocking {
        val web = FakeWeb()
        val notices = mutableListOf<String>()
        val listener = object : AgentListener {
            override fun onNotice(message: String, long: Boolean) { notices.add(message) }
        }
        AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1", webModel = "Neon"), listener)
        assertEquals(1, web.calls.count { it == "switch Neon" })
        assertTrue(notices.isEmpty())
    }

    @Test
    fun failedSwitchAddsWarningAndRetriesNextTime() = runBlocking {
        val web = FakeWeb().apply { switchJson = "{\"error\":\"nopicker\"}" }
        val gateway = AgentGateway(web, FakeDirect())
        val request = AgentRequest(gemini, "p", "g#1", webModel = "Neon")
        val reply = gateway.ask(request)
        assertTrue(reply.warnings.single().contains("모델 버튼을 못 찾음"))
        assertTrue(reply.withWarnings(reply.text).endsWith("\n\n답"))
        gateway.ask(request)
        assertEquals(2, web.calls.count { it == "switch Neon" })
        gateway.ask(request.copy(applyWebSettings = false))
        assertEquals(2, web.calls.count { it == "switch Neon" })
    }

    private val checkable = "{\"clicked\":\"Neon\",\"after\":\"Neon\",\"picker\":\"Old\",\"labelMatches\":true}"

    @Test
    fun revertedModelIsSwitchedAgainBeforeNextSend() = runBlocking {
        val web = FakeWeb().apply { switchJson = checkable }
        val gateway = AgentGateway(web, FakeDirect())
        val request = AgentRequest(gemini, "p", "g#1", webModel = "Neon")
        gateway.ask(request)
        web.shown.add(false) // 다음 전송 전에 보니 웹이 이전 모델
        val reply = gateway.ask(request)
        assertEquals(2, web.calls.count { it == "switch Neon" })
        assertTrue(reply.warnings.isEmpty())
    }

    @Test
    fun modelRevertedRightAfterSwitchIsAppliedOnceMore() = runBlocking {
        val web = FakeWeb().apply { switchJson = checkable; shown.add(false) }
        AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1", webModel = "Neon"))
        assertEquals(listOf("switch Neon", "switch Neon", "send p"), web.calls.drop(1))
    }

    @Test
    fun modelRevertedDuringReplyAddsWarningAndRetries() = runBlocking {
        val web = FakeWeb().apply { switchJson = checkable; shown.add(true); shown.add(false) }
        val gateway = AgentGateway(web, FakeDirect())
        val request = AgentRequest(gemini, "p", "g#1", webModel = "Neon")
        assertTrue(gateway.ask(request).warnings.single().contains("답을 받은 뒤"))
        gateway.ask(request)
        assertEquals(2, web.calls.count { it == "switch Neon" })
    }

    @Test
    fun uncheckableLabelOrMissingButtonDoesNotWarn() = runBlocking {
        val plain = FakeWeb().apply { shown.add(false); shown.add(false) } // 버튼 글자로 확인할 수 없는 사이트
        val first = AgentGateway(plain, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1", webModel = "Neon"))
        assertTrue(first.warnings.isEmpty())
        assertEquals(1, plain.calls.count { it == "switch Neon" })
        val gone = FakeWeb().apply { switchJson = checkable; shown.add(null); shown.add(null) }
        assertTrue(AgentGateway(gone, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1", webModel = "Neon")).warnings.isEmpty())
        assertEquals(1, gone.calls.count { it == "switch Neon" })
    }

    @Test
    fun unsavableUrlIsNotReturned() = runBlocking {
        val web = FakeWeb().apply { url = "https://gemini.google.com/app" }
        assertNull(AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1")).conversationUrl)
    }

    @Test
    fun cancellingAskCancelsWebSend() = runBlocking {
        val web = FakeWeb().apply { gate = CompletableDeferred() }
        val job = launch { AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1")) }
        while (web.calls.none { it.startsWith("send") }) yield()
        job.cancelAndJoin()
        assertTrue(web.sendCancelled)
    }

    @Test
    fun apiGoesDirectWithoutProgressPolling() = runBlocking {
        val direct = FakeDirect()
        val web = FakeWeb()
        val reply = AgentGateway(web, direct).ask(AgentRequest(api, "p", "a#1", sessionId = "s"))
        assertEquals("api답", reply.text)
        assertEquals("s", direct.last?.sessionId)
        assertEquals(0, direct.progressCalls)
        assertTrue(web.calls.isEmpty())
    }

    @Test
    fun bridgeReportsFilteredProgressAndStopsAfterReply() = runBlocking {
        val direct = FakeDirect().apply { delayMs = AgentGateway.PROGRESS_CHECK_MS * 2 + 300 }
        val seen = mutableListOf<List<String>>()
        val cli = AiConnection(id = "c", name = "CLI", kind = ConnectionKind.TERMUX_CLI)
        val result = async {
            AgentGateway(FakeWeb(), direct).ask(
                AgentRequest(cli, "p", "c#1", sessionId = "s"),
                object : AgentListener { override fun onProgress(lines: List<String>) { seen.add(lines) } }
            )
        }
        result.await()
        assertEquals(listOf("💬 a"), seen.first())
        val calls = direct.progressCalls
        delay(AgentGateway.PROGRESS_CHECK_MS + 200)
        assertEquals(calls, direct.progressCalls)
    }

    @Test
    fun askMarkerIsStrippedFromText() {
        val card = "{\"question\":\"색을 고르세요\",\"options\":[{\"label\":\"빨강\"}]}"
        assertEquals("글", stripAskMarker(withAskMarker("글", card)))
    }

    @Test
    fun claudeWebEffortIsAppliedAfterModelEvenForHaikuAndAgainAfterModelChange() = runBlocking {
        val web = FakeWeb().apply { switchJson = "{\"clicked\":\"x\",\"after\":\"y\",\"picker\":\"Old\",\"already\":true}"; url = "https://claude.ai/chat/abc123" }
        val claude = AiConnection(id = "w", name = "Claude", kind = ConnectionKind.CLAUDE_WEB, endpointUrl = "https://claude.ai")
        val gateway = AgentGateway(web, FakeDirect())
        gateway.ask(AgentRequest(claude, "하나", "w#1", webModel = "Haiku 5.5", webEffort = "높음"))
        gateway.ask(AgentRequest(claude, "둘", "w#1", webModel = "Haiku 5.5", webEffort = "높음"))
        gateway.ask(AgentRequest(claude, "셋", "w#1", webModel = "Sonnet 5.5", webEffort = "높음"))
        assertEquals(
            listOf("switch Haiku 5.5", "switch 높음", "send 하나", "send 둘", "switch Sonnet 5.5", "switch 높음", "send 셋"),
            web.calls.filterNot { it.startsWith("load") }
        )
    }

    @Test
    fun geminiWebAppliesEffortAsThinkingLevel() = runBlocking {
        val web = FakeWeb()
        AgentGateway(web, FakeDirect()).ask(AgentRequest(gemini, "p", "g#1", webEffort = "높음"))
        assertEquals(1, web.calls.count { it == "switch 높음" })
    }

    @Test
    fun chatGptWebDoesNotApplyEffort() = runBlocking {
        val chatGpt = AiConnection(id = "o", name = "ChatGPT", kind = ConnectionKind.CHATGPT_WEB, endpointUrl = "https://chatgpt.com")
        val web = FakeWeb()
        AgentGateway(web, FakeDirect()).ask(AgentRequest(chatGpt, "p", "o#1", webEffort = "높음"))
        assertTrue(web.calls.none { it.startsWith("switch") })
    }

    @Test
    fun delegatesInFlightWebActionsToWebPort() = runBlocking {
        val web = FakeWeb()
        val gateway = AgentGateway(web, FakeDirect())
        gateway.cancelWebRequest("g#1")
        assertTrue(gateway.insertWhileAnswering("g#1", ConnectionKind.GEMINI_WEB, "추가"))
        var answered = false
        gateway.answerWebQuestion("g#1", "질문", listOf(0), "직접") { answered = it }
        var skipped = false
        gateway.skipWebQuestion("g#1") { skipped = it }
        var clicked = false
        gateway.clickWebActionButton("g#1", "허용") { clicked = it }
        assertTrue(gateway.attachWebFile("g#1", "https://gemini.google.com/app", "", "a.txt", "text/plain", "hi".toByteArray(), "content://x"))
        val diag = gateway.diagnostics()
        assertEquals("LOG", diag.getLogsText())
        var dom = ""
        diag.dumpDom("g#1") { dom = it }
        var side = ""
        diag.dumpSidebar("g#1") { side = it }
        assertTrue(answered)
        assertTrue(skipped)
        assertTrue(clicked)
        assertEquals("DOM", dom)
        assertEquals("SIDE", side)
        assertEquals(
            listOf(
                "cancel g#1",
                "insert g#1 GEMINI_WEB 추가",
                "answer g#1 질문 [0] 직접",
                "skip g#1",
                "click g#1 허용",
                "attach g#1 a.txt text/plain content://x",
                "diag logs",
                "diag dom g#1",
                "diag sidebar g#1"
            ),
            web.calls
        )
    }
}
