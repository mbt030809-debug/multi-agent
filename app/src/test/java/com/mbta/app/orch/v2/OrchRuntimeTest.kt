package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.data.OrchStore
import com.mbta.app.data.TaskMeta
import com.mbta.app.model.AgentSession
import com.mbta.app.model.NotGitRepositoryException
import com.mbta.app.model.orch2.DEFAULT_TASK_BUDGET_TOKENS
import com.mbta.app.model.orch2.InboxAppended
import com.mbta.app.model.orch2.OrchEvent
import com.mbta.app.model.orch2.SlotGranted
import com.mbta.app.model.orch2.Start
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 메모리 저장소 (파일 없이 런타임 흐름만 시험) */
private class MemStore : OrchStore {
    val ev = Collections.synchronizedList(ArrayList<OrchEvent>())
    val inboxes = HashMap<String, MutableList<String>>()
    val metas = HashMap<String, TaskMeta>()
    val chat = Collections.synchronizedList(ArrayList<String>())
    var mem = ""
    @Volatile var pending: List<String> = emptyList()
    override fun pendingMain(): List<String> = pending
    override fun writePendingMain(lines: List<String>) { pending = lines }
    override fun events(): List<OrchEvent> = synchronized(ev) { ev.toList() }
    override fun appendEvent(event: OrchEvent) { synchronized(ev) { ev.add(event) } }
    override fun inbox(taskId: String): List<String> = synchronized(inboxes) { inboxes[taskId]?.toList() ?: emptyList() }
    override fun appendInbox(taskId: String, text: String) { synchronized(inboxes) { inboxes.getOrPut(taskId) { ArrayList() }.add(text) } }
    override fun meta(taskId: String): TaskMeta? = synchronized(metas) { metas[taskId] }
    override fun writeMeta(taskId: String, meta: TaskMeta) { synchronized(metas) { metas[taskId] = meta } }
    override fun memory(): String = mem
    override fun writeMemory(text: String) { mem = text }
    override fun appendChat(line: String) { chat.add(line) }
    override fun recentChat(n: Int): List<String> = synchronized(chat) { chat.takeLast(n) }
}

private class FakeHost : OrchV2Host {
    val assistant = Collections.synchronizedList(ArrayList<String>())
    val notices = Collections.synchronizedList(ArrayList<String>())
    override fun session(folderSessionId: String): AgentSession? = null
    @Volatile var shield = false
    override fun autoApprove(folderSessionId: String): Boolean = shield
    override fun appendUser(folderSessionId: String, text: String) {}
    override fun appendAssistant(folderSessionId: String, text: String) { assistant.add(text) }
    /** 상태 신호가 올 때 할 일 (화면이 대기열을 다시 보는 것을 흉내) */
    @Volatile var onState: () -> Unit = {}
    override fun onStateChanged(folderSessionId: String) { onState() }
    val works = Collections.synchronizedList(ArrayList<com.mbta.app.chat.v2.OrchRoundWork>())
    override fun appendAnswer(folderSessionId: String, text: String, work: com.mbta.app.chat.v2.OrchRoundWork) {
        works.add(work)
        appendAssistant(folderSessionId, text)
    }
    val ready = Collections.synchronizedList(ArrayList<String>())
    override fun answerReady(folderSessionId: String, text: String) { ready.add(text) }
    override fun notice(folderSessionId: String, text: String) { notices.add(text) }
    override fun saveMainWebUrl(folderSessionId: String, url: String) {}
}

private fun done(summary: String = "완료") = TurnResult("""{"status":"done","summary":"$summary"}""", null, 10L, 5L, "c1")
private fun needUser(q: String) = TurnResult("""{"status":"need_user","summary":"확인 필요","question":"$q"}""", null, 10L, 5L, "c1")
private fun broken() = TurnResult("보고 없이 끝남", null, 1L, 1L, "c1")
private fun failure() = TurnResult("", "boom", 0L, 0L, "c1")
private fun mainSay(say: String, actions: String = "") = TurnResult("""{"say":"$say","actions":[$actions]}""", null, 10L, 5L, "m1")

private class FakeWorker(private val replies: ArrayDeque<TurnResult>) : OrchWorkerPort {
    val prompts = Collections.synchronizedList(ArrayList<String>())
    val reattachFlags = Collections.synchronizedList(ArrayList<Boolean>())
    val metas = Collections.synchronizedList(ArrayList<TaskMeta>())
    val cancelled = Collections.synchronizedList(ArrayList<String>())
    /** 첫 호출만 이 시점까지 기다림 (턴 중 도착 시험) */
    @Volatile var gateFirst: CompletableDeferred<Unit>? = null
    /** 모든 호출이 기다리는 시점 (동시 실행 한도 시험) */
    @Volatile var gateAll: CompletableDeferred<Unit>? = null

    override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
        metas.add(meta)
        prompts.add(prompt)
        reattachFlags.add(reattach)
        val first = synchronized(this) { if (prompts.size == 1) gateFirst else null }
        first?.await()
        gateAll?.await()
        return synchronized(replies) { replies.removeFirstOrNull() } ?: done()
    }

    override suspend fun cancel(taskId: String) { cancelled.add(taskId) }
}

private class FakeMain(private val replies: ArrayDeque<TurnResult>) : OrchMainPort {
    val prompts = Collections.synchronizedList(ArrayList<String>())
    val newFlags = Collections.synchronizedList(ArrayList<Boolean>())
    val cancelCalls = Collections.synchronizedList(ArrayList<Long>())
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var onCancel: (suspend () -> Unit)? = null
    @Volatile var onAfterTurn: (() -> Unit)? = null

    override suspend fun turn(prompt: String, cliSessionId: String, newConversation: Boolean): TurnResult {
        newFlags.add(newConversation)
        return turn(prompt, cliSessionId)
    }

    override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
        prompts.add(prompt)
        gate?.await()
        val res = synchronized(replies) { replies.removeFirstOrNull() } ?: mainSay("")
        onAfterTurn?.invoke()
        return res
    }

    override suspend fun cancel() {
        cancelCalls.add(System.currentTimeMillis())
        onCancel?.invoke()
    }
}

private fun waitUntil(timeoutMs: Long = 5_000L, cond: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        if (System.currentTimeMillis() > end) throw AssertionError("시간 초과")
        Thread.sleep(5)
    }
}

private class Rig(
    val store: MemStore = MemStore(),
    val worker: FakeWorker = FakeWorker(ArrayDeque()),
    val main: FakeMain = FakeMain(ArrayDeque()),
    val host: FakeHost = FakeHost(),
    val mainRetryDelaysMs: LongArray = longArrayOf(1L, 1L, 1L),
    val delayWaitsMs: LongArray = longArrayOf(1L, 1L),
    val approved: ApprovedCommandRunner = DisabledApprovedCommandRunner,
    val gate: MechanicalGate? = null,
) {
    val scope = CoroutineScope(Dispatchers.Default)
    fun runtime(): OrchRuntime = OrchRuntime(
        folderId = "f1",
        store = store,
        worker = worker,
        main = main,
        router = Router(object : RouterBackend {
            override suspend fun complete(system: String, user: String): String = """{"route":"chat","conf":0.9}"""
        }),
        host = host,
        scope = scope,
        workDirOf = { "/tmp/work/$it" },
        workerRetryDelaysMs = longArrayOf(1L, 1L),
        mainRetryDelaysMs = mainRetryDelaysMs,
        delayWaitsMs = delayWaitsMs,
        approved = approved,
        mechanicalGate = gate,
    )
}

