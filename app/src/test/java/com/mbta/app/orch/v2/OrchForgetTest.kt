package com.mbta.app.orch.v2

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.DirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 세션 삭제가 그 세션의 오케 기록만, 취소가 끝난 뒤에 지우는지 (임시 폴더에서만) */
class OrchForgetTest {
    private val base: File = java.nio.file.Files.createTempDirectory("orch-forget").toFile()
    private val orch = File(base, "orch")
    private val crash = AtomicReference<Throwable?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> crash.set(e) })
    private val sent = Collections.synchronizedList(ArrayList<AgentRequest>())
    private val cancelled = Collections.synchronizedList(ArrayList<String>())
    private val forgotten = Collections.synchronizedList(ArrayList<String>())
    /** 워커의 답을 붙잡아 둠. 취소해도 멈추지 않는 실행을 흉내 */
    private val reply = CompletableDeferred<Unit>()
    @Volatile private var cancelGate: CompletableDeferred<Unit>? = null

    private val host = object : OrchV2Host {
        override fun session(folderSessionId: String): AgentSession? = null
        override fun autoApprove(folderSessionId: String): Boolean = false
        override fun appendUser(folderSessionId: String, text: String) {}
        override fun appendAssistant(folderSessionId: String, text: String) {}
        override fun onStateChanged(folderSessionId: String) {}
        override fun answerReady(folderSessionId: String, text: String) {}
        override fun notice(folderSessionId: String, text: String) {}
        override fun saveMainWebUrl(folderSessionId: String, url: String) {}
    }
    private val web = object : WebPort {
        override suspend fun ensureLoaded(key: String, url: String) {}
        override suspend fun readQuestion(key: String): String? = null
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String = ""
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit) = AgentReply("", error = "안 씀")
        override fun currentUrl(key: String): String = ""
        override fun checkIntervalMs(key: String): Long = 1000L
    }
    private val direct = object : DirectPort {
        override suspend fun send(request: AgentRequest): AgentReply {
            sent.add(request)
            withContext(NonCancellable) { reply.await() }
            return AgentReply("""{"status":"done","summary":"늦은 보고"}""")
        }
        override suspend fun progress(sessionId: String): List<String> = emptyList()
    }
    private val engine = OrchV2Engine(
        base, host, AgentGateway(web, direct), scope,
        cancelBridge = { cancelled.add(it); cancelGate?.await() },
        forgetCli = { forgotten.add(it) },
    )
    private val conn = AiConnection(id = "a", name = "API", kind = ConnectionKind.CLAUDE_API)

    @After
    fun cleanUp() {
        reply.complete(Unit)
        cancelGate?.complete(Unit)
        scope.cancel()
        base.deleteRecursively()
    }

    private fun waitUntil(what: String, timeoutMs: Long = 15_000L, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("시간 초과: $what")
            Thread.sleep(5)
        }
    }

    private fun record(id: String): File = File(orch, id).also {
        File(it, "inbox").mkdirs()
        File(it, "chat.jsonl").writeText("\"사용자: 글\"\n")
        File(it, "inbox/t1.jsonl").writeText("\"글\"\n")
    }

    private fun startWorker(id: String) {
        engine.submit(AgentSession(id = id, title = "메인", isFolderMain = true), conn, "/new 오래 걸리는 일")
        waitUntil("워커 시작") { sent.any { it.sessionId == "orch2-$id-t1" } }
        assertTrue(File(orch, "$id/events.jsonl").isFile)
    }

    @Test
    fun removesOnlyTheFolderWithTheExactId() {
        val gone = record("s1")
        val kept = listOf("s1-extra", "s10", "s", "xs1").map { record(it) }
        engine.forget("s1")
        waitUntil("폴더 삭제") { !gone.exists() }
        for (dir in kept) assertTrue(dir.name, File(dir, "inbox/t1.jsonl").isFile && File(dir, "chat.jsonl").isFile)
        waitUntil("CLI 기록") { forgotten.toList() == listOf("s1") }
    }

    @Test
    fun blankOrOutsideIdRemovesNothing() {
        val kept = record("s1")
        val outside = File(base, "keep.txt").apply { writeText("x") }
        for (id in listOf("", " ", ".", "..", "/", "../orch", "s1/", "./s1", "s1/../s1", "s1 ", "s1/inbox")) engine.forget(id)
        Thread.sleep(300)
        assertTrue(File(kept, "chat.jsonl").isFile && File(kept, "inbox/t1.jsonl").isFile && outside.isFile)
        assertTrue(forgotten.isEmpty())
        // 같은 폴더의 정상 id 는 지워짐 (위에서 막힌 까닭이 id 임을 확인)
        engine.forget("s1")
        waitUntil("폴더 삭제") { !kept.exists() }
        assertTrue(orch.isDirectory && outside.isFile)
    }

    @Test
    fun doesNotFollowLinksOutOfTheRecordFolder() {
        val out = File(base, "outside").apply { mkdirs() }
        File(out, "keep.txt").writeText("x")
        val dir = record("s1")
        java.nio.file.Files.createSymbolicLink(File(dir, "link").toPath(), out.toPath())
        java.nio.file.Files.createSymbolicLink(File(orch, "s2").toPath(), out.toPath())
        engine.forget("s2")
        engine.forget("s1")
        waitUntil("폴더 삭제") { !dir.exists() }
        assertTrue(File(out, "keep.txt").isFile)
    }

    @Test
    fun deletesAfterCancelEndsAndLateReportDoesNotBringTheFolderBack() {
        startWorker("s1")
        val gate = CompletableDeferred<Unit>()
        cancelGate = gate
        // 화면과 같은 순서: 전체 취소 뒤에 잊기
        engine.cancelAll("s1")
        engine.forget("s1")
        waitUntil("취소 전달") { "orch2-s1-t1" in cancelled }
        Thread.sleep(100)
        assertTrue("취소가 끝나기 전에는 남아 있음", File(orch, "s1/events.jsonl").isFile)
        assertTrue(forgotten.isEmpty())
        // 지우는 중에는 화면이 물어도 기록을 다시 열지 않음
        assertNull(engine.uiBoardSnapshot("s1"))
        gate.complete(Unit)
        // 워커는 아직 답하지 않음: 정한 시간만 기다리고 지움
        waitUntil("폴더 삭제") { !File(orch, "s1").exists() }
        reply.complete(Unit)
        Thread.sleep(300)
        assertFalse("늦은 보고가 폴더를 다시 만들지 않음", File(orch, "s1").exists())
        assertNull(engine.uiBoardSnapshot("s1"))
        assertFalse(engine.isActive())
        assertNull("늦은 쓰기가 예외를 내지 않음", crash.get())
        assertEquals(1, sent.size)
    }

    @Test
    fun messageStillBeingHandedOverIsNotRunAfterForget() {
        // 넘긴 글의 코루틴이 삭제 뒤에 돌게 함
        val waiting = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val held = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { waiting.add(block) }
        }
        val heldScope = CoroutineScope(SupervisorJob() + held + CoroutineExceptionHandler { _, e -> crash.set(e) })
        val late = OrchV2Engine(base, host, AgentGateway(web, direct), heldScope)
        late.submit(AgentSession(id = "s1", title = "메인", isFolderMain = true), conn, "/new 일")
        late.forget("s1")
        waitUntil("폴더 삭제") {
            waiting.poll(20, java.util.concurrent.TimeUnit.MILLISECONDS)?.run()
            !File(orch, "s1").exists()
        }
        repeat(20) { waiting.poll(10, java.util.concurrent.TimeUnit.MILLISECONDS)?.run() }
        assertTrue(sent.isEmpty())
        assertFalse(File(orch, "s1").exists())
        assertFalse(late.isMainBusyForQueue("s1"))
        assertNull(crash.get())
        heldScope.cancel()
    }

    /** 복원된 '실행 중' 작업을 다시 붙이지 않고 지움 */
    @Test
    fun runningTaskFromBeforeRestartIsNotReattached() {
        startWorker("s1")
        val again = OrchV2Engine(base, host, AgentGateway(web, direct), scope)
        again.cancelAll("s1")
        again.forget("s1")
        waitUntil("폴더 삭제") { !File(orch, "s1").exists() }
        assertFalse(again.isActive())
        assertNull(crash.get())
    }
}
