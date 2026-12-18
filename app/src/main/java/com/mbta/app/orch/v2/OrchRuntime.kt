package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.Incoming
import com.mbta.app.chat.v2.NeedModelAction
import com.mbta.app.chat.v2.OpenTask
import com.mbta.app.chat.v2.OrchV2BoardSnapshot
import com.mbta.app.chat.v2.OrchV2ContractSnapshot
import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.chat.v2.OrchV2LaneSnapshot
import com.mbta.app.chat.v2.Route
import com.mbta.app.chat.v2.RuleResult
import com.mbta.app.chat.v2.checkBeforeDispatch
import com.mbta.app.chat.v2.classifyByRule
import com.mbta.app.chat.v2.whenNeedModel
import com.mbta.app.data.OrchStore
import com.mbta.app.data.TaskMeta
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** 모델 한 번의 결과 (워커·메인 공통). 실패는 [error] 가 채워짐 */
data class TurnResult(
    val text: String,
    val error: String?,
    val inputTokens: Long,
    val outputTokens: Long,
    val cliSessionId: String,
    val conversationUrl: String? = null,
)

/** 워커 호출 창구. 구현은 AgentGateway (브리지 Claude Code). 시험은 가짜로 바꾼다 */
interface OrchWorkerPort {
    /** [taskId] 는 브리지에서 이 작업을 가리키는 세션 이름(진행 표시·중지)에 쓴다 */
    suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult
    /** 트랙·역할 컨텍스트를 함께 넘기는 워커 호출 (기본 구현은 [turn] 위임해 기존 테스트 호환) */
    suspend fun turnWithContext(
        taskId: String,
        prompt: String,
        meta: TaskMeta,
        reattach: Boolean,
        trackName: String,
        role: String,
    ): TurnResult = turn(taskId, prompt, meta, reattach)
    /** 돌고 있는 이 작업의 브리지 실행을 멈춤 (메인이 작업을 취소했을 때) */
    suspend fun cancel(taskId: String) {}
}

/** 워커 작업 하나의 브리지 세션 이름 (작업마다 늘 같음: 진행 표시·중지를 이 이름으로 함) */
fun workerSessionId(taskId: String): String = "orch2-$taskId"

/** 메인 호출 창구. 구현은 폴더 메인이 쓰는 연결 그대로 */
interface OrchMainPort {
    suspend fun turn(prompt: String, cliSessionId: String): TurnResult
    /** 진행 중인 메인 브리지·웹 호출을 중지 (사용자 취소 시) */
    suspend fun cancel() {}
}

/** 승인된 위험 단계를 앱이 실행하는 창구. 실제 구현은 OrchV2Engine 의 `GatewayApprovedRunner`, 기본값은 실행하지 않음 (아래 [DisabledApprovedCommandRunner]) */
interface ApprovedCommandRunner {
    /** 사용자에게 보일 결과 글(고정 문구) */
    suspend fun run(taskId: String, step: String): String
}

/**
 * 시험용 기본 구현: 실행하지 않고 사용자가 직접 실행하라는 안내만 한다.
 */
object DisabledApprovedCommandRunner : ApprovedCommandRunner {
    override suspend fun run(taskId: String, step: String): String =
        "승인됨($taskId $step): 자동 실행이 꺼져 있어 사용자가 직접 실행해야 합니다"
}

/** 동시에 도는 워커 최대 수 (설정 상수) */
const val MAX_WORKERS = 3

/** 메인 세션의 메타 파일 키 (작업 id 와 겹치지 않는 이름) */
const val MAIN_META_KEY = "_main"

/**
 * 오케 v2 런타임 (한 폴더). 상태 변경은 [lock] 안에서 S2 전이 함수로만 하고, 모든 적용 이벤트를 저장소에 먼저 기록한다.
 * 사용자 메시지 배분은 [intake] 로 한 줄씩(msg_id 순서) 하고, 메인 호출과 워커 실행은 그 밖의 코루틴에서 돈다.
 */
