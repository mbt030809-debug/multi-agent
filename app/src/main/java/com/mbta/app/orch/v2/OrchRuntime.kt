package com.mbta.app.orch.v2

import com.mbta.app.chat.questionSignalOf
import com.mbta.app.chat.v2.Incoming
import com.mbta.app.chat.v2.NeedModelAction
import com.mbta.app.chat.v2.OpenTask
import com.mbta.app.chat.v2.OrchRoundWork
import com.mbta.app.chat.v2.OrchV2BoardSnapshot
import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.chat.v2.Route
import com.mbta.app.chat.v2.RuleResult
import com.mbta.app.chat.v2.checkBeforeDispatch
import com.mbta.app.chat.v2.classifyByRule
import com.mbta.app.chat.v2.whenNeedModel
import com.mbta.app.data.OrchStore
import com.mbta.app.data.TaskMeta
import com.mbta.app.model.WorkStat
import com.mbta.app.model.orch2.ApprovalLost
import com.mbta.app.model.orch2.Approve
import com.mbta.app.model.orch2.Cancel
import com.mbta.app.model.orch2.Close
import com.mbta.app.model.orch2.ContractChangeRequested
import com.mbta.app.model.orch2.ContractFrozen
import com.mbta.app.model.orch2.InboxAppended
import com.mbta.app.model.orch2.InboxRead
import com.mbta.app.model.orch2.LaneScheduler
import com.mbta.app.model.orch2.MAX_ATTEMPTS
import com.mbta.app.model.orch2.MainAction
import com.mbta.app.model.orch2.MainReply
import com.mbta.app.model.orch2.MergeConflictKind
import com.mbta.app.model.orch2.Move
import com.mbta.app.model.orch2.OrchEvent
import com.mbta.app.model.orch2.OrchRequest
import com.mbta.app.model.orch2.ProcessFailed
import com.mbta.app.model.orch2.Rejection
import com.mbta.app.model.orch2.Report
import com.mbta.app.model.orch2.ReportKind
import com.mbta.app.model.orch2.RetryDue
import com.mbta.app.model.orch2.SlotGranted
import com.mbta.app.model.orch2.Spend
import com.mbta.app.model.orch2.Start
import com.mbta.app.model.orch2.TaskBoard
import com.mbta.app.model.orch2.TaskState
import com.mbta.app.model.orch2.TrackEscalated
import com.mbta.app.model.orch2.TrackInput
import com.mbta.app.model.orch2.TrackSelected
import com.mbta.app.model.orch2.WorkSpec
import com.mbta.app.model.orch2.decideTrack
import com.mbta.app.model.orch2.parseMainReply
import com.mbta.app.model.orch2.replay
import com.mbta.app.model.orch2.shouldEscalateToFull
import com.mbta.app.model.orch2.transition
import com.mbta.app.model.orch2.validateBatch
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 전체 취소 뒤 멈춘 메인 호출이 정리되기를 기다리는 최대 시간 */
private const val CANCEL_SETTLE_MS = 5_000L
private const val SETTLE_POLL_MS = 50L

/** 닫은 뒤의 쓰기를 버리는 저장소: 세션을 지운 뒤 늦게 끝난 실행이 기록 폴더를 다시 만들거나 예외를 내지 않게 함 */
private class ClosableOrchStore(private val inner: OrchStore) : OrchStore by inner {
    private var closed = false

    /** 돌아온 뒤에는 쓰는 중인 것도, 새로 쓰는 것도 없음 */
    @Synchronized fun close() { closed = true }

    @Synchronized private fun write(block: () -> Unit) { if (!closed) block() }

    override fun appendEvent(event: OrchEvent) = write { inner.appendEvent(event) }
    override fun appendInbox(taskId: String, text: String) = write { inner.appendInbox(taskId, text) }
    override fun writeMeta(taskId: String, meta: TaskMeta) = write { inner.writeMeta(taskId, meta) }
    override fun writeMemory(text: String) = write { inner.writeMemory(text) }
    override fun appendChat(line: String) = write { inner.appendChat(line) }
    override fun writePendingMain(lines: List<String>) = write { inner.writePendingMain(lines) }
}

/**
 * 오케 v2 런타임 (한 폴더). 상태 변경은 [lock] 안에서 S2 전이 함수로만 하고, 모든 적용 이벤트를 저장소에 먼저 기록한다.
 * 사용자 메시지 배분은 [intake] 로 한 줄씩(msg_id 순서) 하고, 메인 호출과 워커 실행은 그 밖의 코루틴에서 돈다.
 */