class OrchRuntimeTest {
    @Test
    fun finalAnswerCarriesTokensOfMainAndWorkers(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("모두 끝났습니다"), mainSay("다음 답")))))
        val hold = CompletableDeferred<Unit>()
        rig.worker.gateAll = hold
        val rt = rig.runtime()
        rt.start()
        assertEquals(null, rt.roundWork())
        rt.onUserMessage("/new 파일 정리")
        waitUntil { rig.worker.prompts.size == 1 }
        assertEquals(listOf("t1"), rt.runningTaskIds())
        assertEquals(0L, rt.roundWork()?.outputTokens)
        Thread.sleep(20)
        hold.complete(Unit)
        waitUntil { rig.host.ready.isNotEmpty() && !rt.isActive() }
        val work = rig.host.works.single()
        // 워커 턴 하나와 메인 호출 하나: 각각 입력 10, 출력 5
        assertEquals(20L, work.inputTokens)
        assertEquals(10L, work.outputTokens)
        assertTrue(work.elapsedMs in 20L..60_000L)
        // 답을 보여 준 뒤에는 다시 0 부터 셈
        assertEquals(null, rt.roundWork())
        rt.onUserMessage("고마워, 하나 더 알려 줘")
        waitUntil { rig.host.works.size == 2 }
        assertEquals(5L, rig.host.works[1].outputTokens)
    }

    @Test
    fun answerIsAnnouncedOnceAfterAllWorkEnds(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("워커에게 맡겼습니다"), mainSay("모두 끝났습니다")))))
        val hold = CompletableDeferred<Unit>()
        rig.worker.gateAll = hold
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 파일 정리")
        waitUntil { rig.worker.prompts.size == 1 }
        rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
        waitUntil { rig.main.prompts.size == 1 && !rt.uiBoardSnapshot().mainBusy }
        assertTrue(rig.host.assistant.isEmpty())
        assertTrue(rig.host.ready.isEmpty())
        hold.complete(Unit)
        waitUntil { rig.host.ready.isNotEmpty() && !rt.isActive() }
        assertEquals(listOf("모두 끝났습니다"), rig.host.ready.toList())
        assertEquals(listOf("모두 끝났습니다"), rig.host.assistant.toList())
        // 도중에 보관한 답은 종합할 때 메인에게 다시 준다
        assertTrue(rig.main.prompts[1].contains("[보관한 답]") && rig.main.prompts[1].contains("워커에게 맡겼습니다"))
        rig.scope.cancel()
    }

    /** 작업마다 따로 끝낼 수 있는 워커 */
    private class StepWorker(private val replies: Map<String, TurnResult> = emptyMap()) : OrchWorkerPort {
        val gates = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
            gates.getOrPut(taskId) { CompletableDeferred() }.await()
            return replies[taskId] ?: done("$taskId 결과")
        }
        fun finish(taskId: String) { gates.getOrPut(taskId) { CompletableDeferred() }.complete(Unit) }
    }

    private fun stepRuntime(rig: Rig, worker: OrchWorkerPort): OrchRuntime = OrchRuntime(
        folderId = "f1", store = rig.store, worker = worker, main = rig.main,
        router = Router(object : RouterBackend {
            override suspend fun complete(system: String, user: String): String = """{"route":"chat","conf":0.9}"""
        }),
        host = rig.host, scope = rig.scope, workDirOf = { "/tmp/work/$it" }, workerRetryDelaysMs = longArrayOf(1L, 1L),
    )

    @Test
    fun answerWaitsUntilWorkersOfEveryCommandFinish(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("명령별 정리")))))
        val worker = StepWorker()
        val rt = stepRuntime(rig, worker)
        rt.start()
        rt.onUserMessage("/new 첫 명령")
        rt.onUserMessage("/new 둘째 명령")
        waitUntil { worker.gates.size == 2 }
        worker.finish("t1")
        waitUntil { rig.store.pending.any { it.startsWith("[워커 보고] t1 완료") } && rt.uiBoardSnapshot().roundDone == 1 }
        Thread.sleep(100)
        // 하나만 끝났을 때는 메인을 부르지도, 답하지도 않음
        assertEquals(2, rt.uiBoardSnapshot().roundTotal)
        assertTrue(rig.main.prompts.isEmpty())
        assertTrue(rig.host.assistant.isEmpty())
        worker.finish("t2")
        waitUntil { rig.host.assistant.isNotEmpty() && !rt.isActive() }
        assertEquals(listOf("명령별 정리"), rig.host.assistant.toList())
        assertEquals(1, rig.main.prompts.size)
        val p = rig.main.prompts[0]
        for (want in listOf("[명령 장부]", "#1 /new 첫 명령", "#2 /new 둘째 명령", "t1 결과", "t2 결과")) assertTrue(want, p.contains(want))
        assertEquals(0, rt.uiBoardSnapshot().roundTotal)
        rig.scope.cancel()
    }

    @Test
    fun workerQuestionIsShownWhileOtherWorkerRuns(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("어느 파일인가요?"), mainSay("t2 는 끝났고 t1 은 답을 기다립니다")))))
        val worker = StepWorker(mapOf("t1" to needUser("어느 파일?")))
        val rt = stepRuntime(rig, worker)
        rt.start()
        rt.onUserMessage("/new 첫 명령")
        rt.onUserMessage("/new 둘째 명령")
        waitUntil { worker.gates.size == 2 }
        worker.finish("t1")
        waitUntil { rig.host.ready.isNotEmpty() }
        assertEquals(listOf("어느 파일인가요?"), rig.host.assistant.toList())
        // 답을 기다리는 작업만 남으면 끝난 결과를 보여 줌
        worker.finish("t2")
        waitUntil { rig.host.assistant.size == 2 }
        // 답을 기다리는 명령은 장부에 남음
        waitUntil { rt.uiBoardSnapshot().roundTotal == 1 }
        rig.scope.cancel()
    }

    @Test
    fun mainCanAskWhileWorkersRun(): Unit = runBlocking {
        val ask = TurnResult("""{"say":"둘 중 무엇인가요?","ask":true,"actions":[]}""", null, 1L, 1L, "m1")
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(ask))))
        val rt = stepRuntime(rig, StepWorker())
        rt.start()
        rt.onUserMessage("/new 긴 작업")
        rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
        waitUntil { rig.host.ready.toList() == listOf("둘 중 무엇인가요?") }
        rig.scope.cancel()
    }

    @Test
    fun heldAnswerAndLedgerSurviveRestart(): Unit = runBlocking {
        val first = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("보관할 답")))))
        val rt = stepRuntime(first, StepWorker())
        rt.start()
        rt.onUserMessage("/new 긴 작업")
        rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
        waitUntil { first.store.meta(MAIN_META_KEY)?.heldAnswers == listOf("보관할 답") && first.store.pending.isEmpty() }
        assertTrue(first.host.notices.any { it.startsWith("접수: 진행 중인 작업") })
        first.scope.cancel()
        val again = Rig(store = first.store, main = FakeMain(ArrayDeque(listOf(mainSay("모두 정리")))))
        val rt2 = again.runtime()
        rt2.start()
        waitUntil { again.host.assistant.toList() == listOf("모두 정리") && !rt2.isActive() }
        val p = again.main.prompts[0]
        assertTrue(p.contains("보관할 답") && p.contains("#1 /new 긴 작업") && p.contains("#2 어떻게"))
        // 번호가 1 부터 다시 시작하지 않음
        rt2.onUserMessage("어떻게 되는지 또 알려 줘")
        waitUntil { again.main.prompts.any { it.contains("[사용자] #3: ") } }
        again.scope.cancel()
    }

    @Test
    fun heldAnswerIsShownWhenRemainingTaskIsCancelledAndDroppedByCancelAll(): Unit = runBlocking {
        for (all in listOf(false, true)) {
            val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("보관한 답")))))
            val rt = stepRuntime(rig, StepWorker())
            rt.start()
            rt.onUserMessage("/new 긴 작업")
            rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
            waitUntil { rig.store.meta(MAIN_META_KEY)?.heldAnswers?.size == 1 && !rt.uiBoardSnapshot().mainBusy }
            if (all) rt.userCancelAll() else rt.userCancelTask("t1")
            waitUntil { !rt.isActive() }
            Thread.sleep(50)
            assertEquals(if (all) emptyList() else listOf("보관한 답"), rig.host.assistant.toList())
            rig.scope.cancel()
        }
    }

    @Test
    fun onlyResultReportsAreHeldWhileOthersRun() {
        for (l in listOf("[워커 보고] t1 완료: 끝", "[작업 실패] t1: 한도", "[워커 보고] t1 승인 필요(단계 push) (자동 승인: 앱이 실행 중): x")) assertTrue(l, isHoldableReport(l))
        for (l in listOf("[사용자] #1: [작업 실패] 가 뭐야", "[워커 보고] t1 질문: 무엇?", "[워커 보고] t1 승인 필요(단계 push): x", "[워커 보고] t1 완료: x / [CHANGE_REQUEST c]: y")) assertFalse(l, isHoldableReport(l))
    }

    @Test
    fun unannouncedAnswerSurvivesRestartAndIsSentOnce(): Unit = runBlocking {
        val store = MemStore()
        store.writeMeta(MAIN_META_KEY, TaskMeta(pendingAnswer = "끝났습니다"))
        val first = Rig(store = store)
        first.runtime().start()
        assertEquals(listOf("끝났습니다"), first.host.ready.toList())
        val second = Rig(store = store)
        second.runtime().start()
        assertTrue(second.host.ready.isEmpty())
    }

    @Test
    fun newMessageStartsWorkerWithoutCallingMain(): Unit = runBlocking {
        val rig = Rig(worker = FakeWorker(ArrayDeque()))
        // 워커가 끝나면 메인이 보고를 받으므로, 끝나기 전에 '메인 호출 없이 시작됐는지'를 확인
        val hold = CompletableDeferred<Unit>()
        rig.worker.gateAll = hold
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 파일 정리")
        waitUntil { rig.worker.prompts.size == 1 }
        assertTrue(rig.worker.prompts[0].contains("파일 정리"))
        assertEquals(0, rig.main.prompts.size)
        assertTrue(rig.host.notices.any { it.contains("접수: 작업 1개 시작 (t1)") })
        hold.complete(Unit)
    }

    @Test
    fun busyMainDoesNotBlockNewTask(): Unit = runBlocking {
        val rig = Rig()
        rig.main.gate = CompletableDeferred()
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문") // 규칙으로 못 정함 → 메인 (메인은 기다림)
        waitUntil { rig.main.prompts.size == 1 }
        rt.onUserMessage("/new 새 작업")
        waitUntil { rig.worker.prompts.size == 1 }
        rig.main.gate?.complete(Unit)
    }

    @Test
    fun needUserThenFollowResumesSameSession(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(needUser("어느 파일?"), done())))
        val main = FakeMain(ArrayDeque(listOf(mainSay("어느 파일인가요?"))))
        val rig = Rig(worker = worker, main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 정리")
        waitUntil { rig.host.assistant.contains("어느 파일인가요?") }
        assertTrue(rt.dumpNow().any { it.startsWith("t1 waiting_user") })
        rt.onUserMessage("/t1 a.txt")
        waitUntil { worker.prompts.size == 2 }
        assertTrue(worker.prompts[1].contains("a.txt"))
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
    }

    @Test
    fun messageArrivingDuringTurnMakesTaskQueuedNotDone(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(done("첫 번째"), done("두 번째"))))
        worker.gateFirst = CompletableDeferred()
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 작업")
        waitUntil { worker.prompts.size == 1 }
        rt.onUserMessage("/t1 추가 요청") // 턴 도중 도착
        worker.gateFirst?.complete(Unit)
        waitUntil { worker.prompts.size == 2 }
        assertTrue(worker.prompts[1].contains("추가 요청"))
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
    }

    @Test
    fun brokenReportTwiceGoesToRetryingThenRecovers(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(broken(), broken(), done())))
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 보고 시험")
        waitUntil { worker.prompts.size >= 3 }
        assertTrue(worker.prompts[1].contains("보고 형식이 맞지 않았다"))
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") && it.contains("attempts=1") } }
    }

    @Test
    fun thirdProcessFailureMarksFailedAndNotifiesMain(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(failure(), failure(), failure())))
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 실패 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 failed") } }
        assertEquals(3, worker.prompts.size)
        waitUntil { rig.main.prompts.any { it.contains("[작업 실패] t1") } }
    }

    @Test
    fun budgetOverrunFailsTask(): Unit = runBlocking {
        val huge = TurnResult("""{"status":"done","summary":"많이 씀"}""", null, DEFAULT_TASK_BUDGET_TOKENS + 1_000_000L, 0L, "c1")
        val rig = Rig(worker = FakeWorker(ArrayDeque(listOf(huge))))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 예산 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 failed") } }
        // 마지막 턴의 사용량으로 실패해도 메인이 알게 됨 (예전에는 보고가 거부돼 메인에 아무것도 가지 않음)
        waitUntil { rig.main.prompts.any { it.contains("[작업 실패] t1: 예산 상한에 닿음") } }
        // 그 턴의 보고는 버리지 않음
        waitUntil { rig.main.prompts.any { it.contains("[워커 보고] t1") && it.contains("많이 씀") } }
    }

    @Test
    fun followUpAfterBudgetOverrunGetsFreshBudgetAndSucceeds(): Unit = runBlocking {
        val huge = TurnResult("""{"status":"done","summary":"1차 예산 초과"}""", null, DEFAULT_TASK_BUDGET_TOKENS + 1_000_000L, 0L, "c1")
        val okTurn = TurnResult("""{"status":"done","summary":"후속 작업 완료"}""", null, 500L, 200L, "c1")
        val rig = Rig(
            main = FakeMain(ArrayDeque(listOf(
                mainSay("알림"),
                mainSay("이어서 해볼게요", """{"action":"send_to_task","task_id":"t1","text":"마저 끝내줘"}"""),
                mainSay("완료"),
            ))),
            worker = FakeWorker(ArrayDeque(listOf(huge, okTurn)))
        )
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 예산 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 failed") } }
        waitUntil { rig.main.prompts.any { it.contains("[작업 실패] t1: 예산 상한에 닿음") } }
        rt.onUserMessage("마저 끝내줘")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
        waitUntil { rig.main.prompts.any { it.contains("후속 작업 완료") } }
    }

    @Test
    fun budgetOverrunOnFormatRetryKeepsReport(): Unit = runBlocking {
        val huge = TurnResult("""{"status":"done","summary":"다시 쓴 보고","outputs":["out/a.md"]}""", null, DEFAULT_TASK_BUDGET_TOKENS + 1_000_000L, 0L, "c1")
        val rig = Rig(worker = FakeWorker(ArrayDeque(listOf(broken(), huge))))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 예산 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 failed") } }
        waitUntil { rig.main.prompts.any { it.contains("다시 쓴 보고") && it.contains("out/a.md") } }
    }

    @Test
    fun doneReportIsAcceptedOutsideGitRepository(): Unit = runBlocking {
        val gate = MechanicalGate(diffPort = { _, _ -> Result.failure(NotGitRepositoryException()) })
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("맡겼어요", """{"action":"start_task","title":"정리","src_msg_ids":[1],"scope":["src/*"]}"""),
        )))
        val rig = Rig(main = main, gate = gate)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
    }

    @Test
    fun linesOfFailedTurnAreSentAgainOnRetry(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(needUser("어느 파일?"), failure(), done())))
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 정리")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 waiting_user") } }
        rt.onUserMessage("/t1 a.txt")
        waitUntil { worker.prompts.size == 3 }
        assertTrue(worker.prompts[2].startsWith("[새 메시지]"))
        assertTrue(worker.prompts[2].contains("a.txt"))
        assertEquals("c1", worker.metas[2].cliSessionId)
    }

    @Test
    fun rotatedMainStartsNewConversationOnNextCall(): Unit = runBlocking {
        val big = TurnResult("""{"say":"하나","actions":[]}""", null, 10_000_000L, 5L, "m1")
        val main = FakeMain(ArrayDeque(listOf(big, mainSay("둘"), mainSay("셋"))))
        val rig = Rig(main = main)
        val rt = rig.runtime()
        rt.start()
        for ((i, say) in listOf("하나", "둘", "셋").withIndex()) {
            rt.onUserMessage("그냥 질문 $i")
            waitUntil { say in rig.host.assistant && !rt.isActive() }
        }
        assertEquals(listOf(false, false, true), main.newFlags.toList())
        assertTrue(main.prompts[2].contains("[메모리]"))
    }

    @Test
    fun firstRunRecordsExistingChangesSoGateIgnoresThem(): Unit = runBlocking {
        val port = object : DiffNamesPort {
            override suspend fun changedFiles(cwd: String, baseRef: String) = Result.success(listOf("docs/old.md"))
            override suspend fun fileHashes(cwd: String, files: Collection<String>) = files.associateWith { "h1" }
            override suspend fun snapshot(cwd: String) = mapOf("docs/old.md" to "h1")
        }
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("맡겼어요", """{"action":"start_task","title":"정리","src_msg_ids":[1],"scope":["src/*"]}"""),
        )))
        val rig = Rig(main = main, gate = MechanicalGate(diffPort = port))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
        assertEquals(mapOf("docs/old.md" to "h1"), rig.store.meta("t1")?.baseline)
    }

    @Test
    fun workerSessionNameDiffersBetweenFolders() {
        assertFalse(workerSessionId("f1", "t1") == workerSessionId("f2", "t1"))
    }

    @Test
    fun restartRecoversStateFromEvents(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(needUser("질문"))))
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 복구 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 waiting_user") } }
        val eventsBefore = rig.store.events().size
        // 앱을 껐다 켠 것처럼 같은 저장소로 새 런타임
        val again = Rig(store = rig.store, worker = FakeWorker(ArrayDeque())).runtime()
        again.start()
        assertTrue(again.dumpNow().any { it.startsWith("t1 waiting_user") })
        assertEquals(0, FakeWorker(ArrayDeque()).prompts.size)
        assertEquals(eventsBefore, rig.store.events().size)
    }

    @Test
    fun mainLineNotAnsweredBeforeRestartIsSentAgainAndThenCleared(): Unit = runBlocking {
        // 메인이 답하기 전에 앱이 꺼진 상황: 답이 오지 않는 메인에 글을 보낸다
        val first = Rig()
        first.main.gate = CompletableDeferred()
        val rt = first.runtime()
        rt.start()
        rt.onUserMessage("그냥 안부 인사")
        waitUntil { first.main.prompts.size == 1 }
        assertTrue(first.store.pending.any { it.contains("그냥 안부 인사") })
        // 같은 저장소로 새 런타임 (앱 재시작)
        val main2 = FakeMain(ArrayDeque(listOf(mainSay("안녕하세요"))))
        val again = Rig(store = first.store, main = main2, host = first.host).runtime()
        again.start()
        waitUntil { main2.prompts.size == 1 }
        assertTrue(main2.prompts[0].contains("그냥 안부 인사"))
        waitUntil { first.host.assistant.contains("안녕하세요") }
        waitUntil { first.store.pending.isEmpty() }
    }

    @Test
    fun mainLineIsKeptWhenFormatRetryHasTransportError(): Unit = runBlocking {
        val main = FakeMain(ArrayDeque(listOf(
            TurnResult("깨진 답", null, 1L, 1L, "m1"),
            TurnResult("", "timeout", 0L, 0L, "m1"),
            mainSay("다시 받았습니다"),
        )))
        val rig = Rig(main = main, delayWaitsMs = longArrayOf(200L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 안부 인사")
        waitUntil { main.prompts.size == 2 }
        waitUntil { rig.store.pending.any { it.contains("그냥 안부 인사") } }
        waitUntil { "다시 받았습니다" in rig.host.assistant }
        assertTrue(main.prompts[2].contains("그냥 안부 인사"))
        rig.scope.cancel()
    }

    @Test
    fun workerFormatRetryTransportErrorIsNotCountedAsFailure(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(broken(), TurnResult("", "timeout", 0L, 0L, "c1"), done())))
        val rig = Rig(worker = worker, delayWaitsMs = longArrayOf(200L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 형식 재요청")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
        assertEquals(listOf(false, false, true), worker.reattachFlags.toList())
        assertEquals(0, rt.boardSnapshot().tasks.getValue("t1").attempts)
        rig.scope.cancel()
    }

    @Test
    fun approvalLostByRestartIsReportedAndNotRunAgain(): Unit = runBlocking {
        val ran = Collections.synchronizedList(ArrayList<String>())
        val hang = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran.add(step)
                return CompletableDeferred<String>().await()
            }
        }
        val needApproval = TurnResult("""{"status":"need_approval","summary":"배포 전","step":"deploy"}""", null, 1L, 1L, "c1")
        val first = Rig(
            worker = FakeWorker(ArrayDeque(listOf(needApproval))),
            main = FakeMain(ArrayDeque(listOf(mainSay("승인 필요"), mainSay("진행", """{"action":"approve","task_id":"t1","step_id":"deploy"}""")))),
            approved = hang,
        )
        val rt = first.runtime()
        rt.start()
        rt.onUserMessage("/new 배포 시험")
        waitUntil { first.main.prompts.any { it.contains("[워커 보고] t1 승인 필요") } }
        rt.onUserMessage("승인해 줘")
        waitUntil { ran.size == 1 }
        first.scope.cancel()
        // 같은 저장소로 새 런타임 (앱 재시작)
        val again = Rig(store = first.store, approved = hang)
        again.runtime().start()
        waitUntil { again.worker.prompts.size == 1 }
        assertTrue(again.worker.prompts[0].contains("결과 확인 불가"))
        assertTrue(again.host.notices.any { it.contains("결과 확인 불가") })
        assertEquals(listOf("deploy"), ran.toList())
        again.scope.cancel()
    }

    @Test
    fun missingMainConnectionIsNotDelayAndIsNoticedOnce(): Unit = runBlocking {
        assertFalse(isTransientDelayError("메인 연결이 없음"))
        assertTrue(isTransientDelayError("Remote Control 서버에 연결할 수 없습니다"))
        val missing = TurnResult("", "메인 연결이 없음", 0L, 0L, "")
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(missing, missing, mainSay("연결됨")))))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 안부 인사")
        waitUntil { "연결됨" in rig.host.assistant }
        assertEquals(1, rig.host.notices.count { it.contains("메인 설정 오류") })
        rig.scope.cancel()
    }

    @Test
    fun cancelAllDuringRetryWaitStopsRetry(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(failure()))), mainRetryDelaysMs = longArrayOf(200L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 안부 인사")
        waitUntil { rig.main.prompts.size == 1 && !rt.uiBoardSnapshot().mainBusy && rt.isActive() }
        rt.userCancelAll()
        waitUntil { !rt.isActive() }
        Thread.sleep(400)
        assertEquals(1, rig.main.prompts.size)
        assertTrue(rig.store.pending.isEmpty())
        rig.scope.cancel()
    }

    @Test
    fun runningTaskIsReattachedAfterRestart(): Unit = runBlocking {
        val store = MemStore()
        store.appendInbox("t1", "작업 글")
        store.appendEvent(Start(1L, "t1", "제목"))
        store.appendEvent(InboxAppended(2L, "t1"))
        store.appendEvent(SlotGranted(3L, "t1"))
        val worker = FakeWorker(ArrayDeque(listOf(done())))
        val rig = Rig(store = store, worker = worker)
        val rt = rig.runtime()
        rt.start()
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
        assertEquals(listOf(true), worker.reattachFlags.toList())
    }

    @Test
    fun concurrentWorkersAreCappedAtThree(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque())
        worker.gateAll = CompletableDeferred()
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        repeat(4) { rt.onUserMessage("/new 작업 $it") }
        waitUntil { worker.prompts.size == 3 }
        Thread.sleep(50)
        assertEquals(3, worker.prompts.size)
        assertTrue(rt.dumpNow().any { it.startsWith("t4 queued") })
        worker.gateAll?.complete(Unit)
        waitUntil { worker.prompts.size == 4 }
    }

    @Test
    fun rejectedMainActionRetriesOnceWithoutShowingSay(): Unit = runBlocking {
        // start_task 에 근거 메시지(src_msg_ids)가 없어 거부 → 거부 알림으로 한 번 더 부름
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("시작할게요", """{"action":"start_task","title":"x","src_msg_ids":[]}"""),
            mainSay("다시 말씀드릴게요"),
        )))
        val rig = Rig(main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문")
        waitUntil { main.prompts.size == 2 }
        assertTrue(main.prompts[1].contains("[액션 거부]"))
        waitUntil { rig.host.assistant.contains("다시 말씀드릴게요") }
        assertFalse(rig.host.assistant.contains("시작할게요"))
    }

    @Test
    fun mainStartTaskCarriesOriginalMessageToWorker(): Unit = runBlocking {
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("맡겼어요", """{"action":"start_task","title":"정리","note":"줄여 줘","src_msg_ids":[1]}"""),
        )))
        val rig = Rig(main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문 원문")
        waitUntil { rig.worker.prompts.size == 1 }
        assertTrue(rig.worker.prompts[0].contains("그냥 질문 원문"))
        assertTrue(rig.worker.prompts[0].contains("줄여 줘"))
    }

    @Test
    fun approvalIsRecordedButNotExecutedWhileDisabled(): Unit = runBlocking {
        val worker = FakeWorker(ArrayDeque(listOf(
            TurnResult("""{"status":"need_approval","summary":"배포 필요","step":"deploy"}""", null, 1L, 1L, "c1"),
            done("배포 뒤 마침"),
        )))
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("", ""),
            mainSay("승인할게요", """{"action":"approve","task_id":"t1","step_id":"deploy"}"""),
        )))
        val rig = Rig(worker = worker, main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 배포 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 waiting_approval") } }
        waitUntil { rig.main.prompts.any { it.contains("[워커 보고] t1 승인 필요") } }
        rt.onUserMessage("승인해 줘") // 승인 단어 → 메인이 판단 (approve 액션)
        // 승인 메인 답 (승인 알림 제외) — 자동 실행은 꺼져 있어 안내만
        waitUntil { rig.host.notices.any { it.contains("자동 실행이 꺼져 있어") } }
        waitUntil { worker.prompts.size == 2 }
        assertTrue(worker.prompts[1].contains("직접 실행"))
    }

    @Test
    fun approvedStepIsRunByRunnerAndWorkerResumesWithItsResult(): Unit = runBlocking {
        val ran = mutableListOf<String>()
        val runner = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran += "$taskId:$step"
                return "승인됨($taskId $step): 실행 완료 — 푸시함"
            }
        }
        val worker = FakeWorker(ArrayDeque(listOf(
            TurnResult("""{"status":"need_approval","summary":"푸시 필요","step":"git push"}""", null, 1L, 1L, "c1"),
            done("푸시 뒤 마침"),
        )))
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("", ""),
            mainSay("승인할게요", """{"action":"approve","task_id":"t1","step_id":"git push"}"""),
        )))
        val rig = Rig(worker = worker, main = main, approved = runner)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 푸시 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 waiting_approval") } }
        waitUntil { rig.main.prompts.any { it.contains("[워커 보고] t1 승인 필요") } }
        rt.onUserMessage("승인해 줘")
        waitUntil { worker.prompts.size == 2 }
        assertEquals(listOf("t1:git push"), ran)
        // 워커는 실행이 끝난 뒤에야 다시 뜨고, 그 결과를 inbox 로 받는다
        assertTrue(worker.prompts[1].contains("푸시함"))
        assertTrue(rig.host.notices.any { it.contains("실행 완료") })
    }

    @Test
    fun approveWithoutUserMessageInBatchIsRejectedAndNotExecuted(): Unit = runBlocking {
        val ran = mutableListOf<String>()
        val runner = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran += "$taskId:$step"
                return "실행함"
            }
        }
        val worker = FakeWorker(ArrayDeque(listOf(
            TurnResult("""{"status":"need_approval","summary":"푸시 필요","step":"git push"}""", null, 1L, 1L, "c1"),
        )))
        // 워커 보고만 있는 묶음에서 메인이 스스로 승인하려 함 → 거부, 거부 알림으로 한 번 더 부른 뒤에도 실행 없음
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("승인합니다", """{"action":"approve","task_id":"t1","step_id":"git push"}"""),
            mainSay("", ""),
        )))
        val rig = Rig(worker = worker, main = main, approved = runner)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 푸시 시험")
        waitUntil { rig.main.prompts.size >= 2 }
        assertTrue(rig.main.prompts[1].contains("승인할 수 없음"))
        Thread.sleep(100)
        assertTrue(ran.isEmpty())
        assertTrue(rt.dumpNow().any { it.startsWith("t1 waiting_approval") })
    }

    @Test
    fun redShieldRunsApprovalStepWithoutUserMessage(): Unit = runBlocking {
        val ran = Collections.synchronizedList(ArrayList<String>())
        val runner = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String = "쓰지 않음"
            override suspend fun runWithNote(taskId: String, step: String, note: String): String {
                ran.add("$taskId:$step:$note")
                return "승인됨($taskId $step): 실행 완료 — 푸시함"
            }
        }
        val worker = FakeWorker(ArrayDeque(listOf(
            TurnResult("""{"status":"need_approval","summary":"푸시 필요","step":"git push"}""", null, 1L, 1L, "c1"),
            done("푸시 뒤 마침"),
        )))
        val rig = Rig(worker = worker, approved = runner)
        rig.host.shield = true
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 푸시 시험")
        waitUntil { worker.prompts.size == 2 }
        assertEquals(listOf("t1:git push:푸시 필요"), ran.toList())
        assertTrue(worker.prompts[1].contains("푸시함"))
        assertTrue(rig.host.notices.any { it.startsWith("자동 승인(t1 git push)") })
        waitUntil { rig.main.prompts.any { it.contains("승인을 묻지 말고") } }
    }

    @Test
    fun turningShieldOnApprovesStepThatWasAlreadyWaiting(): Unit = runBlocking {
        val ran = Collections.synchronizedList(ArrayList<String>())
        val runner = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran.add("$taskId:$step")
                return "승인됨($taskId $step): 실행 완료"
            }
        }
        val worker = FakeWorker(ArrayDeque(listOf(
            TurnResult("""{"status":"need_approval","summary":"푸시 필요","step":"git push"}""", null, 1L, 1L, "c1"),
            done("마침"),
        )))
        val rig = Rig(worker = worker, approved = runner)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 푸시 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 waiting_approval") } }
        rt.autoApprovePending() // 방패가 꺼져 있으면 아무것도 안 함
        assertTrue(ran.isEmpty())
        rig.host.shield = true
        rt.autoApprovePending()
        waitUntil { worker.prompts.size == 2 }
        assertEquals(listOf("t1:git push"), ran.toList())
    }

    @Test
    fun delayedMainCallResumesByItselfWithoutAppResume(): Unit = runBlocking {
        // 응답 지연(시간 초과)이면 앱을 다시 열지 않아도 타이머로 이어서 다시 시도한다
        val timeout = TurnResult("", "timeout", 0L, 0L, "m1")
        val main = FakeMain(ArrayDeque(listOf(timeout, mainSay("이어서 답함"))))
        val rig = Rig(main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("안부 인사")
        waitUntil { rig.host.assistant.contains("이어서 답함") }
        assertEquals(2, main.prompts.size)
        assertTrue(rig.store.pending.isEmpty())
    }

    @Test
    fun isActiveIsTrueWhileMainCallIsPendingAndFalseWhenIdle(): Unit = runBlocking {
        val rig = Rig()
        rig.main.gate = CompletableDeferred()
        val rt = rig.runtime()
        rt.start()
        assertFalse(rt.isActive())
        rt.onUserMessage("안부 인사")
        waitUntil { rig.main.prompts.size == 1 }
        assertTrue(rt.isActive())
        rig.main.gate!!.complete(Unit)
        waitUntil { !rt.isActive() }
    }

    @Test
    fun 사용자의_선택을_기다리는_워커만_남으면_진행_중으로_세지_않는다(): Unit = runBlocking {
        val rig = Rig()
        val worker = StepWorker()
        val rt = stepRuntime(rig, worker)
        assertFalse(rt.isProgressing(emptySet()))
        rt.start()
        rt.onUserMessage("/new 첫째")
        rt.onUserMessage("/new 둘째")
        waitUntil { worker.gates.size == 2 }
        val t1 = workerSessionId("f1", "t1")
        val t2 = workerSessionId("f1", "t2")
        assertTrue(rt.isProgressing(emptySet()))
        assertTrue(rt.isProgressing(setOf(t1)))
        // 작업 중(서비스 유지)이지만 진행되는 일은 없음(wakelock 을 늘리지 않음)
        assertFalse(rt.isProgressing(setOf(t1, t2)))
        assertTrue(rt.isActive())
        // 끝난 워커의 보고는 기다리는 워커 때문에 모아 두므로 진행으로 세지 않음
        worker.finish("t2")
        waitUntil { !rt.isProgressing(setOf(t1)) }
        assertTrue(rt.isActive())
        worker.finish("t1")
        waitUntil { !rt.isActive() }
        assertFalse(rt.isProgressing(emptySet()))
        rig.scope.cancel()
    }

    @Test
    fun memoryWriteAppendsToMemoryFile(): Unit = runBlocking {
        val main = FakeMain(ArrayDeque(listOf(
            mainSay("기억할게요", """{"action":"memory_write","op":"append","text":"규칙 A"}"""),
        )))
        val rig = Rig(main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("규칙을 기억해")
        waitUntil { rig.store.mem.contains("규칙 A") }
    }

    @Test
    fun failedMainCallWaitsForBackoffInsteadOfCallingAgainAtOnce(): Unit = runBlocking {
        // 26: 메인 호출이 실패하면 늦춘 재시도까지 다시 부르지 않음 (예전에는 곧바로 다시 불러 실패를 되풀이)
        val main = FakeMain(ArrayDeque(listOf(failure())))
        val rig = Rig(main = main, mainRetryDelaysMs = longArrayOf(60_000L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문")
        waitUntil { main.prompts.size == 1 }
        rt.onUserMessage("또 다른 질문") // 기다리는 동안 들어온 글도 메인을 곧바로 부르지 않음
        Thread.sleep(300)
        assertEquals(1, main.prompts.size)
        rig.scope.cancel()
    }

    @Test
    fun failedMainCallIsRetriedWithTheSameBatchAfterBackoff(): Unit = runBlocking {
        val main = FakeMain(ArrayDeque(listOf(failure(), mainSay("답했어요"))))
        val rig = Rig(main = main, mainRetryDelaysMs = longArrayOf(200L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("그냥 질문")
        waitUntil { main.prompts.size == 2 }
        assertTrue(main.prompts[1].contains("그냥 질문"))
        waitUntil { rig.host.assistant.contains("답했어요") }
        rig.scope.cancel()
    }

    @Test
    fun formatRetryTurnGetsFreshRequestId(): Unit = runBlocking {
        // 27: 보고 형식 재요청은 새 턴이므로 새 요청 id (같은 id 면 브리지가 첫 답을 다시 돌려줌). 저장된 메타도 새 id
        val worker = FakeWorker(ArrayDeque(listOf(broken(), done())))
        val rig = Rig(worker = worker)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 형식 시험")
        waitUntil { rt.dumpNow().any { it.startsWith("t1 done") } }
        assertEquals(2, worker.metas.size)
        assertTrue(worker.metas[0].requestId.isNotBlank())
        assertTrue(worker.metas[0].requestId != worker.metas[1].requestId)
        assertEquals(worker.metas[1].requestId, rig.store.meta("t1")?.requestId)
    }

    @Test
    fun cancellingRunningTaskStopsItsBridgeRun(): Unit = runBlocking {
        // 30: 메인이 실행 중인 작업을 취소하면 그 작업의 브리지 실행도 멈춤
        val worker = FakeWorker(ArrayDeque())
        worker.gateAll = CompletableDeferred()
        val main = FakeMain(ArrayDeque(listOf(mainSay("취소할게요", """{"action":"cancel_task","task_id":"t1"}"""))))
        val rig = Rig(worker = worker, main = main)
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 긴 작업")
        waitUntil { worker.prompts.size == 1 }
        rt.onUserMessage("그냥 질문")
        waitUntil { worker.cancelled.contains("t1") }
        assertEquals("orch2-f1-t1", workerSessionId("f1", "t1"))
        worker.gateAll?.complete(Unit)
    }

    @Test
    fun cancelAllDropsLateMainErrorAndAllowsFreshQuestion(): Unit = runBlocking {
        // userCancelAll 이 브리지 취소를 먼저 보낼 때 turn() 이 취소 오류로 돌아와도 재시도 큐에 되돌리지 않고, 이후 새 질문도 정상 처리
        val gate = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val main = FakeMain(ArrayDeque(listOf(
            TurnResult("", "⛔ 작업이 취소되었습니다.", 0L, 0L, "m1"),
            mainSay("새 질문 답"),
        )))
        main.gate = gate
        main.onAfterTurn = { returned.complete(Unit) }
        main.onCancel = {
            gate.complete(Unit)
            returned.await()
        }
        val rig = Rig(main = main, mainRetryDelaysMs = longArrayOf(50L))
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("취소될 오케 질문")
        waitUntil { main.prompts.size == 1 && rt.uiBoardSnapshot().mainBusy }
        rt.userCancelAll()
        waitUntil { main.cancelCalls.size == 1 && returned.isCompleted && !rt.isActive() }
        Thread.sleep(120)
        assertEquals(1, main.prompts.size)
        assertTrue(rig.store.pending.isEmpty())

        main.gate = null
        main.onAfterTurn = null
        rt.onUserMessage("다음 질문")
        waitUntil { "새 질문 답" in rig.host.assistant }
        assertEquals(2, main.prompts.size)
        rig.scope.cancel()
    }

    @Test
    fun lostApprovalCanBeReapprovedAfterWorkerConfirmsAndReasks(): Unit = runBlocking {
        // 승인 실행 중 앱이 꺼져도 재시작 직후 자동 재실행하지 않되, 워커가 미실행 확인 후 다시 need_approval 하면 사용자가 재승인할 수 있음
        val ran = Collections.synchronizedList(ArrayList<String>())
        val hang = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran.add(step)
                return CompletableDeferred<String>().await()
            }
        }
        val needApproval = TurnResult("""{"status":"need_approval","summary":"커밋 필요","step":"git commit"}""", null, 1L, 1L, "c1")
        val first = Rig(
            worker = FakeWorker(ArrayDeque(listOf(needApproval))),
            main = FakeMain(ArrayDeque(listOf(
                mainSay("승인 필요"),
                mainSay("승인함", """{"action":"approve","task_id":"t1","step_id":"git commit"}"""),
            ))),
            approved = hang,
        )
        val rt1 = first.runtime()
        rt1.start()
        rt1.onUserMessage("/new 커밋 시험")
        waitUntil { first.main.prompts.any { it.contains("[워커 보고] t1 승인 필요") } }
        rt1.onUserMessage("커밋 승인해")
        waitUntil { ran.size == 1 }
        first.scope.cancel()

        // 앱 재시작: 자동 재실행 없이 워커가 미실행 확인 → need_approval 재요청 → 사용자가 다시 승인
        val okRunner = object : ApprovedCommandRunner {
            override suspend fun run(taskId: String, step: String): String {
                ran.add("retry:$step")
                return "승인됨($taskId $step): 실행 완료 — committed"
            }
        }
        val again = Rig(
            store = first.store,
            worker = FakeWorker(ArrayDeque(listOf(needApproval, done("커밋 완료")))),
            main = FakeMain(ArrayDeque(listOf(
                mainSay("다시 승인할까요?"),
                mainSay("다시 승인함", """{"action":"approve","task_id":"t1","step_id":"git commit"}"""),
                mainSay("커밋 끝났습니다"),
            ))),
            approved = okRunner,
        )
        val rt2 = again.runtime()
        rt2.start()
        waitUntil { "다시 승인할까요?" in again.host.assistant }
        assertEquals(listOf("git commit"), ran.toList())
        rt2.onUserMessage("커밋 다시 승인해")
        waitUntil { "커밋 끝났습니다" in again.host.assistant }
        assertEquals(listOf("git commit", "retry:git commit"), ran.toList())
        assertTrue(rt2.dumpNow().any { it.startsWith("t1 done") })
        again.scope.cancel()
    }

    // ---- 오케 보내기 대기열용 '메인 바쁨' ----

    /** 신호가 왔을 때 바쁨이 풀려 있었던 횟수 */
    private fun countFree(rig: Rig, rt: OrchRuntime): java.util.concurrent.atomic.AtomicInteger {
        val free = java.util.concurrent.atomic.AtomicInteger(0)
        rig.host.onState = { if (!rt.isMainBusyForQueue()) free.incrementAndGet() }
        return free
    }

    @Test
    fun queueIsReleasedWithSignalWhenMainCallEndsWhileWorkerRuns(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("보관할 답")))))
        rig.worker.gateAll = CompletableDeferred()
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 긴 작업")
        waitUntil { rig.worker.prompts.size == 1 && !rt.isMainBusyForQueue() }
        val gate = CompletableDeferred<Unit>()
        rig.main.gate = gate
        rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
        // 접수가 끝나고 메인을 부르기 전의 틈에도 바쁨
        assertTrue(rt.isMainBusyForQueue())
        waitUntil { rig.main.prompts.size == 1 }
        assertTrue(rt.isMainBusyForQueue())
        val free = countFree(rig, rt)
        gate.complete(Unit)
        waitUntil { free.get() > 0 }
        assertTrue("워커는 아직 돎", rt.dumpNow().any { it.startsWith("t1 running") })
        rig.scope.cancel()
    }

    @Test
    fun queueStaysHeldUntilQuestionAndLastReportAreHandled(): Unit = runBlocking {
        val rig = Rig()
        val worker = StepWorker(mapOf("t1" to needUser("어느 파일?")))
        val rt = stepRuntime(rig, worker)
        rt.start()
        rt.onUserMessage("/new 첫 명령")
        rt.onUserMessage("/new 둘째 명령")
        waitUntil { worker.gates.size == 2 && !rt.isMainBusyForQueue() }
        val gate = CompletableDeferred<Unit>()
        rig.main.gate = gate
        rt.onUserMessage("어떻게 나눠서 할지 알려 줘")
        waitUntil { rig.main.prompts.size == 1 }
        // 메인이 쓰는 중에 질문과 마지막 결과 보고가 옴
        worker.finish("t1")
        worker.finish("t2")
        waitUntil { rig.store.pending.count { it.startsWith("[워커 보고]") } == 2 && rt.dumpNow().any { it.startsWith("t2 done") } }
        Thread.sleep(50)
        val callsWhenFree = Collections.synchronizedList(ArrayList<Int>())
        rig.host.onState = { if (!rt.isMainBusyForQueue()) callsWhenFree.add(rig.main.prompts.size) }
        gate.complete(Unit)
        waitUntil { callsWhenFree.isNotEmpty() }
        assertEquals(2, callsWhenFree.first())
        assertTrue(rig.main.prompts[1].contains("어느 파일?") && rig.main.prompts[1].contains("t2 결과"))
        rig.scope.cancel()
    }

    @Test
    fun failedMainCallReleasesQueueAndNextPromptFollowsFailedBatch(): Unit = runBlocking {
        val long = longArrayOf(60_000L)
        for (error in listOf("timeout", "boom", "메인 연결이 없음")) {
            val rig = Rig(
                main = FakeMain(ArrayDeque(listOf(TurnResult("", error, 0L, 0L, "m1")))),
                mainRetryDelaysMs = long, delayWaitsMs = long,
            )
            val rt = rig.runtime()
            rt.start()
            val gate = CompletableDeferred<Unit>()
            rig.main.gate = gate
            rt.onUserMessage("첫 글을 살펴봐 줄래")
            waitUntil { rig.main.prompts.size == 1 }
            val free = countFree(rig, rt)
            gate.complete(Unit)
            waitUntil { free.get() > 0 }
            assertFalse(error, rt.isMainBusyForQueue())
            rt.onUserMessage("다음 글도 살펴봐 줄래")
            // 응답 지연은 새 글이 오면 바로, 그 밖의 오류는 예약된 재시도 때 (여기서는 앱 복귀로 당김)
            if (error != "timeout") {
                assertFalse(error, rt.isMainBusyForQueue())
                rt.onAppResume()
            }
            waitUntil { rig.main.prompts.size == 2 }
            val p = rig.main.prompts[1]
            val first = p.lastIndexOf("[사용자] #1: 첫 글")
            val second = p.lastIndexOf("[사용자] #2: 다음 글")
            assertTrue(error, first in 0 until second)
            waitUntil { !rt.isMainBusyForQueue() }
            rig.scope.cancel()
        }
    }

    @Test
    fun cancelAllHoldsQueueUntilMainCancelEndsAndDoesNotCutTheNextCall(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("새 답")))))
        val rt = rig.runtime()
        rt.start()
        rig.main.gate = CompletableDeferred()
        rt.onUserMessage("첫 글을 살펴봐 줄래")
        waitUntil { rig.main.prompts.size == 1 }
        val cancelGate = CompletableDeferred<Unit>()
        rig.main.onCancel = { cancelGate.await() }
        val free = countFree(rig, rt)
        rt.userCancelAll()
        assertTrue("정지를 누른 즉시 바쁨", rt.isMainBusyForQueue())
        waitUntil { rig.main.cancelCalls.size == 1 }
        Thread.sleep(50)
        assertTrue(rt.isMainBusyForQueue())
        assertEquals(0, free.get())
        rig.main.gate = null
        cancelGate.complete(Unit)
        waitUntil { free.get() > 0 }
        rt.onUserMessage("다음 글도 살펴봐 줄래")
        waitUntil { rig.host.assistant.toList() == listOf("새 답") }
        assertEquals(1, rig.main.cancelCalls.size)
        assertEquals(2, rig.main.prompts.size)
        rig.scope.cancel()
    }

    @Test
    fun queueIsHeldBeforeRestoreAndSignalComesEvenWithoutHistory(): Unit = runBlocking {
        val rig = Rig()
        val rt = rig.runtime()
        val free = countFree(rig, rt)
        assertTrue(rt.isMainBusyForQueue())
        rt.start()
        assertEquals(1, free.get())
        assertFalse(rt.isMainBusyForQueue())
        rig.scope.cancel()
    }

    @Test
    fun answerIsAnnouncedBeforeNextPromptCallsMain(): Unit = runBlocking {
        val rig = Rig(main = FakeMain(ArrayDeque(listOf(mainSay("첫 답"), mainSay("둘째 답")))))
        val rt = rig.runtime()
        rt.start()
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        val readyBeforeSend = Collections.synchronizedList(ArrayList<String>())
        val gate = CompletableDeferred<Unit>()
        rig.main.gate = gate
        rt.onUserMessage("첫 글을 살펴봐 줄래")
        waitUntil { rig.main.prompts.size == 1 }
        rig.host.onState = {
            // 대기 글은 바쁨이 풀린 첫 신호에 나감
            if (rig.main.prompts.size == 1 && !rt.isMainBusyForQueue() && sent.compareAndSet(false, true)) {
                readyBeforeSend.addAll(rig.host.ready.toList())
                rig.scope.launch { rt.onUserMessage("다음 글도 살펴봐 줄래") }
            }
        }
        gate.complete(Unit)
        waitUntil { rig.host.ready.size == 2 }
        assertEquals(listOf("첫 답"), readyBeforeSend.toList())
        assertEquals(listOf("첫 답", "둘째 답"), rig.host.ready.toList())
        rig.scope.cancel()
    }

    @Test
    fun engineIsBusyRightAfterSubmitAndSignalsWhenHandedOver(): Unit = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("orch-queue").toFile()
        val rig = Rig()
        val web = object : com.mbta.app.agent.WebPort {
            override suspend fun ensureLoaded(key: String, url: String) {}
            override suspend fun readQuestion(key: String): String? = null
            override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String = ""
            override suspend fun showsModel(key: String, model: String): Boolean? = null
            override suspend fun send(request: com.mbta.app.agent.AgentRequest, onChunk: (String) -> Unit) = com.mbta.app.agent.AgentReply("", error = "안 씀")
            override fun currentUrl(key: String): String = ""
            override fun checkIntervalMs(key: String): Long = 1000L
        }
        val direct = object : com.mbta.app.agent.DirectPort {
            override suspend fun send(request: com.mbta.app.agent.AgentRequest) = com.mbta.app.agent.AgentReply("", error = "안 씀")
            override suspend fun progress(sessionId: String): List<String> = emptyList()
        }
        // 넘긴 뒤의 코루틴이 시험이 허락할 때까지 시작하지 않게 함
        val waiting = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val held = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { waiting.add(block) }
        }
        val scope = CoroutineScope(held)
        val engine = OrchV2Engine(dir, rig.host, com.mbta.app.agent.AgentGateway(web, direct), scope)
        assertFalse("기록이 없는 폴더", engine.isMainBusyForQueue("f1"))
        val conn = com.mbta.app.model.AiConnection(id = "a", name = "API", kind = com.mbta.app.model.ConnectionKind.CLAUDE_API)
        var free = 0
        rig.host.onState = { if (!engine.isMainBusyForQueue("f1")) free += 1 }
        engine.submit(AgentSession(id = "f1", title = "메인", isFolderMain = true), conn, "살펴봐 줄래")
        assertTrue("접수가 시작되기 전", engine.isMainBusyForQueue("f1"))
        assertFalse("다른 폴더", engine.isMainBusyForQueue("f2"))
        // 메인 호출은 폴더 세션이 없어 설정 오류로 끝남: 그래도 풀려야 함
        val end = System.currentTimeMillis() + 5_000L
        while (engine.isMainBusyForQueue("f1") && System.currentTimeMillis() < end) {
            waiting.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)?.run()
        }
        assertFalse(engine.isMainBusyForQueue("f1"))
        assertTrue(free > 0)
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun usageLimitFailsAtOnceAndIsToldOnce(): Unit = runBlocking {
        val limit = "⏳ 사용 한도 초과: Antigravity quota limit reached. Resets Dec 27 at 10:43 AM (UTC)"
        val hit = TurnResult("", limit, 0L, 0L, "c1")
        val rig = Rig(
            worker = FakeWorker(ArrayDeque(listOf(hit, hit, hit, hit))),
            main = FakeMain(ArrayDeque(listOf(mainSay("한도가 풀리면 다시 하겠습니다")))),
        )
        val hold = CompletableDeferred<Unit>()
        rig.worker.gateAll = hold
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 파일 정리")
        rt.onUserMessage("/new 문서 정리")
        waitUntil { rig.worker.prompts.size == 2 }
        hold.complete(Unit)
        waitUntil { rig.host.ready.isNotEmpty() && !rt.isActive() }
        // 재시도하지 않음
        assertEquals(2, rig.worker.prompts.size)
        assertTrue(rt.uiBoardSnapshot().lanes.all { it.stateName == "FAILED" })
        val told = rig.host.notices.filter { it.contains("사용 한도 때문에") }
        assertEquals(1, told.size)
        assertTrue(told.single().contains("Dec 27"))
        assertTrue(rig.main.prompts.single().contains("[작업 실패] t1") && rig.main.prompts.single().contains("[작업 실패] t2"))
    }

    @Test
    fun shortRateLimitIsStillRetried() {
        fun error(text: String) = TurnResult("", text, 0L, 0L, "c1")
        assertEquals(null, usageLimitOf(error("API 오류 (429): rate_limit_error")))
        assertTrue(usageLimitOf(error("You've hit your 5-hour limit · resets 8:10am (UTC)")) != null)
        assertEquals(null, usageLimitOf(TurnResult("쿼터 계산 코드를 고쳤습니다", null, 0L, 0L, "c1")))
        assertTrue(usageLimitOf(TurnResult("You've hit your weekly limit · resets Monday 9:00am", null, 0L, 0L, "c1")) != null)
    }

    @Test
    fun deadCliIsRetriedEvenWhenItsLastWorkMentionsLimits() {
        fun died(tail: String) = usageLimitOf(TurnResult("", "${com.mbta.app.model.InterruptedMessages.CLI_DIED} (signal 9).\n\n$tail", 0L, 0L, "c1"))
        assertEquals(null, died("마지막 작업:\nRead(app/src/main/java/com/mbta/app/terminal/AgyQuota.kt)"))
        assertEquals(null, died("사용량 한도 표시를 고치는 중입니다. resets 8:10am"))
    }

    @Test
    fun waitingWorkerDialogIsToldOncePerDialog(): Unit = runBlocking {
        val rig = Rig()
        val hold = CompletableDeferred<Unit>()
        rig.worker.gateAll = hold
        val rt = rig.runtime()
        rt.start()
        rt.onUserMessage("/new 파일 정리")
        waitUntil { rig.worker.prompts.size == 1 }
        fun told() = rig.host.notices.count { it.contains("선택 창") }
        rt.reportWaitingWorkers(mapOf("t1" to "모델을 고르세요", "t9" to "없는 작업"))
        rt.reportWaitingWorkers(mapOf("t1" to "모델을 고르세요"))
        assertEquals(1, told())
        // 닫혔다가 다시 뜨면 다시 알림
        rt.reportWaitingWorkers(emptyMap())
        rt.reportWaitingWorkers(mapOf("t1" to "모델을 고르세요"))
        assertEquals(2, told())
        hold.complete(Unit)
    }
}