class OrchRuntime(
    private val folderId: String,
    private val store: OrchStore,
    private val worker: OrchWorkerPort,
    private val main: OrchMainPort,
    private val router: Router,
    private val host: OrchV2Host,
    private val scope: CoroutineScope,
    private val workDirOf: (String) -> String,
    private val approved: ApprovedCommandRunner = DisabledApprovedCommandRunner,
    private val workerRetryDelaysMs: LongArray = longArrayOf(30_000L, 120_000L),
    private val mainRetryDelaysMs: LongArray = longArrayOf(30_000L, 120_000L, 300_000L),
    private val maxWorkers: Int = MAX_WORKERS,
    private val buildSlots: Int = 2,
    private val mechanicalGate: MechanicalGate? = null,
    private val mergeRunner: SerialMergeRunner? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Mutex()
    private val intake = Mutex()
    private val mergeDrainLock = Mutex()

    @Volatile private var board = TaskBoard()
    @Volatile private var activeMergeTaskId: String? = null
    private var seq = 0L
    private var msgSeq = 0L
    private var taskSeq = 0
    private val queueMain = ArrayList<String>()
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
    private var mainCalls = 0
    private var mainLastInput = 0L
    private var mainCli = ""
    private var started = false
    /** 메인 호출이 실패해 늦춰 둔 재시도가 있음: 그때까지 메인을 다시 부르지 않음 (실패를 곧바로 되풀이해 사용량을 태우지 않게) */
    private var mainRetryScheduled = false
    /** 일시 응답 지연으로 앱 복귀(onAppResume)를 기다리며 보류 중인 메인 묶음이 있는지 */
    private var mainPausedOnDelay = false
    private var reqSeq = 0L

    private class Plan(val gen: Int, val meta: TaskMeta, val prompt: String)

    private sealed interface GateOutcome {
        object Skip : GateOutcome
        object ReportNow : GateOutcome
        object DrainMerge : GateOutcome
        data class GateFailed(val detail: String) : GateOutcome
    }

    private sealed interface MainOutcome {
        data class Rejected(val rejections: List<Rejection>) : MainOutcome
        /** [cancelled]: 실행 중이던 작업 중 이번에 취소된 것 (브리지 실행도 멈춤) */
        data class Done(val approved: List<Pair<String, String>>, val cancelled: List<String> = emptyList()) : MainOutcome
    }

    // ------------------------------------------------------------ 시작 (재생 복구)

    suspend fun start() = intake.withLock { startLocked() }

    /** 저장소 이벤트를 재생해 상태를 되살린다. 실행 중이던 작업은 이어받기를 시도하고, 안 되면 재시도 경로 */
    private suspend fun startLocked() {
        if (started) return
        started = true
        val events = store.events()
        val r = replay(events)
        lock.withLock {
            board = r.board
            seq = maxOf(r.board.lastSeq, events.maxOfOrNull { it.seq } ?: 0L)
            taskSeq = board.tasks.keys.maxOfOrNull { numOf(it) } ?: 0
            mainCli = store.meta(MAIN_META_KEY)?.cliSessionId.orEmpty()
            recent.addAll(store.recentChat(20))
            // 앱이 꺼지기 전에 메인에게 가지 못했거나 답을 받지 못한 줄을 대기열로 되살린다
            queueMain.addAll(store.pendingMain())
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
        if (lock.withLock { queueMain.isNotEmpty() }) flushLater()
    }

    // ------------------------------------------------------------ 사용자 메시지 배분

    /** 사용자 메시지 한 건: 규칙 → (메인이 바쁠 때만) 라우터 → 배분. 메인을 기다리지 않는다 */
    suspend fun onUserMessage(textRaw: String) = intake.withLock {
        startLocked()
        val text = textRaw.trim()
        if (text.isEmpty()) return@withLock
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
                msgSeq
            }
            store.appendChat("사용자: $text")
            val open = lock.withLock { openTasksLocked() }
            val (route, taskId) = decide(text, msgId, open)
            val checked = checkBeforeDispatch(route, taskId, lock.withLock { openTasksLocked() })
            dispatch(checked, taskId, msgId, text)
        } finally {
            if (intakeJob === myJob) intakeJob = null
            intakeBusy = false
            intakePhase = ""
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
            Route.NEW -> newTask(text)
            Route.FOLLOW -> {
                val ok = taskId != null && lock.withLock { appendInboxLocked(taskId, text) }
                if (!ok) queueMainLine("[사용자] #$msgId: $text")
            }
            // 맺음말은 말풍선만 남기고 아무 작업에도 가지 않는다
            Route.ACK -> Unit
            Route.CHAT, Route.UNSURE -> queueMainLine("[사용자] #$msgId: $text")
        }
        startWorkers()
        flushLater()
    }

    private suspend fun newTask(text: String) {
        val title = text.lineSequence().first().trim().take(40)
        val id = lock.withLock {
            taskSeq += 1
            "t$taskSeq"
        }
        val ok = lock.withLock { addTaskLocked(id, title, listOf(text)) }
        if (ok) host.notice(folderId, "작업 시작됨: $id")
    }

    // ------------------------------------------------------------ 워커 실행

    /** LaneScheduler로 파일·공유자원 충돌이 없는 큐 작업만 골라 워커 코루틴을 띄운다 */
    private suspend fun startWorkers() {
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
            var turn = worker.turnWithContext(taskId, plan.prompt, plan.meta, reattach, trackName, role)
            var meta = plan.meta.copy(cliSessionId = turn.cliSessionId.ifBlank { plan.meta.cliSessionId })
            store.writeMeta(taskId, meta)
            // 이번 사용으로 예산 상한에 닿아 실패로 끝났으면 보고·실패 처리는 받아들여지지 않으므로 여기서 끝냄 (메인에는 알림)
            if (spend(taskId, plan.gen, turn)) return
            if (turn.error != null) {
                if (isTransientDelayError(turn.error)) {
                    // 응답 지연·일시 연결 끊김은 오류 사유로 처리하지 않고 앱을 다시 열면(onAppResume) 재시도
                    lock.withLock {
                        if (board.tasks[taskId]?.state == TaskState.RUNNING) {
                            pausedOnDelayTasks += taskId
                        }
                    }
                    host.onStateChanged(folderId)
                    return
                }
                failTask(taskId, plan.gen, "워커 실행 오류")
                return
            }
            var report = parseWorkerReport(turn.text)
            if (report == null) {
                // 보고 형식이 깨졌으면 같은 세션에 한 번 더 요청. 새 턴이므로 새 요청 id (같은 id 면 브리지가 중복으로 보고 첫 답을 돌려줌)
                meta = lock.withLock { meta.copy(requestId = newRequestIdLocked(taskId, plan.gen)) }
                store.writeMeta(taskId, meta)
                turn = worker.turnWithContext(taskId, buildWorkerFormatRetryPrompt(), meta, reattach = false, trackName = trackName, role = role)
                meta = meta.copy(cliSessionId = turn.cliSessionId.ifBlank { meta.cliSessionId })
                store.writeMeta(taskId, meta)
                if (spend(taskId, plan.gen, turn)) return
                if (turn.error == null) report = parseWorkerReport(turn.text)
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
                    queueMainLine("[게이트 실패] $taskId: ${finalOutcome.detail}")
                    scheduleRetry(taskId)
                    flushLater()
                }
                GateOutcome.Skip -> Unit
            }
        } finally {
            lock.withLock { running -= taskId }
            startWorkers()
        }
    }

    /** 턴 준비: 상태 확인, 예산 확인, 안 읽은 줄 표시(cursor), 브리프 또는 재개 글 조립. 시작할 수 없으면 null */
    private fun prepareTurnLocked(taskId: String, reattach: Boolean): Plan? {
        val t = board.tasks[taskId] ?: return null
        if (t.state != TaskState.RUNNING) return null
        if (t.spentTokens >= t.budgetTokens) {
            applyLocked(Spend(nextSeq(), taskId, t.generation, 0L))
            return null
        }
        val lines = store.inbox(taskId).take(t.inboxLines)
        val unread = lines.drop(t.cursor)
        if (lines.size > t.cursor) applyLocked(InboxRead(nextSeq(), taskId, lines.size))
        val old = store.meta(taskId)
        val spec = workSpecs[taskId]
        val role = taskRoles[taskId].orEmpty()
        val meta = if (reattach && old != null) old else TaskMeta(
            cliSessionId = old?.cliSessionId.orEmpty(),
            requestId = newRequestIdLocked(taskId, t.generation),
            cwd = workDirOf(taskId),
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
            buildWorkerResumePrompt(unread)
        }
        return Plan(t.generation, meta, prompt)
    }

    /** 턴마다 새 요청 id (같은 밀리초에 두 턴이 나도 겹치지 않게 순번을 붙임) */
    private fun newRequestIdLocked(taskId: String, gen: Int): String {
        reqSeq += 1
        return "orch2-$taskId-$gen-${clock()}-$reqSeq"
    }

    /** 사용량을 적음. 이번 사용으로 예산 상한에 닿아 작업이 실패로 끝났으면 메인에 알리고 true */
    private suspend fun spend(taskId: String, gen: Int, turn: TurnResult): Boolean {
        val exhausted = lock.withLock {
            applyLocked(Spend(nextSeq(), taskId, gen, turn.inputTokens + turn.outputTokens)) is Move.Applied &&
                board.tasks[taskId]?.state == TaskState.FAILED
        }
        if (exhausted) notifyBudgetFailed(taskId)
        return exhausted
    }

    private suspend fun notifyBudgetFailed(taskId: String) {
        queueMainLine("[작업 실패] $taskId: 예산 상한에 닿음")
        flushLater()
    }

    private suspend fun failTask(taskId: String, gen: Int, reason: String) {
        val ok = lock.withLock { applyLocked(ProcessFailed(nextSeq(), taskId, gen)) is Move.Applied }
        if (ok) {
            queueMainLine("[워커 멈춤] $taskId: $reason")
            scheduleRetry(taskId)
        }
    }

    /** 재시도 대기 (30초 → 2분). 세 번째 실패는 대기 없이 바로 failed */
    private suspend fun scheduleRetry(taskId: String) {
        val attempts = lock.withLock { board.tasks[taskId]?.attempts ?: 0 }
        val delayMs = if (attempts > MAX_ATTEMPTS) 0L
        else workerRetryDelaysMs[(attempts - 1).coerceIn(0, workerRetryDelaysMs.size - 1)]
        scope.launch {
            delay(delayMs)
            val moved = lock.withLock { applyLocked(RetryDue(nextSeq(), taskId)) is Move.Applied }
            if (moved) {
                val failed = lock.withLock { board.tasks[taskId]?.state == TaskState.FAILED }
                if (failed) queueMainLine("[작업 실패] $taskId: 재시도 한도 초과")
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
        val head = when (r.kind) {
            ReportKind.DONE -> "완료"
            ReportKind.NEED_USER -> "질문"
            ReportKind.NEED_APPROVAL -> "승인 필요(단계 ${r.step.orEmpty()})"
        }
        val body = buildString {
            append("[워커 보고] ").append(taskId).append(' ').append(head).append(": ").append(r.summary)
            if (r.question.isNotEmpty()) append(" / 질문: ").append(r.question)
            if (r.outputs.isNotEmpty()) append(" / 결과 파일: ").append(r.outputs.joinToString(", "))
            if (r.memorySuggestions.isNotEmpty()) append(" / 메모 후보: ").append(r.memorySuggestions.joinToString(" | "))
            r.changeRequest?.let { cr ->
                append(" / [CHANGE_REQUEST ").append(cr.contractId).append("]: ").append(cr.reason)
            }
        }
        queueMainLine(body)
        flushLater()
    }

    // ------------------------------------------------------------ 메인 호출

    private fun flushLater() {
        scope.launch { flushMain() }
    }

    /** 메인 호출은 동시에 하나. 호출 중에 들어온 이벤트는 다음 호출에 한꺼번에 간다 */
    private suspend fun flushMain() {
        val myJob = coroutineContext[Job]
        val go = lock.withLock {
            if (mainBusy || mainRetryScheduled || queueMain.isEmpty()) false else {
                mainBusy = true
                mainPhase = "브리지 전송·응답 대기 중…"
                mainJob = myJob
                true
            }
        }
        if (!go) return
        host.onStateChanged(folderId)
        try {
            while (true) {
                val batch = lock.withLock {
                    if (queueMain.isEmpty()) null else ArrayList(queueMain).also {
                        queueMain.clear()
                        inflightMain = it
                    }
                } ?: break
                val ok = mainOnce(batch, depth = 0)
                if (ok) lock.withLock {
                    inflightMain = emptyList()
                    persistPendingLocked()
                }
                if (!ok) break
            }
        } finally {
            val again = withContext(NonCancellable) {
                lock.withLock {
                    if (mainJob === myJob) mainJob = null
                    mainBusy = false
                    mainPhase = ""
                    // 실패 뒤 늦춘 재시도나 앱 복귀 대기 중이면 여기서 곧바로 다시 부르지 않음
                    queueMain.isNotEmpty() && !mainRetryScheduled && !mainPausedOnDelay
                }
            }
            host.onStateChanged(folderId)
            if (again) flushLater()
        }
        // 메인 액션(start_task·approve 등)으로 생긴 queued 작업을 실행 슬롯에 올린다
        startWorkers()
    }

    /** 메인 호출 한 번. true 면 다음 묶음을 계속, false 면 오류로 묶음을 되돌리고 나중에 다시 */
    private suspend fun mainOnce(batch: List<String>, depth: Int): Boolean {
        mainPhase = "브리지 전송·응답 대기 중…"
        host.onStateChanged(folderId)
        val rotate = lock.withLock { shouldRotate(mainCalls, mainLastInput) }
        val lines = if (rotate) listOf("[교체 예고] 메모리에 남길 것이 있으면 memory_write 로 적으세요.") + batch else batch
        val (prompt, cli) = lock.withLock {
            buildMainPrompt(lines, store.memory(), board.tasks.values.toList(), recent.toList(), fresh = mainCli.isBlank()) to mainCli
        }
        val first = main.turn(prompt, cli)
        if (first.error != null) {
            if (isTransientDelayError(first.error)) {
                // 응답 지연은 오류 사유·알림으로 기록하지 않고 묶음을 보존한 채 앱을 열면(onAppResume) 다시 시도
                lock.withLock {
                    queueMain.addAll(0, batch)
                    inflightMain = emptyList()
                    mainPausedOnDelay = true
                }
                host.onStateChanged(folderId)
                return false
            }
            val errors = lock.withLock {
                mainErrors += 1
                queueMain.addAll(0, batch)
                inflightMain = emptyList()
                mainRetryScheduled = true
                mainErrors
            }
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
        var res = first
        var reply = parseMainReply(first.text)
        if (reply == null) {
            // 형식이 깨졌으면 한 번 더 요청
            val (again, c2) = lock.withLock {
                buildMainPrompt(listOf("[형식 오류] JSON 객체 하나로만 다시 답하라.") + batch, store.memory(), board.tasks.values.toList(), recent.toList(), fresh = false) to mainCli
            }
            res = main.turn(again, c2)
            reply = parseMainReply(res.text)
        }
        lock.withLock {
            mainErrors = 0
            mainCalls += 1
            mainLastInput = res.inputTokens
            if (res.cliSessionId.isNotBlank()) mainCli = res.cliSessionId
            if (rotate) {
                mainCalls = 0
                mainLastInput = 0L
                mainCli = ""
            }
            store.writeMeta(MAIN_META_KEY, TaskMeta(cliSessionId = mainCli))
        }
        res.conversationUrl?.let { host.saveMainWebUrl(folderId, it) }
        val parsed = reply
        if (parsed == null) {
            host.noticeError(folderId, "메인 답 형식 오류 — 이 묶음은 건너뜀")
            return true
        }
        val outcome = lock.withLock { executeMainReplyLocked(parsed) }
        return when (outcome) {
            is MainOutcome.Rejected -> {
                // 거부된 액션이 있으면 말은 보이지 않고, 거부 알림으로 한 번만 다시 부른다
                if (depth == 0) mainOnce(listOf(rejectionNotice(outcome.rejections)) + batch, depth = 1)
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
                if (parsed.say.isNotBlank()) {
                    host.appendAssistant(folderId, parsed.say)
                    lock.withLock { recent.add("메인: ${parsed.say}") }
                    store.appendChat("메인: ${parsed.say}")
                }
                true
            }
        }
    }

    /** 액션 검증과 실행을 한 번에 (잠금 안에서 접근 중간에 다른 배분이 끼지 않게) */
    private fun executeMainReplyLocked(reply: MainReply): MainOutcome {
        if (reply.parseErrors.isNotEmpty()) return MainOutcome.Rejected(reply.parseErrors)
        val idMap = HashMap<Int, String>()
        var k = 0
        reply.actions.forEachIndexed { i, a ->
            if (a is MainAction.StartTask) {
                k += 1
                idMap[i] = "t${taskSeq + k}"
            }
        }
        val rejections = validateBatch(board.tasks, reply.actions) { idMap[it] ?: "t?" }
        if (rejections.isNotEmpty()) return MainOutcome.Rejected(rejections)
        taskSeq += k
        val approvedSteps = ArrayList<Pair<String, String>>()
        val cancelled = ArrayList<String>()
        val batchStartCount = reply.actions.count { it is MainAction.StartTask }
        reply.actions.forEachIndexed { i, a ->
            when (a) {
                is MainAction.StartTask -> {
                    val id = idMap[i] ?: return@forEachIndexed
                    val src = a.srcMsgIds.mapNotNull { msgText[it] }
                    val lines = src + listOfNotNull(a.note.trim().takeIf { it.isNotEmpty() })
                    if (addTaskLocked(id, a.title.trim(), lines)) {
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
                is MainAction.SendToTask -> appendInboxLocked(a.taskId, a.text.trim())
                is MainAction.Approve -> {
                    if (approveLocked(a.taskId, a.stepId)) approvedSteps += a.taskId to a.stepId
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
        return MainOutcome.Done(approvedSteps, cancelled)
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
                approved.run(taskId, step)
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
    fun uiBoardSnapshot(): OrchV2BoardSnapshot {
        val snap = board
        val open = snap.open.sortedBy { numOf(it.id) }
        val activeMerge = activeMergeTaskId ?: snap.mergeQueue.activeTaskId
        val isFull = open.any { it.track == com.mbta.app.model.orch2.OrchTrack.FULL } ||
            open.size > 1 ||
            snap.contracts.contracts.isNotEmpty()
        val lanes = open.map { t ->
            OrchV2LaneSnapshot(
                id = t.id,
                title = t.title,
                stateName = t.state.name,
                trackName = t.track.name,
                generation = t.generation,
                attempts = t.attempts,
                maxAttempts = MAX_ATTEMPTS,
                spentTokens = t.spentTokens,
                budgetTokens = t.budgetTokens,
                unreadInbox = t.unread,
                contractId = t.contractId,
                contractHash = t.contractHash,
                pendingStep = t.pendingStep,
                isMerging = activeMerge == t.id || snap.mergeQueue.entries.any { it.taskId == t.id },
            )
        }
        val contracts = snap.contracts.contracts.values.sortedBy { it.id }.map { c ->
            OrchV2ContractSnapshot(
                id = c.id,
                hash = c.hash,
                version = c.version,
                affectedTaskIds = c.affectedTaskIds,
                changeRequestCount = c.changeRequestCount,
            )
        }
        val busy = mainBusy || intakeBusy
        val phase = when {
            intakeBusy && intakePhase.isNotBlank() -> intakePhase
            mainBusy && mainPhase.isNotBlank() -> mainPhase
            intakeBusy -> "분류 중…"
            mainBusy -> "브리지 전송·응답 대기 중…"
            else -> ""
        }
        return OrchV2BoardSnapshot(
            isFullTrack = isFull,
            lanes = lanes,
            contracts = contracts,
            activeMergeTaskId = activeMerge,
            mergeQueueTaskIds = snap.mergeQueue.entries.map { it.taskId },
            mainCalls = mainCalls,
            mainErrors = mainErrors,
            mainBusy = busy,
            mainPhase = phase,
        )
    }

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
            if (moved) startWorkers()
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
            }
        }
    }

    /** 진행 중인 메인·라우터 대기와 모든 열린 워커 작업을 한꺼번에 취소 */
    fun userCancelAll() {
        scope.launch {
            val (cancelledTasks, shouldCancelMain) = lock.withLock {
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
                val wasBusy = mainBusy || intakeBusy || mainRetryScheduled || mainPausedOnDelay || queueMain.isNotEmpty()
                queueMain.clear()
                inflightMain = emptyList()
                persistPendingLocked()
                mainPausedOnDelay = false
                mainRetryScheduled = false
                mainRetryJob?.cancel()
                mainRetryJob = null
                mainJob?.cancel()
                mainJob = null
                intakeJob?.cancel()
                intakeJob = null
                mainBusy = false
                mainPhase = ""
                intakeBusy = false
                intakePhase = ""
                cancelled to wasBusy
            }
            host.onStateChanged(folderId)
            for (id in cancelledTasks) runCatching { worker.cancel(id) }
            if (shouldCancelMain) runCatching { main.cancel() }
        }
    }

    /** 사용자가 앱을 다시 열었을 때 응답 지연으로 보류된 메인 묶음·워커 작업을 즉시 재시도 */
    fun onAppResume() {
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

    /** UI 상단 상태 줄용 요약 (열린 작업이 없으면 null) */
    fun statusSummary(): String? {
        val open = board.open
        if (open.isEmpty()) return null
        val isFull = open.any { it.track == com.mbta.app.model.orch2.OrchTrack.FULL } || open.size > 1
        val icon = if (isFull) "🚀 FULL" else "⚡ FAST"
        val activeLanes = open.count { it.state == TaskState.RUNNING }.coerceAtLeast(1)
        val contractsCnt = board.contracts.contracts.size
        val mq = board.mergeQueue.size
        return buildString {
            append(icon).append(" · ").append(activeLanes).append("레인")
            if (contractsCnt > 0) append(" · 계약 ").append(contractsCnt)
            if (mq > 0) append(" · 머지큐 ").append(mq)
        }
    }

    /** 진단용 요약 줄 (adb v2-status 덤프). 잠금 없이 읽는다: 화면 스레드에서 교착하지 않게 */
    fun dumpNow(): List<String> {
        val tasks = board.tasks.values.sortedBy { numOf(it.id) }.map { t ->
            "${t.id} ${t.state.name.lowercase()} track=${t.track.name.lowercase()} gen=${t.generation} attempts=${t.attempts} " +
                "spent=${t.spentTokens}/${t.budgetTokens} inbox=${t.inboxLines} cursor=${t.cursor} " +
                (t.contractId?.let { "contract=$it " } ?: "") +
                "title=${t.title}"
        }
        val contractSummary = "contracts=${board.contracts.contracts.size}"
        val activeMerge = activeMergeTaskId ?: board.mergeQueue.activeTaskId
        val mqSummary = "mergeQueue=${board.mergeQueue.size}(active=${activeMerge ?: "-"})"
        return tasks + "main calls=$mainCalls queued=${queueMain.size} errors=$mainErrors $contractSummary $mqSummary"
    }

    private fun numOf(id: String): Int = id.drop(1).toIntOrNull() ?: 0
}

/** 네트워크 끊김·타임아웃 등 일시 응답 지연 오류인지 판별 (오류 사유 대신 앱 복귀 시 재시도) */
internal fun isTransientDelayError(error: String): Boolean {
    val msg = error.lowercase()
    if (msg.contains("job not found")) return false
    return listOf(
        "timeout", "timed out", "failed to connect", "unable to resolve",
        "connection reset", "connection refused", "connection closed", "connection abort",
        "broken pipe", "eof", "socket", "network", "unreachable", "stream was reset",
        "연결", "시간 초과", "응답 지연", "지연", "네트워크", "통신",
    ).any { msg.contains(it) }
}