class OrchRuntime(
    private val folderId: String,
    store: OrchStore,
    private val worker: OrchWorkerPort,
    private val main: OrchMainPort,
    private val router: Router,
    private val host: OrchV2Host,
    private val scope: CoroutineScope,
    private val workDirOf: (String) -> String,
    private val approved: ApprovedCommandRunner = DisabledApprovedCommandRunner,
    private val workerRetryDelaysMs: LongArray = longArrayOf(30_000L, 120_000L),
    private val mainRetryDelaysMs: LongArray = longArrayOf(30_000L, 120_000L, 300_000L),
    /** 응답 지연(네트워크 끊김·시간 초과)으로 멈춘 묶음·작업을 스스로 이어서 시도하는 간격. 점점 늘려 배터리를 아낀다 (앱을 다시 열면 바로 시도) */
    private val delayWaitsMs: LongArray = longArrayOf(60_000L, 120_000L, 300_000L, 600_000L, 900_000L),
    private val maxWorkers: Int = MAX_WORKERS,
    private val buildSlots: Int = 2,
    private val mechanicalGate: MechanicalGate? = null,
    private val mergeRunner: SerialMergeRunner? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val store = ClosableOrchStore(store)
    /** 세션이 지워짐: 새 메인 호출·워커·복원을 시작하지 않음. 되돌리지 않음 */
    @Volatile private var closed = false
    private val lock = Mutex()
    private val intake = Mutex()
    private val mergeDrainLock = Mutex()

    @Volatile private var board = TaskBoard()
    @Volatile private var activeMergeTaskId: String? = null
    private var seq = 0L
    private var msgSeq = 0L
    private var taskSeq = 0
    /** 메인에게 보낼 줄. 잠금 안에서 새 목록으로 바꿔 넣음 ([isMainBusyForQueue] 가 잠금 없이 읽음) */
    @Volatile private var queueMain: List<String> = emptyList()
    /** 지금 메인에게 보내 답을 기다리는 묶음. 답이 처리되기 전에는 파일에도 남겨 앱이 꺼져도 다시 보낸다 */
    private var inflightMain: List<String> = emptyList()
    private val msgText = HashMap<Long, String>()
    private val recent = ArrayList<String>()
    private val running = HashSet<String>()
    private val pausedOnDelayTasks = HashSet<String>()
    /** 승인된 단계를 앱이 실행하는 중인 작업: 실행이 끝나 결과가 inbox 에 오기 전에는 워커를 다시 띄우지 않음 */
    private val approvedRunning = HashSet<String>()
    private val workSpecs = HashMap<String, WorkSpec>()
    private val taskRoles = HashMap<String, String>()
    private val pendingReports = HashMap<String, WorkerReport>()
    @Volatile private var mainBusy = false
    @Volatile private var mainPhase = ""
    @Volatile private var intakeBusy = false
    @Volatile private var intakePhase = ""
    @Volatile private var mainJob: Job? = null
    @Volatile private var intakeJob: Job? = null
    @Volatile private var mainRetryJob: Job? = null

    /** 진단·테스트용 현재 보드 스냅샷 읽기 */
    fun boardSnapshot(): TaskBoard = board
    private var mainErrors = 0
    /** 설정 오류를 이미 알렸음 (재시도마다 다시 알리지 않게) */
    private var configErrorNoticed = false
    private val delayWaitCount = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var delayWaitJob: Job? = null
    private var mainCalls = 0
    private var mainLastInput = 0L
    private var mainCli = ""
    private var mainNewConversation = false
    /** 아직 알리지 않은 메인의 마지막 답 (앱이 꺼져도 잃지 않게 메인 기록에 함께 저장) */
    private var pendingAnswer = ""
    /** 아직 답을 보여 주지 않은 사용자 명령과 그 작업들 (화면이 잠금 없이 읽으므로 새 목록으로 바꿔 넣음) */
    @Volatile private var requests: List<OrchRequest> = emptyList()
    /** 작업이 남아 보여 주지 않고 모아 둔 메인의 답 */
    @Volatile private var heldAnswers: List<String> = emptyList()
    /** 아직 답을 보여 주지 않은 명령들에 메인과 워커가 쓴 토큰 */
    private var roundInput = 0L
    @Volatile private var roundOutput = 0L
    /** 이번 명령에서 이미 알린 한도 안내 (워커 여러 개가 같은 한도에 걸려도 한 번만 알림) */
    private val limitNoticed = HashSet<String>()
    /** 이미 알린 워커의 선택 창 (작업 id → 창 내용) */
    private val waitingNoticed = HashMap<String, String>()
    /** 사용자 글을 어디로 보낼지 정하는 중: 그 사이에 다른 답을 '모두 끝남' 으로 내보내지 않음 */
    @Volatile private var classifying = false
    /** 마지막으로 보인 답이 작업 도중의 질문임: 알림을 미루지 않음 */
    private var pendingAsk = false
    /** 이미 알림에 반영한 대기·실패 작업 */
    private val announcedBlocked = HashSet<String>()
    private var started = false
    /** 메인 호출이 실패해 늦춰 둔 재시도가 있음: 그때까지 메인을 다시 부르지 않음 (실패를 곧바로 되풀이해 사용량을 태우지 않게) */
    @Volatile private var mainRetryScheduled = false
    /** 일시 응답 지연으로 앱 복귀(onAppResume)를 기다리며 보류 중인 메인 묶음이 있는지 */
    @Volatile private var mainPausedOnDelay = false
    /** 저장된 기록을 다 되살렸음 */
    @Volatile private var restored = false
    /** 끝나지 않은 전체 취소 수: 늦게 도착한 취소가 새 메인 호출을 끊지 않게, 끝날 때까지 대기열을 붙잡음 */
    private val cancelling = java.util.concurrent.atomic.AtomicInteger(0)
    /** 메인 호출부터 그 답의 완료 알림까지를 맡은 작업: 알림보다 다음 글이 먼저 나가지 않게 함 */
    @Volatile private var settlingJob: Job? = null
    private var reqSeq = 0L
    /** userCancelAll 호출마다 증가: 취소 전에 돌던 mainOnce가 늦게 돌아와 묶음을 재큐잉·적용하지 못하게 막음 */
    private var mainCancelGen = 0L

    private class Plan(val gen: Int, val meta: TaskMeta, val prompt: String, val sentLines: Int, val firstRun: Boolean)
    private class CancelPlan(val tasks: List<String>, val cancelMain: Boolean, val oldMainJob: Job?, val oldIntakeJob: Job?)

    private sealed interface GateOutcome {
        object Skip : GateOutcome
        object ReportNow : GateOutcome
        object DrainMerge : GateOutcome
        data class GateFailed(val detail: String) : GateOutcome
    }

    private sealed interface MainOutcome {
        data class Rejected(val rejections: List<Rejection>) : MainOutcome
        /** [cancelled]: 실행 중이던 작업 중 이번에 취소된 것 (브리지 실행도 멈춤) */
        data class Done(val approved: List<Pair<String, String>>, val cancelled: List<String> = emptyList(), val started: List<String> = emptyList()) : MainOutcome
    }

    // ------------------------------------------------------------ 시작 (재생 복구)

    suspend fun start() = intake.withLock { startLocked() }

    /** 저장소 이벤트를 재생해 상태를 되살린다. 실행 중이던 작업은 이어받기를 시도하고, 안 되면 재시도 경로 */
    private suspend fun startLocked() {
        if (started) return
        started = true
        try {
            if (!closed) restoreLocked()
        } finally {
            // 복원이 실패해도 대기열이 영원히 막히지 않게 함. 기록이 없어도 알려, 복원을 기다린 대기열이 나가게 함
            restored = true
            host.onStateChanged(folderId)
        }
    }

    private suspend fun restoreLocked() {
        val events = store.events()
        val r = replay(events)
        lock.withLock {
            board = r.board
            seq = maxOf(r.board.lastSeq, events.maxOfOrNull { it.seq } ?: 0L)
            taskSeq = board.tasks.keys.maxOfOrNull { numOf(it) } ?: 0
            val mainMeta = store.meta(MAIN_META_KEY)
            mainCli = mainMeta?.cliSessionId.orEmpty()
            mainNewConversation = mainMeta?.newConversation == true
            pendingAnswer = mainMeta?.pendingAnswer.orEmpty()
            requests = mainMeta?.requests.orEmpty()
            heldAnswers = mainMeta?.heldAnswers.orEmpty()
            roundInput = mainMeta?.roundInput ?: 0L
            roundOutput = mainMeta?.roundOutput ?: 0L
            msgSeq = mainMeta?.lastMsgId ?: 0L
            for (r in requests) msgText[r.msgId] = r.text
            recent.addAll(store.recentChat(20))
            // 앱이 꺼지기 전에 메인에게 가지 못했거나 답을 받지 못한 줄을 대기열로 되살린다
            queueMain = queueMain + store.pendingMain()
            for (t in board.tasks.values) {
                if (!t.isOpen) continue
                val m = store.meta(t.id) ?: continue
                if (m.scopeGlobs.isNotEmpty() || m.sharedResources.isNotEmpty()) {
                    workSpecs[t.id] = WorkSpec(t.id, m.scopeGlobs, m.sharedResources)
                }
                if (m.role.isNotBlank()) {
                    taskRoles[t.id] = m.role
                }
            }
        }
        if (events.isNotEmpty()) host.onStateChanged(folderId)
        reportLostApprovals()
        autoApprovePending()
        val tasks = lock.withLock { board.tasks.values.sortedBy { numOf(it.id) } }
        for (t in tasks) {
            when (t.state) {
                TaskState.RUNNING -> {
                    lock.withLock { running += t.id }
                    scope.launch { runWorker(t.id, reattach = true) }
                }
                TaskState.RETRYING -> scheduleRetry(t.id)
                else -> Unit
            }
        }
        startWorkers()
        if (lock.withLock { queueMain.isNotEmpty() || heldAnswers.isNotEmpty() }) flushLater()
        announceAnswer()
    }

    /**
     * 승인 단계 실행 중에 앱이 꺼졌으면 결과 줄이 없음: 작업 inbox 와 알림에 남기고, 사용자가 재확인 뒤 다시 승인할 수 있게
     * [ApprovalLost] 로 해당 단계의 승인 잠금을 푼다(자동 재실행은 하지 않음).
     */
    private suspend fun reportLostApprovals() {
        val lost = lock.withLock {
            val notices = ArrayList<String>()
            for (t in board.tasks.values.filter { it.state == TaskState.QUEUED }) {
                val lines = store.inbox(t.id)
                for (step in t.approvedSteps.toList()) {
                    val head = "승인됨(${t.id} $step)"
                    if (lines.any { it.startsWith(head) }) continue
                    appendInboxLocked(t.id, "$head: 결과 확인 불가 — 실행 중에 앱이 꺼졌다. 이 단계를 다시 실행하지 말고 실행됐는지 확인하라. 실행되지 않았으면 need_approval 로 다시 승인을 요청하고, 확인할 수 없으면 need_user 로 물어라.")
                    applyLocked(ApprovalLost(nextSeq(), t.id, step))
                    notices += "$head: 결과 확인 불가 — 실행 중에 앱이 꺼졌습니다. 자동으로 다시 실행하지 않습니다"
                }
            }
            // 이전 버전에서 '결과 확인 불가'만 남고 approvedSteps 에 잠겨 있던 열린 작업도 자동 복구 (중복 안내 없음)
            for (t in board.tasks.values.filter { it.isOpen }) {
                if (t.approvedSteps.isEmpty()) continue
                val lines = store.inbox(t.id)
                for (step in t.approvedSteps.toList()) {
                    val head = "승인됨(${t.id} $step)"
                    val hasLost = lines.any { it.startsWith("$head: 결과 확인 불가") }
                    val hasDone = lines.any { it.startsWith("$head: 실행 완료") }
                    if (hasLost && !hasDone) {
                        applyLocked(ApprovalLost(nextSeq(), t.id, step))
                    }
                }
            }
            notices
        }
        for (text in lost) host.noticeError(folderId, text)
    }

    // ------------------------------------------------------------ 사용자 메시지 배분

    /** 사용자 메시지 한 건: 규칙 → (메인이 바쁠 때만) 라우터 → 배분. 메인을 기다리지 않는다 */
    suspend fun onUserMessage(textRaw: String) = intake.withLock {
        startLocked()
        val text = textRaw.trim()
        if (text.isEmpty() || closed) return@withLock
        val myJob = coroutineContext[Job]
        intakeJob = myJob
        intakeBusy = true
        intakePhase = "분류 중…"
        host.onStateChanged(folderId)
        try {
            val msgId = lock.withLock {
                msgSeq += 1
                msgText[msgSeq] = text
                recent.add("사용자: $text")
                limitNoticed.clear()
                requests = requests + OrchRequest(msgSeq, text, atMs = clock())
                classifying = true
                writeMainMetaLocked()
                msgSeq
            }
            store.appendChat("사용자: $text")
            val open = lock.withLock { openTasksLocked() }
            val (route, taskId) = decide(text, msgId, open)
            val checked = checkBeforeDispatch(route, taskId, lock.withLock { openTasksLocked() })
            dispatch(checked, taskId, msgId, text)
        } finally {
            val stuck = withContext(NonCancellable) {
                lock.withLock {
                    val was = classifying
                    classifying = false
                    if (intakeJob === myJob) {
                        intakeJob = null
                        intakeBusy = false
                        intakePhase = ""
                    }
                    was
                }
            }
            if (stuck) flushLater()
            host.onStateChanged(folderId)
        }
    }

    private suspend fun decide(text: String, msgId: Long, open: List<OpenTask>): Pair<Route, String?> {
        val rule = classifyByRule(Incoming(msgId, text), open)
        if (rule is RuleResult.Decided) return rule.route to rule.taskId
        val busy = lock.withLock { mainBusy }
        return when (whenNeedModel(busy)) {
            NeedModelAction.CallRouter -> {
                intakePhase = "분류 중…"
                host.onStateChanged(folderId)
                val recentLines = lock.withLock { recent.takeLast(3) }
                val d = router.route(RouterInput(text, open, recentLines))
                d.route to d.taskId
            }
            NeedModelAction.SendToMain -> Route.UNSURE to null
        }
    }

    private suspend fun dispatch(route: Route, taskId: String?, msgId: Long, text: String) {
        when (route) {
            Route.NEW -> newTask(msgId, text)
            Route.FOLLOW -> {
                val ok = taskId != null && lock.withLock {
                    appendInboxLocked(taskId, text).also { if (it) linkRequestLocked(listOf(msgId), taskId) }
                }
                if (ok) host.notice(folderId, "접수: $taskId 에 전달") else queueMainLine("[사용자] #$msgId: $text")
            }
            // 맺음말은 말풍선만 남기고 아무 작업에도 가지 않는다
            Route.ACK -> lock.withLock {
                requests = requests.filterNot { it.msgId == msgId }
                writeMainMetaLocked()
            }
            Route.CHAT, Route.UNSURE -> queueMainLine("[사용자] #$msgId: $text")
        }
        startWorkers()
        lock.withLock { classifying = false }
        flushLater()
    }

    private suspend fun newTask(msgId: Long, text: String) {
        val title = text.lineSequence().first().trim().take(40)
        val id = lock.withLock {
            taskSeq += 1
            "t$taskSeq"
        }
        val ok = lock.withLock {
            addTaskLocked(id, title, listOf(text)).also { if (it) linkRequestLocked(listOf(msgId), id) }
        }
        if (ok) host.notice(folderId, "접수: 작업 1개 시작 ($id)")
    }

    // ------------------------------------------------------------ 워커 실행

    /** LaneScheduler로 파일·공유자원 충돌이 없는 큐 작업만 골라 워커 코루틴을 띄운다 */
    private suspend fun startWorkers() {
        if (closed) return
        val starts = lock.withLock {
            val runningSpecs = running.map { id -> workSpecs[id] ?: WorkSpec(id) }
            val queuedSpecs = board.tasks.values
                .sortedBy { numOf(it.id) }
                .filter { it.state == TaskState.QUEUED && it.id !in running && it.id !in approvedRunning }
                .map { t -> workSpecs[t.id] ?: WorkSpec(t.id) }
            val runnableIds = LaneScheduler.pickRunnable(
                queued = queuedSpecs,
                running = runningSpecs,
                maxWorkers = maxWorkers,
                buildSlots = buildSlots,
            )
            val out = ArrayList<String>()
            for (id in runnableIds) {
                if (applyLocked(SlotGranted(nextSeq(), id)) is Move.Applied) {
                    running += id
                    out += id
                }
            }
            out
        }
        for (id in starts) scope.launch { runWorker(id, reattach = false) }
    }

    private suspend fun runWorker(taskId: String, reattach: Boolean) {
        try {
            val plan = lock.withLock { prepareTurnLocked(taskId, reattach) }
            if (plan == null) {
                val exhausted = lock.withLock { board.tasks[taskId]?.state == TaskState.FAILED }
                if (exhausted) notifyBudgetFailed(taskId)
                return
            }
            val (trackName, role) = lock.withLock {
                (board.tasks[taskId]?.track?.name ?: "FAST") to (taskRoles[taskId].orEmpty())
            }
            // 첫 실행이면 이미 있던 변경을 기록해 둠 (게이트가 이 작업의 변경만 보게)
            var startMeta = plan.meta
            if (plan.firstRun && !reattach && mechanicalGate != null && startMeta.scopeGlobs.isNotEmpty() && startMeta.cwd.isNotBlank()) {
                startMeta = startMeta.copy(baseline = mechanicalGate.snapshot(startMeta.cwd))
                store.writeMeta(taskId, startMeta)
            }
            var turn = worker.turnWithContext(taskId, plan.prompt, startMeta, reattach, trackName, role)
            var meta = startMeta.after(turn, plan.sentLines)
            store.writeMeta(taskId, meta)
            var report = if (turn.error == null) parseWorkerReport(turn.text) else null
            // 이번 사용으로 예산 상한에 닿아 실패로 끝났으면 상태 전이는 받아들여지지 않으므로 여기서 끝냄 (읽은 보고는 메인에 전함)
            if (spend(taskId, plan.gen, turn, report)) return
            if (report == null) usageLimitOf(turn)?.let { return stopOnLimit(taskId, plan.gen, it) }
            if (turn.error != null) {
                if (isTransientDelayError(turn.error)) {
                    pauseWorkerOnDelay(taskId)
                    return
                }
                val detail = turn.error.trim().take(240)
                failTask(taskId, plan.gen, if (detail.isEmpty()) "워커 실행 오류" else "워커 실행 오류: $detail")
                return
            }
            delayWaitCount.set(0)
            if (report == null) {
                // 보고 형식이 깨졌으면 같은 세션에 한 번 더 요청. 새 턴이므로 새 요청 id (같은 id 면 브리지가 중복으로 보고 첫 답을 돌려줌)
                meta = lock.withLock { meta.copy(requestId = newRequestIdLocked(taskId, plan.gen), startedAtMs = clock()) }
                store.writeMeta(taskId, meta)
                turn = worker.turnWithContext(taskId, buildWorkerFormatRetryPrompt(diagnoseWorkerReport(turn.text)), meta, reattach = false, trackName = trackName, role = role)
                meta = meta.after(turn, plan.sentLines)
                store.writeMeta(taskId, meta)
                if (turn.error == null) report = parseWorkerReport(turn.text)
                if (spend(taskId, plan.gen, turn, report)) return
                if (report == null) usageLimitOf(turn)?.let { return stopOnLimit(taskId, plan.gen, it) }
                // 재요청의 일시 오류는 첫 호출과 같이 보류 (실패로 세지 않음)
                val retryError = turn.error
                if (retryError != null && isTransientDelayError(retryError)) {
                    pauseWorkerOnDelay(taskId)
                    return
                }
            }
            val rep = report
            if (rep == null) {
                failTask(taskId, plan.gen, "보고 형식이 맞지 않음(재요청 뒤에도)")
                return
            }
            val preGate = lock.withLock {
                val t = board.tasks[taskId] ?: return@withLock null
                val cr = rep.changeRequest
                if (cr != null) {
                    if (shouldEscalateToFull(t.track, touchedContract = true, changeRequested = true)) {
                        applyLocked(TrackEscalated(nextSeq(), taskId, reason = "CHANGE_REQUEST:${cr.contractId}"))
                    }
                    val nextCount = (board.contracts.contracts[cr.contractId]?.changeRequestCount ?: 0) + 1
                    applyLocked(ContractChangeRequested(nextSeq(), taskId, cr.contractId, nextCount, cr.reason))
                    // 2회차 이상 계약 변경은 해당 레인만 WAITING_USER 로 전환됨 (Report 중복 적용 방지)
                    if (nextCount >= 2) return@withLock Pair<GateOutcome, GateRequest?>(GateOutcome.ReportNow, null)
                }
                val latest = board.tasks[taskId] ?: return@withLock null
                val unread = latest.inboxLines - latest.cursor
                val shouldRunGate = mechanicalGate != null &&
                    rep.kind == ReportKind.DONE &&
                    unread == 0 &&
                    plan.meta.cwd.isNotBlank() &&
                    latest.state == TaskState.RUNNING
                if (shouldRunGate) {
                    val spec = workSpecs[taskId]
                    val siblingGlobs = workSpecs.values
                        .filter { it.taskId != taskId && board.tasks[it.taskId]?.isOpen == true }
                        .flatMap { it.scopeGlobs }
                    val req = GateRequest(
                        taskId = taskId,
                        cwd = plan.meta.cwd,
                        scopeGlobs = spec?.scopeGlobs.orEmpty(),
                        siblingScopeGlobs = siblingGlobs,
                        contractId = latest.contractId,
                        expectedContractHash = latest.contractHash,
                        baseline = meta.baseline,
                    )
                    Pair<GateOutcome, GateRequest?>(GateOutcome.Skip, req)
                } else {
                    // 실행 중에 도착한 후속 메시지가 있으면 unread > 0 → 전이 함수가 done 대신 queued 로 보냄
                    val ok = applyLocked(Report(nextSeq(), taskId, plan.gen, rep.kind, unread, rep.step)) is Move.Applied
                    Pair<GateOutcome, GateRequest?>(if (ok) GateOutcome.ReportNow else GateOutcome.Skip, null)
                }
            } ?: return

            val gateReq = preGate.second
            val finalOutcome = if (gateReq != null && mechanicalGate != null) {
                val contractsSnap = lock.withLock { board.contracts }
                val verdict = mechanicalGate.evaluate(gateReq, contractsSnap)
                lock.withLock {
                    val cur = board.tasks[taskId] ?: return@withLock GateOutcome.Skip
                    if (!cur.isOpen) return@withLock GateOutcome.Skip
                    val unreadNow = cur.inboxLines - cur.cursor
                    if (!verdict.passed) {
                        val gateMove = applyLocked(verdict.toEvent(nextSeq()))
                        if (gateMove is Move.Applied) {
                            appendInboxLocked(taskId, "[게이트 반려] ${verdict.detail}")
                        }
                        GateOutcome.GateFailed(verdict.detail)
                    } else if (unreadNow > 0) {
                        // 게이트 통과 직후 새 후속 메시지가 있으면 머지로 넘기지 않고 QUEUED 재실행
                        val ok = applyLocked(Report(nextSeq(), taskId, plan.gen, rep.kind, unreadNow, rep.step)) is Move.Applied
                        if (ok) GateOutcome.ReportNow else GateOutcome.Skip
                    } else if (mergeRunner != null) {
                        applyLocked(verdict.toEvent(nextSeq()))
                        pendingReports[taskId] = rep
                        GateOutcome.DrainMerge
                    } else {
                        applyLocked(verdict.toEvent(nextSeq()))
                        val ok = applyLocked(Report(nextSeq(), taskId, plan.gen, rep.kind, unreadNow, rep.step)) is Move.Applied
                        if (ok) GateOutcome.ReportNow else GateOutcome.Skip
                    }
                }
            } else {
                preGate.first
            }

            when (finalOutcome) {
                GateOutcome.ReportNow -> reportToMain(taskId, rep)
                GateOutcome.DrainMerge -> drainMergeQueue(plan.meta.cwd)
                is GateOutcome.GateFailed -> {
                    queueMainLine("[게이트 실패] $taskId: ${finalOutcome.detail} / 워커 보고: ${rep.summary}")
                    scheduleRetry(taskId)
                    flushLater()
                }
                GateOutcome.Skip -> Unit
            }
        } finally {
            lock.withLock { running -= taskId }
            startWorkers()
            // 이 워커가 끝나기를 기다리며 모아 둔 보고·답을 내보냄 (더 도는 작업이 있으면 계속 모음)
            flushLater()
            announceAnswer()
        }
    }

    /** 응답 지연·일시 연결 끊김은 오류 사유로 처리하지 않고 간격을 늘려 가며 스스로 이어서 시도 (앱을 다시 열면 바로 시도) */
    private suspend fun pauseWorkerOnDelay(taskId: String) {
        lock.withLock {
            if (board.tasks[taskId]?.state == TaskState.RUNNING) pausedOnDelayTasks += taskId
        }
        host.onStateChanged(folderId)
        scheduleDelayResume()
    }

    /** 턴 준비: 상태 확인, 예산 확인, 안 읽은 줄 표시(cursor), 브리프 또는 재개 글 조립. 시작할 수 없으면 null */
    private fun prepareTurnLocked(taskId: String, reattach: Boolean): Plan? {
        if (closed) return null
        val t = board.tasks[taskId] ?: return null
        if (t.state != TaskState.RUNNING) return null
        if (t.spentTokens >= t.budgetTokens) {
            if (applyLocked(Spend(nextSeq(), taskId, t.generation, 0L)) is Move.Applied) {
                val line = "[작업 실패] $taskId: 예산 상한에 닿음"
                queueMain += line
                persistPendingLocked()
                store.appendChat("알림: $line")
                flushLater()
            }
            return null
        }
        val lines = store.inbox(taskId).take(t.inboxLines)
        // 이어받기(reattach)는 글을 다시 보내지 않으므로 원래 턴이 읽은 줄까지만 전달한 것으로 봄
        val sentLines = if (reattach) t.cursor else lines.size
        if (lines.size > t.cursor) applyLocked(InboxRead(nextSeq(), taskId, lines.size))
        val old = store.meta(taskId)
        val spec = workSpecs[taskId]
        val role = taskRoles[taskId].orEmpty()
        val cwd = if (reattach && old != null) old.cwd else workDirOf(taskId)
        // 작업 폴더가 바뀌면 CLI 가 예전 대화를 잇지 않으므로 전체 브리프부터 다시
        val sameDir = old != null && old.cwd == cwd
        val meta = if (reattach && old != null) old else TaskMeta(
            cliSessionId = if (sameDir) old?.cliSessionId.orEmpty() else "",
            requestId = newRequestIdLocked(taskId, t.generation),
            startedAtMs = clock(),
            cwd = cwd,
            deliveredLines = old?.deliveredLines ?: 0,
            baseline = if (sameDir) old?.baseline else null,
            scopeGlobs = spec?.scopeGlobs ?: old?.scopeGlobs.orEmpty(),
            sharedResources = spec?.sharedResources ?: old?.sharedResources.orEmpty(),
            role = role.ifBlank { old?.role.orEmpty() },
        )
        store.writeMeta(taskId, meta)
        val prompt = if (meta.cliSessionId.isBlank()) {
            buildWorkerPrompt(
                title = t.title,
                lines = lines,
                memory = store.memory(),
                scopeGlobs = spec?.scopeGlobs.orEmpty(),
                contractId = t.contractId,
                contractHash = t.contractHash,
                track = t.track.name,
            )
        } else {
            buildWorkerResumePrompt(lines.drop(meta.deliveredLines))
        }
        return Plan(t.generation, meta, prompt, sentLines, firstRun = t.generation == 1)
    }

    /** 턴 뒤의 실행 정보. 실패한 턴은 글이 갔는지 알 수 없으므로 대화 ID·전달 줄 수를 바꾸지 않음 */
    private fun TaskMeta.after(turn: TurnResult, sentLines: Int): TaskMeta {
        if (turn.error != null) return this
        // 보낸 ID 와 다르면 새 대화로 시작한 것이라 다음 턴에 전체 브리프를 다시 보냄
        val id = when {
            turn.cliSessionId.isBlank() -> cliSessionId
            cliSessionId.isNotBlank() && turn.cliSessionId != cliSessionId -> ""
            else -> turn.cliSessionId
        }
        return copy(cliSessionId = id, deliveredLines = sentLines)
    }

    /** 턴마다 새 요청 id (같은 밀리초에 두 턴이 나도 겹치지 않게 순번을 붙임) */
    private fun newRequestIdLocked(taskId: String, gen: Int): String {
        reqSeq += 1
        return "orch2-$taskId-$gen-${clock()}-$reqSeq"
    }

    /** 사용량을 적음. 이번 사용으로 예산 상한에 닿아 작업이 실패로 끝났으면 메인에 알리고 true */
    private suspend fun spend(taskId: String, gen: Int, turn: TurnResult, report: WorkerReport?): Boolean {
        val exhausted = lock.withLock {
            addRoundTokensLocked(turn)
            applyLocked(Spend(nextSeq(), taskId, gen, turn.inputTokens + turn.outputTokens)) is Move.Applied &&
                board.tasks[taskId]?.state == TaskState.FAILED
        }
        if (exhausted) notifyBudgetFailed(taskId, report)
        return exhausted
    }

    private suspend fun notifyBudgetFailed(taskId: String, report: WorkerReport? = null) {
        queueMainLine("[작업 실패] $taskId: 예산 상한에 닿음")
        if (report != null) queueMainLine(reportLine(taskId, report, "(예산 초과, 게이트·머지 검사 안 함)"))
        flushLater()
    }

    private suspend fun failTask(taskId: String, gen: Int, reason: String) {
        val ok = lock.withLock { applyLocked(ProcessFailed(nextSeq(), taskId, gen)) is Move.Applied }
        if (ok) {
            queueMainLine("[워커 멈춤] $taskId: $reason")
            scheduleRetry(taskId)
        }
    }

    /** 사용 한도에 걸린 작업: 재시도하지 않고 실패로 끝내고, 이유와 풀리는 시각을 대화에 바로 알림 (같은 안내는 한 번만) */
    private suspend fun stopOnLimit(taskId: String, gen: Int, error: String) {
        val line = "[작업 실패] $taskId: ${error.replace('\n', ' ').take(300)} " +
            "(한도가 풀리거나 사용자가 워커 모델을 바꾸기 전에는 다시 맡겨도 또 멈춘다. 새로 맡기지 말고 사용자에게 알려라)"
        val (moved, tell) = lock.withLock {
            val ok = applyLocked(ProcessFailed(nextSeq(), taskId, gen, giveUp = true)) is Move.Applied
            if (ok) {
                queueMain += line
                persistPendingLocked()
            }
            ok to (ok && limitNoticed.add(error))
        }
        if (!moved) return
        store.appendChat("알림: $line")
        if (tell) host.noticeError(
            folderId, "워커가 사용 한도 때문에 멈췄습니다.\n$error\n기다리지 않으려면 설정의 '워커 모델 설정'에서 다른 AI 로 바꾼 뒤 이어서 하라고 말하세요."
        )
        host.onStateChanged(folderId)
    }

    /**
     * 선택 창이 떠서 멈춘 워커(작업 id → 창 내용)를 대화에 알림. 오케 화면에는 워커의 창이 보이지 않음.
     * 같은 창은 한 번만 알리고, 닫혔다가 다시 뜨면 다시 알림
     */
    suspend fun reportWaitingWorkers(waiting: Map<String, String>) {
        val fresh = lock.withLock {
            waitingNoticed.entries.retainAll { (id, text) -> waiting[id] == text }
            waiting.filter { (id, text) ->
                board.tasks[id]?.state == TaskState.RUNNING && waitingNoticed.put(id, text) != text
            }.map { (id, text) -> "$id(${board.tasks[id]?.title.orEmpty()})" to text }
        }
        for ((name, text) in fresh) {
            host.noticeError(folderId, "워커 $name 의 CLI 에 선택 창이 떠서 멈춰 있습니다: $text\n기다리지 않으려면 이 작업을 취소하라고 말하세요.")
        }
    }

    /** 재시도 대기 (30초 → 2분). 세 번째 실패는 대기 없이 바로 failed */
    private suspend fun scheduleRetry(taskId: String) {
        val attempts = lock.withLock { board.tasks[taskId]?.attempts ?: 0 }
        val delayMs = if (attempts > MAX_ATTEMPTS) 0L
        else workerRetryDelaysMs[(attempts - 1).coerceIn(0, workerRetryDelaysMs.size - 1)]
        scope.launch {
            delay(delayMs)
            val line = "[작업 실패] $taskId: 재시도 한도 초과"
            // 실패 전환과 보고 줄을 한 번에: 그 사이에 실패를 모르는 종합 답이 나가지 않게
            val (moved, failed) = lock.withLock {
                val ok = applyLocked(RetryDue(nextSeq(), taskId)) is Move.Applied
                val isFailed = ok && board.tasks[taskId]?.state == TaskState.FAILED
                if (isFailed) {
                    queueMain += line
                    persistPendingLocked()
                }
                ok to isFailed
            }
            if (moved) {
                if (failed) store.appendChat("알림: $line")
                startWorkers()
                flushLater()
            }
        }
    }

    /** Gate 를 통과한 머지 큐 항목들을 1건씩 직렬로 rebase·머지한다 */
    private suspend fun drainMergeQueue(cwd: String) {
        val runner = mergeRunner ?: return
        mergeDrainLock.withLock {
            while (true) {
                val queueSnap = lock.withLock { board.mergeQueue }
                val head = queueSnap.entries.firstOrNull() ?: break
                activeMergeTaskId = head.taskId
                host.onStateChanged(folderId)
                var rawEv: com.mbta.app.model.orch2.MergeCompleted? = null
                try {
                    rawEv = runner.processNext(cwd, queueSnap, nextSeq = { 0L }).second
                } finally {
                    activeMergeTaskId = null
                    if (rawEv == null) host.onStateChanged(folderId)
                }
                if (rawEv == null) break
                val outcome = lock.withLock {
                    val ev = rawEv.copy(seq = nextSeq())
                    val applied = applyLocked(ev) is Move.Applied
                    val rep = pendingReports.remove(ev.taskId)
                    if (applied && ev.conflictKind == MergeConflictKind.SEMANTIC) {
                        appendInboxLocked(ev.taskId, "[머지 반려] ${ev.detail}")
                    }
                    Triple(applied, ev, rep)
                }
                val (applied, ev, rep) = outcome
                if (!applied) {
                    host.onStateChanged(folderId)
                    break
                }
                when (ev.conflictKind) {
                    MergeConflictKind.NONE -> {
                        if (rep != null) reportToMain(ev.taskId, rep)
                        else {
                            queueMainLine("[머지 완료] ${ev.taskId}: ${ev.detail}")
                            flushLater()
                        }
                    }
                    MergeConflictKind.SEMANTIC -> {
                        queueMainLine("[머지 충돌] ${ev.taskId}: ${ev.detail}")
                        scheduleRetry(ev.taskId)
                        flushLater()
                    }
                    MergeConflictKind.MECHANICAL -> Unit
                }
            }
        }
    }

    private suspend fun reportToMain(taskId: String, r: WorkerReport) {
        var note = ""
        if (r.kind == ReportKind.NEED_APPROVAL) {
            lock.withLock {
                val meta = store.meta(taskId) ?: TaskMeta()
                val detail = (listOf(r.summary) + r.outputs.map { "결과 파일: $it" }).joinToString("\n")
                store.writeMeta(taskId, meta.copy(approvalNote = detail))
            }
            if (autoApprove(taskId)) note = " (자동 승인: 앱이 실행 중. 사용자에게 승인을 묻지 말고 approve 를 내지 마라)"
        }
        queueMainLine(reportLine(taskId, r, note))
        flushLater()
    }

    /** 빨간 방패가 켜져 있으면 승인을 기다리는 작업들을 승인 */
    suspend fun autoApprovePending() {
        val waiting = lock.withLock { board.tasks.values.filter { it.state == TaskState.WAITING_APPROVAL }.map { it.id } }
        for (id in waiting) {
            if (autoApprove(id)) {
                queueMainLine("[자동 승인] $id: 앱이 승인 단계를 실행 중. 사용자에게 승인을 묻지 말고 approve 를 내지 마라")
                flushLater()
            }
        }
    }

    /** 방패가 켜져 있고 승인 대기 중이면 사용자 말 없이 승인하고 실행을 띄움. 승인했으면 true */
    private suspend fun autoApprove(taskId: String): Boolean {
        if (!host.autoApprove(folderId)) return false
        val step = lock.withLock {
            val t = board.tasks[taskId] ?: return@withLock null
            val pending = t.pendingStep ?: return@withLock null
            if (t.approvalAttempts >= MAX_AUTO_APPROVALS || t.approvedSteps.size >= MAX_AUTO_APPROVALS) null else pending.takeIf { approveLocked(taskId, it) }
        } ?: return false
        host.notice(folderId, "자동 승인($taskId $step): 빨간 방패가 켜져 있어 바로 실행합니다")
        scope.launch { runApprovedStep(taskId, step) }
        return true
    }

    private fun reportLine(taskId: String, r: WorkerReport, note: String = ""): String {
        val head = when (r.kind) {
            ReportKind.DONE -> "완료"
            ReportKind.NEED_USER -> "질문"
            ReportKind.NEED_APPROVAL -> "승인 필요(단계 ${r.step.orEmpty()})"
        }
        return buildString {
            append("[워커 보고] ").append(taskId).append(' ').append(head).append(note).append(": ").append(r.summary)
            if (r.question.isNotEmpty()) append(" / 질문: ").append(r.question)
            if (r.outputs.isNotEmpty()) append(" / 결과 파일: ").append(r.outputs.joinToString(", "))
            if (r.memorySuggestions.isNotEmpty()) append(" / 메모 후보: ").append(r.memorySuggestions.joinToString(" | "))
            r.changeRequest?.let { cr ->
                append(" / [CHANGE_REQUEST ").append(cr.contractId).append("]: ").append(cr.reason)
            }
        }
    }

    // ------------------------------------------------------------ 답 알림

    private fun writeMainMetaLocked() = store.writeMeta(MAIN_META_KEY, TaskMeta(
        cliSessionId = mainCli, pendingAnswer = pendingAnswer, newConversation = mainNewConversation,
        requests = requests, heldAnswers = heldAnswers, lastMsgId = msgSeq,
        roundInput = roundInput, roundOutput = roundOutput,
    ))

    private fun linkRequestLocked(msgIds: Collection<Long>, taskId: String) {
        val next = requests.linkTask(msgIds, taskId)
        if (next == requests) return
        requests = next
        writeMainMetaLocked()
    }

    // ------------------------------------------------------------ 답 모으기

    /** 기다릴 일이 남았는지: 분류 중인 글, 도는·돌 작업, 승인 단계 실행, 머지. 사용자 답을 기다리는 작업은 세지 않음 */
    private fun workersBusyLocked(): Boolean =
        classifying || approvedRunning.isNotEmpty() || board.mergeQueue.entries.isNotEmpty() ||
            board.tasks.values.any { t ->
                // 끝난 작업도 워커 코루틴이 마무리(보고 줄 넣기)할 때까지는 도는 것으로 봄
                t.state.isWorking() || (t.id in running && (t.state == TaskState.DONE || t.state == TaskState.FAILED))
            }

    /** 지금 메인에게 보낼 줄. 일이 남아 있으면 사용자 글·질문만 보내고 결과 보고는 모아 둠 */
    private fun takeableLocked(): List<String> =
        if (workersBusyLocked()) queueMain.filterNot { isHoldableReport(it) } else queueMain

    /** 보여 줄 답이 정해졌을 때의 기록 (말풍선은 잠금 밖에서 붙임) */
    private fun markShownLocked(say: String, ask: Boolean) {
        recent.add("메인: $say")
        pendingAnswer = say
        pendingAsk = ask
        writeMainMetaLocked()
    }

    /** 장부를 정리하고, 정리한 명령들에 걸린 시간과 토큰을 돌려줌 */
    private fun settleRequestsLocked(): OrchRoundWork {
        val work = OrchRoundWork(roundStart(requests)?.let { clock() - it } ?: 0L, roundInput, roundOutput)
        heldAnswers = emptyList()
        requests = requests.afterAnswer(board.tasks)
        roundInput = 0L
        roundOutput = 0L
        return work
    }

    private fun addRoundTokensLocked(turn: TurnResult) {
        // 답을 모으는 명령이 없으면 어느 답에도 속하지 않으므로 세지 않음
        if (roundStart(requests) == null) return
        roundInput += turn.inputTokens
        roundOutput += turn.outputTokens
        writeMainMetaLocked()
    }

    /** 답을 모으는 명령들의 진행: 걸린 시간과, 끝난 턴이 만든 토큰. 모으는 명령이 없으면 null (잠금 없이 읽음) */
    fun roundWork(): WorkStat? = roundStart(requests)?.let { WorkStat((clock() - it).coerceAtLeast(0L), roundOutput) }

    /** 지금 도는 작업 id (잠금 없이 읽음) */
    fun runningTaskIds(): List<String> = board.open.filter { it.state == TaskState.RUNNING }.map { it.id }

    /** 화면에 보일 글. [work] 는 모든 일이 끝난 뒤의 답에만 있음 */
    private class Shown(val text: String, val work: OrchRoundWork?)

    /**
     * 메인의 말을 지금 보일지 정함. 모두 끝났으면 보이고 장부를 정리, 질문이면 바로 보임, 그 밖에는 보관.
     * 보일 글을 돌려주고, 보관했거나 할 말이 없으면 null
     */
    private fun settleSayLocked(reply: MainReply, batch: List<String>): Shown? {
        val say = reply.say.trim()
        if (!workersBusyLocked() && queueMain.isEmpty()) {
            val text = say.ifEmpty { heldAnswers.joinToString("\n\n") }
            val work = settleRequestsLocked()
            if (text.isEmpty()) writeMainMetaLocked() else markShownLocked(text, ask = false)
            return if (text.isEmpty()) null else Shown(text, work)
        }
        if (say.isEmpty()) return null
        val asksUser = reply.ask || questionSignalOf(say) != null ||
            batch.any { line -> !isHoldableReport(line) && reportTaskId(line)?.let { board.tasks[it]?.state.isWaiting() } == true }
        if (asksUser) {
            markShownLocked(say, ask = true)
            return Shown(say, null)
        }
        heldAnswers = heldAnswers + say
        writeMainMetaLocked()
        return null
    }

    /** 메인을 다시 부를 줄은 없는데 보관한 답만 남았으면(작업 취소 등) 그대로 보여 줌 */
    private suspend fun releaseHeldAnswers() {
        val shown = lock.withLock {
            if (mainBusy || mainRetryScheduled || mainPausedOnDelay || heldAnswers.isEmpty() || queueMain.isNotEmpty() || workersBusyLocked()) return@withLock null
            val text = heldAnswers.joinToString("\n\n")
            val work = settleRequestsLocked()
            markShownLocked(text, ask = false)
            Shown(text, work)
        } ?: return
        showAnswer(shown)
    }

    private fun showAnswer(shown: Shown) {
        if (shown.work != null) host.appendAnswer(folderId, shown.text, shown.work) else host.appendAssistant(folderId, shown.text)
        store.appendChat("메인: ${shown.text}")
    }

    /**
     * 알리지 않은 답이 있으면 알림. 메인이 처리 중이거나 돌고 있거나 곧 돌 작업(게이트·머지 포함)이 있으면 모두 끝날 때까지 미룸.
     * 답이 질문이거나 새로 대기·실패한 작업이 있으면 미루지 않음
     */
    private suspend fun announceAnswer() {
        val text = lock.withLock {
            if (pendingAnswer.isEmpty()) return@withLock null
            val blocked = board.tasks.values
                .filter { it.state == TaskState.WAITING_USER || it.state == TaskState.WAITING_APPROVAL || it.state == TaskState.FAILED }
                .map { "${it.id}:${it.state}:${it.generation}" }
            val working = mainBusy || mainRetryScheduled || mainPausedOnDelay || queueMain.isNotEmpty() || inflightMain.isNotEmpty() ||
                running.isNotEmpty() || workersBusyLocked()
            if (working && !pendingAsk && announcedBlocked.containsAll(blocked) && questionSignalOf(pendingAnswer) == null) return@withLock null
            announcedBlocked.addAll(blocked)
            pendingAnswer.also {
                pendingAnswer = ""
                pendingAsk = false
                writeMainMetaLocked()
            }
        } ?: return
        host.answerReady(folderId, text)
    }

    // ------------------------------------------------------------ 메인 호출

    private fun flushLater() {
        scope.launch { flushMain() }
    }

    /** 메인 호출은 동시에 하나. 작업이 남아 있으면 결과 보고는 모아 두고, 모두 끝나면 한 묶음으로 보낸다. 호출 중에 들어온 이벤트는 다음 호출에 한꺼번에 간다 */
    private suspend fun flushMain() {
        if (closed) return
        val myJob = coroutineContext[Job]
        val go = lock.withLock {
            if (mainBusy || mainRetryScheduled || takeableLocked().isEmpty()) false else {
                mainBusy = true
                // 지연으로 보류된 묶음도 이번에 함께 보내므로 보류 표시를 지움 (남아 있으면 모아 둔 답이 막힘)
                mainPausedOnDelay = false
                mainPhase = "브리지 전송·응답 대기 중…"
                mainJob = myJob
                settlingJob = myJob
                true
            }
        }
        if (!go) {
            releaseHeldAnswers()
            announceAnswer()
            return
        }
        try {
            runMainBatches(myJob)
        } finally {
            // 완료 알림까지 끝난 뒤에 대기열을 풂. 전체 취소나 다음 호출이 이미 이어받았으면 그쪽에 맡김
            if (settlingJob === myJob) {
                settlingJob = null
                host.onStateChanged(folderId)
            }
        }
    }

    private suspend fun runMainBatches(myJob: Job?) {
        host.onStateChanged(folderId)
        try {
            while (true) {
                val (batch, cancelGen) = lock.withLock {
                    val take = takeableLocked()
                    if (take.isEmpty()) null else {
                        queueMain = if (take.size == queueMain.size) emptyList() else queueMain.filter { isHoldableReport(it) }
                        inflightMain = take
                        take to mainCancelGen
                    }
                } ?: break
                val ok = mainOnce(batch, depth = 0, cancelGen = cancelGen)
                if (ok) lock.withLock {
                    if (mainCancelGen == cancelGen) {
                        inflightMain = emptyList()
                        persistPendingLocked()
                    }
                }
                if (!ok) break
            }
        } finally {
            val again = withContext(NonCancellable) {
                lock.withLock {
                    if (mainJob === myJob) {
                        mainJob = null
                        mainBusy = false
                        mainPhase = ""
                    }
                    // 실패 뒤 늦춘 재시도나 앱 복귀 대기 중이면 여기서 곧바로 다시 부르지 않음
                    !mainBusy && !mainRetryScheduled && !mainPausedOnDelay && takeableLocked().isNotEmpty()
                }
            }
            host.onStateChanged(folderId)
            if (again) flushLater()
        }
        // 메인 액션(start_task·approve 등)으로 생긴 queued 작업을 실행 슬롯에 올린다
        startWorkers()
        releaseHeldAnswers()
        announceAnswer()
    }

    private suspend fun isMainCancelled(cancelGen: Long): Boolean = lock.withLock { mainCancelGen != cancelGen }

    /** 메인 호출 한 번. true 면 다음 묶음을 계속, false 면 오류로 묶음을 되돌리고 나중에 다시 */
    private suspend fun mainOnce(batch: List<String>, depth: Int, cancelGen: Long): Boolean {
        if (isMainCancelled(cancelGen)) return false
        mainPhase = "브리지 전송·응답 대기 중…"
        host.onStateChanged(folderId)
        val rotate = lock.withLock { shouldRotate(mainCalls, mainLastInput) }
        // 메인에게만 보이는 안내 (묶음에 넣지 않으므로 저장·재시도·승인 판정에는 쓰이지 않음)
        val note = lock.withLock {
            if (workersBusyLocked()) busyNote(board.tasks.values) else summaryNote(requests, heldAnswers, board.tasks)
        }
        val withNote = batch + listOfNotNull(note)
        val lines = if (rotate) listOf("[교체 예고] 메모리에 남길 것이 있으면 memory_write 로 적으세요.") + withNote else withNote
        val (prompt, cli, startNew) = lock.withLock {
            Triple(buildMainPrompt(lines, store.memory(), board.tasks.values.toList(), recent.toList(), fresh = mainCli.isBlank()), mainCli, mainNewConversation)
        }
        val first = main.turn(prompt, cli, startNew)
        lock.withLock { if (mainCancelGen == cancelGen) addRoundTokensLocked(first) }
        if (isMainCancelled(cancelGen)) return false
        first.error?.let { return holdMainBatch(batch, it, cancelGen) }
        var res = first
        var reply = parseMainReply(first.text)
        if (reply == null) {
            // 형식이 깨졌으면 한 번 더 요청
            val (again, c2) = lock.withLock {
                buildMainPrompt(listOf("[형식 오류] ${diagnoseMainReply(first.text)}. JSON 객체 하나로만 다시 답하라.") + withNote, store.memory(), board.tasks.values.toList(), recent.toList(), fresh = false) to mainCli
            }
            res = main.turn(again, c2)
            lock.withLock { if (mainCancelGen == cancelGen) addRoundTokensLocked(res) }
            if (isMainCancelled(cancelGen)) return false
            // 재요청도 통신 오류면 첫 호출과 같이 묶음을 보류 (사용자 글을 버리지 않음)
            res.error?.let { return holdMainBatch(batch, it, cancelGen) }
            reply = parseMainReply(res.text)
        }
        val stillValid = lock.withLock {
            if (mainCancelGen != cancelGen) return@withLock false
            mainErrors = 0
            configErrorNoticed = false
            delayWaitCount.set(0)
            mainCalls += 1
            mainLastInput = res.inputTokens
            mainNewConversation = false
            // 보낸 ID 와 다르면 CLI 가 이어 가지 못하고 새로 시작한 것: 다음 입력에 메모리·최근 대화를 다시 붙임
            if (res.cliSessionId.isNotBlank()) mainCli = if (cli.isNotBlank() && res.cliSessionId != cli) "" else res.cliSessionId
            if (rotate) {
                mainNewConversation = true
                mainCalls = 0
                mainLastInput = 0L
                mainCli = ""
            }
            writeMainMetaLocked()
            true
        }
        if (!stillValid) return false
        res.conversationUrl?.let { host.saveMainWebUrl(folderId, it) }
        val parsed = reply
        if (parsed == null) {
            host.noticeError(folderId, "메인 답 형식 오류 — 이 묶음은 건너뜀")
            return true
        }
        // 승인은 사용자 글이 든 묶음에서만 인정 (워커 보고 같은 앱 안 글만으로는 위험한 단계를 실행하지 않음)
        val userInBatch = batch.any { it.startsWith("[사용자]") }
        val outcome = lock.withLock {
            if (mainCancelGen != cancelGen) null else executeMainReplyLocked(parsed, userInBatch, batch.mapNotNull { userMsgId(it) })
        } ?: return false
        return when (outcome) {
            is MainOutcome.Rejected -> {
                // 거부된 액션이 있으면 말은 보이지 않고, 거부 알림으로 한 번만 다시 부른다
                if (depth == 0) mainOnce(listOf(rejectionNotice(outcome.rejections)) + batch, depth = 1, cancelGen = cancelGen)
                else {
                    host.noticeError(folderId, "메인 액션 거부 — 이 묶음은 건너뜀")
                    true
                }
            }
            is MainOutcome.Done -> {
                // 실행 중이던 작업을 취소했으면 브리지에서 도는 실행도 멈춤 (보고는 상태 전이가 받지 않음)
                for (taskId in outcome.cancelled) scope.launch { worker.cancel(taskId) }
                // 승인한 단계는 메인을 붙잡지 않고 따로 실행 (빌드처럼 오래 걸릴 수 있음). 끝나면 결과를 사용자에게 알리고 워커를 다시 띄움
                for ((taskId, step) in outcome.approved) scope.launch { runApprovedStep(taskId, step) }
                val (shown, held) = lock.withLock {
                    if (mainCancelGen != cancelGen) return@withLock null to false
                    val before = heldAnswers.size
                    settleSayLocked(parsed, batch) to (heldAnswers.size > before)
                }
                if (shown != null) showAnswer(shown)
                if (userInBatch) receiptOf(outcome, parsed, held)?.let { host.notice(folderId, it) }
                true
            }
        }
    }

    /** 사용자 글을 받은 메인이 한 배분을 한 줄로 알림. 바로 답했으면 null */
    private fun receiptOf(done: MainOutcome.Done, reply: MainReply, held: Boolean): String? {
        val sent = reply.actions.filterIsInstance<MainAction.SendToTask>().map { it.taskId }.distinct()
        return when {
            done.started.isNotEmpty() -> "접수: 작업 ${done.started.size}개 시작 (${done.started.joinToString(", ")})"
            sent.isNotEmpty() -> "접수: ${sent.joinToString(", ")} 에 전달"
            held -> "접수: 진행 중인 작업이 끝나면 함께 답합니다"
            else -> null
        }
    }

    /** 메인 호출 실패: 묶음을 되돌려 두고 나중에 다시. 설정 오류는 한 번 알림. 늘 false */
    private suspend fun holdMainBatch(batch: List<String>, error: String, cancelGen: Long): Boolean {
        if (isTransientDelayError(error)) {
            // 응답 지연은 오류 사유·알림으로 기록하지 않고 묶음을 보존한 채 앱을 열면(onAppResume) 다시 시도
            val held = lock.withLock {
                if (mainCancelGen != cancelGen) return@withLock false
                queueMain = batch + queueMain
                inflightMain = emptyList()
                mainPausedOnDelay = true
                true
            }
            if (!held) return false
            host.onStateChanged(folderId)
            scheduleDelayResume()
            return false
        }
        var notify = false
        val errors = lock.withLock {
            if (mainCancelGen != cancelGen) return@withLock -1
            mainErrors += 1
            queueMain = batch + queueMain
            inflightMain = emptyList()
            mainRetryScheduled = true
            if (isConfigError(error) && !configErrorNoticed) {
                configErrorNoticed = true
                notify = true
            }
            mainErrors
        }
        if (errors < 0) return false
        if (notify) host.noticeError(folderId, "메인 설정 오류: ${error.take(300)} — 설정을 확인해 주세요 (보낸 글은 보관됨)")
        val d = mainRetryDelaysMs[(errors - 1).coerceIn(0, mainRetryDelaysMs.size - 1)]
        mainRetryJob = scope.launch {
            delay(d)
            lock.withLock {
                mainRetryScheduled = false
                mainRetryJob = null
            }
            flushMain()
        }
        return false
    }

    /** 액션 검증과 실행을 한 번에 (잠금 안에서 접근 중간에 다른 배분이 끼지 않게) */
    private fun executeMainReplyLocked(reply: MainReply, userInBatch: Boolean, userMsgs: List<Long>): MainOutcome {
        if (reply.parseErrors.isNotEmpty()) return MainOutcome.Rejected(reply.parseErrors)
        val idMap = HashMap<Int, String>()
        var k = 0
        reply.actions.forEachIndexed { i, a ->
            if (a is MainAction.StartTask) {
                k += 1
                idMap[i] = "t${taskSeq + k}"
            }
        }
        val rejections = validateBatch(board.tasks, reply.actions) { idMap[it] ?: "t?" } +
            if (userInBatch) emptyList() else reply.actions.mapIndexedNotNull { i, act ->
                if (act is MainAction.Approve) Rejection(i, "이번 묶음에 사용자 글이 없어 승인할 수 없음 (승인은 사용자가 말한 뒤에만)") else null
            }
        if (rejections.isNotEmpty()) return MainOutcome.Rejected(rejections)
        taskSeq += k
        val approvedSteps = ArrayList<Pair<String, String>>()
        val cancelled = ArrayList<String>()
        val started = ArrayList<String>()
        val batchStartCount = reply.actions.count { it is MainAction.StartTask }
        reply.actions.forEachIndexed { i, a ->
            when (a) {
                is MainAction.StartTask -> {
                    val id = idMap[i] ?: return@forEachIndexed
                    val src = a.srcMsgIds.mapNotNull { msgText[it] }
                    val lines = src + listOfNotNull(a.note.trim().takeIf { it.isNotEmpty() })
                    if (addTaskLocked(id, a.title.trim(), lines)) {
                        started += id
                        linkRequestLocked(a.srcMsgIds, id)
                        val spec = WorkSpec(id, a.scopeGlobs, a.sharedResources)
                        val overlapsExisting = workSpecs.values.any { existing ->
                            existing.taskId != id && board.tasks[existing.taskId]?.isOpen == true && LaneScheduler.conflicts(existing, spec)
                        }
                        workSpecs[id] = spec
                        if (a.role.isNotBlank()) taskRoles[id] = a.role
                        val existingMeta = store.meta(id) ?: TaskMeta()
                        store.writeMeta(
                            id,
                            existingMeta.copy(
                                scopeGlobs = a.scopeGlobs,
                                sharedResources = a.sharedResources,
                                role = a.role,
                            ),
                        )
                        val track = decideTrack(
                            TrackInput(
                                estimatedFiles = a.estimatedFiles,
                                touchesSharedContract = a.contractId != null,
                                workerCount = batchStartCount,
                                hasOverlappingScope = overlapsExisting,
                                usesSharedResource = a.sharedResources.isNotEmpty(),
                            ),
                        )
                        applyLocked(TrackSelected(nextSeq(), id, track))
                        if (a.contractId != null && a.contractHash != null) {
                            applyLocked(ContractFrozen(nextSeq(), id, a.contractId, a.contractHash, setOf(id)))
                        }
                    }
                }
                is MainAction.SendToTask -> if (appendInboxLocked(a.taskId, a.text.trim())) linkRequestLocked(userMsgs, a.taskId)
                is MainAction.Approve -> {
                    if (approveLocked(a.taskId, a.stepId)) {
                        approvedSteps += a.taskId to a.stepId
                        linkRequestLocked(userMsgs, a.taskId)
                    }
                }
                is MainAction.CancelTask -> {
                    val wasRunning = board.tasks[a.taskId]?.state == TaskState.RUNNING
                    if (applyLocked(Cancel(nextSeq(), a.taskId)) is Move.Applied) {
                        workSpecs.remove(a.taskId)
                        taskRoles.remove(a.taskId)
                        pendingReports.remove(a.taskId)
                        if (wasRunning) cancelled += a.taskId
                    }
                }
                is MainAction.CloseTask -> {
                    if (applyLocked(Close(nextSeq(), a.taskId)) is Move.Applied) {
                        workSpecs.remove(a.taskId)
                        taskRoles.remove(a.taskId)
                        pendingReports.remove(a.taskId)
                    }
                }
                is MainAction.MemoryWrite -> {
                    val t = a.text.trim()
                    store.writeMemory(if (a.op == "replace") t else (store.memory().trimEnd() + "\n" + t).trimStart())
                }
            }
        }
        return MainOutcome.Done(approvedSteps, cancelled, started)
    }

    private fun approveLocked(taskId: String, step: String): Boolean {
        if (transition(board.tasks[taskId], Approve(0L, taskId, step)) !is Move.Applied) return false
        store.appendInbox(taskId, "승인됨 $step: 앱이 이 단계를 실행하는 중이다. 결과가 다음 줄로 오면 그에 맞춰 나머지를 이어 가라.")
        val applied = applyLocked(Approve(nextSeq(), taskId, step)) is Move.Applied
        if (applied) approvedRunning += taskId
        return applied
    }

    /** 승인된 단계 하나를 [approved] 로 실행하고, 결과를 작업 inbox 와 사용자 알림에 남긴 뒤 워커를 다시 띄움 */
    private suspend fun runApprovedStep(taskId: String, step: String) {
        var result = "승인됨($taskId $step): 실행하지 못함"
        try {
            result = try {
                approved.runWithNote(taskId, step, store.meta(taskId)?.approvalNote.orEmpty())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "승인됨($taskId $step): 실행 중 오류 (${e.javaClass.simpleName})"
            }
            lock.withLock { appendInboxLocked(taskId, result) }
        } finally {
            withContext(NonCancellable) { lock.withLock { approvedRunning -= taskId } }
        }
        host.notice(folderId, result)
        startWorkers()
        flushLater()
        // 이어 할 일이 없으면 다른 알림이 없으므로 끝났음을 여기서 알림
        host.onStateChanged(folderId)
    }

    // ------------------------------------------------------------ 저장과 상태 (잠금 안에서만 호출)

    private fun addTaskLocked(id: String, title: String, lines: List<String>): Boolean {
        if (applyLocked(Start(nextSeq(), id, title)) !is Move.Applied) return false
        lines.forEach { appendInboxLocked(id, it) }
        return true
    }

    /** 먼저 전이를 확인하고, 되면 저장소에 쓰고 이벤트를 적용한다 (파일과 상태가 어긋나지 않게) */
    private fun appendInboxLocked(id: String, text: String): Boolean {
        if (transition(board.tasks[id], InboxAppended(0L, id)) !is Move.Applied) return false
        store.appendInbox(id, text)
        return applyLocked(InboxAppended(nextSeq(), id)) is Move.Applied
    }

    private fun applyLocked(ev: OrchEvent): Move {
        val m = transition(board.tasks[ev.taskId], ev)
        if (m is Move.Applied) {
            store.appendEvent(ev)
            board = replay(listOf(ev), from = board).board
            host.onStateChanged(folderId)
        }
        return m
    }

    private fun nextSeq(): Long {
        seq += 1
        return seq
    }

    private fun openTasksLocked(): List<OpenTask> =
        board.tasks.values.filter { it.isOpen }.map { OpenTask(it.id, it.state, it.title) }

    private fun persistPendingLocked() = store.writePendingMain(inflightMain + queueMain)

    private suspend fun queueMainLine(line: String) {
        lock.withLock {
            queueMain += line
            persistPendingLocked()
        }
        store.appendChat("알림: $line")
    }

    /** S2 상단 보드 및 상세 시트용 구조화 스냅샷 (잠금 없이 현재 불변 board를 읽음) */
    fun uiBoardSnapshot(): OrchV2BoardSnapshot = buildUiBoardSnapshot(
        board, activeMergeTaskId, mainCalls, mainErrors, mainBusy, intakeBusy, mainPhase, intakePhase, requests,
    )

    /** 사용자가 보드 상세 시트에서 완료·대기·실패 작업을 직접 닫음 */
    fun userCloseTask(taskId: String) {
        scope.launch {
            val (moved, shouldCancelBridge) = lock.withLock {
                val t = board.tasks[taskId] ?: return@withLock (false to false)
                val wasRunning = t.state == TaskState.RUNNING
                val applied = if (t.state == TaskState.WAITING_USER || t.state == TaskState.DONE || t.state == TaskState.FAILED) {
                    applyLocked(Close(nextSeq(), taskId)) is Move.Applied
                } else if (t.isOpen) {
                    applyLocked(Cancel(nextSeq(), taskId)) is Move.Applied
                } else {
                    false
                }
                if (applied) {
                    pausedOnDelayTasks.remove(taskId)
                    workSpecs.remove(taskId)
                    taskRoles.remove(taskId)
                    pendingReports.remove(taskId)
                }
                applied to (applied && wasRunning)
            }
            if (shouldCancelBridge) runCatching { worker.cancel(taskId) }
            if (moved) {
                startWorkers()
                flushLater()
                announceAnswer()
            }
        }
    }

    /** 사용자가 보드 상세 시트에서 작업을 직접 취소하고 브리지 실행을 중지 */
    fun userCancelTask(taskId: String) {
        scope.launch {
            val cancelled = lock.withLock {
                val applied = applyLocked(Cancel(nextSeq(), taskId)) is Move.Applied
                if (applied) {
                    pausedOnDelayTasks.remove(taskId)
                    workSpecs.remove(taskId)
                    taskRoles.remove(taskId)
                    pendingReports.remove(taskId)
                }
                applied
            }
            if (cancelled) {
                runCatching { worker.cancel(taskId) }
                startWorkers()
                flushLater()
                announceAnswer()
            }
        }
    }

    /** 진행 중인 메인·라우터 대기와 모든 열린 워커 작업을 한꺼번에 취소 */
    fun userCancelAll() {
        cancelling.incrementAndGet()
        scope.launch {
            try {
                cancelAllNow()
            } finally {
                cancelling.decrementAndGet()
                host.onStateChanged(folderId)
            }
        }
    }

    /** 세션 삭제의 시작: 이때부터 새 일을 시작하지 않음. 도는 일의 취소와 정리는 [closeAndSettle] */
    fun close() {
        closed = true
    }

    /**
     * 모두 취소하고 접수·복원·워커가 끝나기를 기다린 뒤 저장소를 닫는다. 멈추지 않는 실행은 정한 시간까지만 기다린다.
     * 돌아온 뒤에는 늦게 끝난 실행이 있어도 기록을 쓰지 않으므로 폴더를 지워도 된다
     */
    suspend fun closeAndSettle() {
        close()
        cancelling.incrementAndGet()
        try {
            cancelAllNow()
            // 앞서 누른 전체 취소, 접수·복원 중인 것이 끝나기를 기다림
            withTimeoutOrNull(CANCEL_SETTLE_MS) {
                while (cancelling.get() > 1) delay(SETTLE_POLL_MS)
                intake.withLock { }
            }
            // 복원 도중에 되살아난 작업이 있으면 그것도 취소
            if (lock.withLock { board.open.isNotEmpty() || queueMain.isNotEmpty() }) cancelAllNow()
            withTimeoutOrNull(CANCEL_SETTLE_MS) {
                while (lock.withLock { running.isNotEmpty() || approvedRunning.isNotEmpty() }) delay(SETTLE_POLL_MS)
            }
        } finally {
            store.close()
            cancelling.decrementAndGet()
        }
    }

    private suspend fun cancelAllNow() {
        val plan = lock.withLock {
            val cancelled = ArrayList<String>()
            for (id in board.open.map { it.id }) {
                if (applyLocked(Cancel(nextSeq(), id)) is Move.Applied) {
                    pausedOnDelayTasks.remove(id)
                    workSpecs.remove(id)
                    taskRoles.remove(id)
                    pendingReports.remove(id)
                    cancelled += id
                }
            }
            val wasBusy = mainBusy || intakeBusy || mainRetryScheduled || mainPausedOnDelay ||
                queueMain.isNotEmpty() || inflightMain.isNotEmpty()
            mainCancelGen += 1
            requests = emptyList()
            heldAnswers = emptyList()
            roundInput = 0L
            roundOutput = 0L
            classifying = false
            pendingAsk = false
            queueMain = emptyList()
            inflightMain = emptyList()
            persistPendingLocked()
            pendingAnswer = ""
            writeMainMetaLocked()
            mainPausedOnDelay = false
            mainRetryScheduled = false
            configErrorNoticed = false
            mainRetryJob?.cancel()
            mainRetryJob = null
            delayWaitJob?.cancel()
            delayWaitJob = null
            val oldMain = mainJob
            mainJob = null
            settlingJob = null
            val oldIntake = intakeJob
            intakeJob = null
            mainBusy = false
            mainPhase = ""
            intakeBusy = false
            intakePhase = ""
            CancelPlan(cancelled, wasBusy, oldMain, oldIntake)
        }
        host.onStateChanged(folderId)
        // 코루틴 취소로 PTY 잠금이 먼저 풀리기 전에 브리지 취소(TurnCancels + Ctrl+C)를 먼저 전달한다
        for (id in plan.tasks) runCatching { worker.cancel(id) }
        if (plan.cancelMain) runCatching { main.cancel() }
        plan.oldMainJob?.cancel()
        plan.oldIntakeJob?.cancel()
        // 멈춘 호출의 뒷정리가 끝날 때까지 기다림. 멈추지 않는 호출이 대기열을 계속 막지는 못하게 시간을 정함
        withTimeoutOrNull(CANCEL_SETTLE_MS) {
            plan.oldMainJob?.join()
            plan.oldIntakeJob?.join()
        }
    }

    /** 사용자가 앱을 다시 열었을 때 응답 지연으로 보류된 메인 묶음·워커 작업을 즉시 재시도 */
    fun onAppResume() {
        delayWaitCount.set(0)
        resumeDelayed()
    }

    /** 응답 지연으로 멈춘 것이 남아 있으면 간격을 늘려 가며 다시 시도하는 타이머를 건다 (하나만) */
    private fun scheduleDelayResume() {
        synchronized(delayWaitCount) {
            if (delayWaitJob?.isActive == true) return
            val d = delayWaitsMs[delayWaitCount.getAndIncrement().coerceAtMost(delayWaitsMs.size - 1)]
            delayWaitJob = scope.launch {
                delay(d)
                resumeDelayed()
            }
        }
    }

    /** 응답 지연으로 보류된 메인 묶음·워커를 다시 올린다. 다시 지연이 나면 [scheduleDelayResume] 이 다음 간격으로 이어 건다 */
    private fun resumeDelayed() {
        scope.launch {
            val (retryMain, retryWorkers) = lock.withLock {
                val shouldMain = (mainPausedOnDelay || mainRetryScheduled) && queueMain.isNotEmpty()
                if (shouldMain) {
                    mainPausedOnDelay = false
                    mainRetryScheduled = false
                }
                val workers = pausedOnDelayTasks
                    .filter { id -> board.tasks[id]?.state == TaskState.RUNNING && id !in running }
                    .toList()
                for (id in workers) {
                    pausedOnDelayTasks.remove(id)
                    running += id
                }
                shouldMain to workers
            }
            for (id in retryWorkers) scope.launch { runWorker(id, reattach = true) }
            if (retryMain) flushLater()
        }
    }

    /**
     * 지금 앱이 살아서 해야 할 일이 남았는지: 메인 호출 중·대기열·지연 재시도 대기·돌고 있거나 곧 돌 워커·승인 단계 실행.
     * 사용자 답을 기다리는 작업(waiting_*)이나 끝난 작업은 앱이 할 일이 아니므로 세지 않는다. 잠금 없이 읽는다
     */
    fun isActive(): Boolean =
        mainBusy || intakeBusy || mainRetryScheduled || mainPausedOnDelay ||
            queueMain.isNotEmpty() || inflightMain.isNotEmpty() || heldAnswers.isNotEmpty() || approvedRunning.isNotEmpty() ||
            board.tasks.values.any {
                it.state == TaskState.RUNNING || it.state == TaskState.RETRYING || it.state == TaskState.QUEUED
            }

    /**
     * 할 일이 사용자의 선택을 기다리는 워커에만 막혀 있지 않은지. [waitingCli] 는 선택을 기다리는 CLI 세션 이름.
     * 기다리는 워커가 있으면 그 워커 때문에 모아 둔 보고·답과 줄 선 작업은 진행으로 세지 않는다. 잠금 없이 읽는다
     */
    fun isProgressing(waitingCli: Set<String>): Boolean {
        if (!isActive()) return false
        val (waiting, going) = board.tasks.values.filter { it.state == TaskState.RUNNING }
            .partition { workerSessionId(folderId, it.id) in waitingCli }
        if (waiting.isEmpty() || going.isNotEmpty()) return true
        return mainBusy || intakeBusy || mainRetryScheduled || mainPausedOnDelay || approvedRunning.isNotEmpty() ||
            board.tasks.values.any { it.state == TaskState.RETRYING }
    }

    /**
     * 오케 글을 앱 대기열에 세워 둘지: 복원 전, 전체 취소 중, 메인이 답을 쓰거나 글을 접수하는 중, 곧 메인에게 보낼 줄이 있음.
     * 워커만 도는 것은 세지 않는다. 메인 호출이 실패해 재시도를 기다리는 동안에도 세지 않는다(설정 오류면 끝없이 막히므로).
     * 이 값이 풀릴 때마다 [OrchV2Host.onStateChanged] 가 온다. 잠금 없이 읽는다
     */
    fun isMainBusyForQueue(): Boolean =
        !restored || cancelling.get() > 0 || mainBusy || intakeBusy || settlingJob != null ||
            (!mainRetryScheduled && !mainPausedOnDelay && takeableLocked().isNotEmpty())

    /** UI 상단 상태 줄용 요약 (열린 작업이 없으면 null) */
    fun statusSummary(): String? = buildStatusSummary(board)

    /** 진단용 요약 줄 (adb v2-status 덤프). 잠금 없이 읽는다: 화면 스레드에서 교착하지 않게 */
    fun dumpNow(): List<String> = buildDumpLines(board, activeMergeTaskId, mainCalls, queueMain.size, mainErrors)

    private fun numOf(id: String): Int = taskNumber(id)
}
