package com.mbta.app.orch

import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentListener
import com.mbta.app.agent.AgentRequest
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.DeferredRound
import com.mbta.app.chat.DEFERRED_RESUME_PREFIX
import com.mbta.app.chat.RETRY_QUEUE_PREFIX
import com.mbta.app.chat.mainReplyForDisplay
import com.mbta.app.chat.queueWithoutRetrySteps
import com.mbta.app.chat.isRetryQueueText
import com.mbta.app.chat.retryIsAuto
import com.mbta.app.chat.retryStepIdsOf
import com.mbta.app.chat.queueWithRetry
import com.mbta.app.chat.queueWithUserPrompt
import com.mbta.app.chat.suspendRunCatching
import com.mbta.app.chat.HandoffText
import com.mbta.app.chat.internalErrorText
import com.mbta.app.data.SessionRepository
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ChatMessage
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.kindBadge
import com.mbta.app.model.initialModelFor
import com.mbta.app.model.findConnectionByName
import com.mbta.app.model.FLOW_ASKING
import com.mbta.app.model.FLOW_DONE
import com.mbta.app.model.FLOW_FAILED
import com.mbta.app.model.FLOW_RUNNING
import com.mbta.app.model.FlowTask
import com.mbta.app.model.FLOW_STOPPED
import com.mbta.app.model.FlowChart
import com.mbta.app.model.setResumeAt
import com.mbta.app.model.setUndelivered
import com.mbta.app.model.withoutResumes
import com.mbta.app.model.retryTask
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.MessageRole
import com.mbta.app.model.availableModelsFor
import com.mbta.app.model.labelIn
import com.mbta.app.model.modelWithEffort
import com.mbta.app.model.normalizedFolderKey
import com.mbta.app.model.stripAttMarker
import com.mbta.app.model.usesHiddenWebBridge
import com.mbta.app.model.webSessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class FolderPlanItem(
    val sessionId: String,
    val title: String,
    val role: String,
    val aiLabel: String,
    val task: String,
    val status: String = "pending", // pending, running, done, error, cancelled
    val stepId: String = "",
    /** 같은 서브가 함께 맡은 다른 단계들 (성격이 비슷한 여러 단계를 한 서브에) */
    val moreStepIds: List<String> = emptyList(),
    /** 독립 평가(골드피쉬 디버깅 세션) 레벨: none | test | adb */
    val verify: String = "none",
    val scope: String = "",
    val acceptance: String = ""
) {
    /** 흐름 차트에 표시할 단계들. 단계가 없으면 빈 id 하나(예전과 같게) */
    fun chartSteps(): List<String> = (listOf(stepId) + moreStepIds).filter { it.isNotBlank() }.distinct().ifEmpty { listOf(stepId) }
}

/** 메인 계획이 새로 만들라고 한 서브. [key] 는 계획 안에서만 쓰는 이름(assignments 의 sessionId), [ai] 는 메인이 지정한 AI 연결 이름·종류(비면 기본 연결) */
data class NewWorkerSpec(val key: String, val title: String, val role: String, val ai: String = "")

data class FolderPlanView(
    val state: String, // running, done, cancelled
    val summary: String,
    val items: List<FolderPlanItem>
)

object FolderPlanCodec {
    private val markerRegex = Regex("<<FOLDER_PLAN>>([\\s\\S]*?)<</FOLDER_PLAN>>")

    fun encode(view: FolderPlanView): String {
        val obj = JSONObject().apply {
            put("state", view.state)
            put("summary", view.summary)
            put("items", JSONArray().apply {
                view.items.forEach { item ->
                    put(JSONObject().apply {
                        put("sessionId", item.sessionId)
                        put("title", item.title)
                        put("role", item.role)
                        put("aiLabel", item.aiLabel)
                        put("task", item.task)
                        put("status", item.status)
                    })
                }
            })
        }
        return "<<FOLDER_PLAN>>$obj<</FOLDER_PLAN>>"
    }

    fun extract(text: String): Pair<FolderPlanView?, String> {
        val m = markerRegex.find(text) ?: return null to text
        val plan = runCatching {
            val obj = JSONObject(m.groupValues[1].trim())
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { i ->
                val it = arr.optJSONObject(i) ?: return@mapNotNull null
                FolderPlanItem(
                    sessionId = it.optString("sessionId"),
                    title = it.optString("title"),
                    role = it.optString("role"),
                    aiLabel = it.optString("aiLabel"),
                    task = it.optString("task"),
                    status = it.optString("status", "pending")
                )
            }
            FolderPlanView(
                state = obj.optString("state", "running"),
                summary = obj.optString("summary"),
                items = items
            )
        }.getOrNull()
        val body = text.replace(markerRegex, "").trim()
        return plan to body
    }
}

/**
 * 화면에 표시할 활성 업무 배분만 추린다.
 * - 종료(`done`/`cancelled`)된 배분은 숨기고 `running` 배분만 남긴다.
 * - 진행 중(`running`)·대기(`pending`) 항목만 남기고 완료·오류·중단 항목은 제외한다.
 * - 같은 `sessionId`가 여러 개면 진행 중(`running`) 우선, 동순위면 최신 1건만 남긴다.
 */
fun activePlanForDisplay(plan: FolderPlanView): FolderPlanView? {
    if (plan.state != "running") return null
    val active = plan.items.filter { it.status == "running" || it.status == "pending" }
    if (active.isEmpty()) return null
    val bestIndexBySession = mutableMapOf<String, Int>()
    active.forEachIndexed { idx, item ->
        val key = item.sessionId.trim()
        if (key.isEmpty()) return@forEachIndexed
        val prevIdx = bestIndexBySession[key]
        if (prevIdx == null) {
            bestIndexBySession[key] = idx
        } else {
            val prev = active[prevIdx]
            // running 우선, 같은 상태면 더 뒤에 나온 최신 항목 선택
            val wins = item.status == "running" && prev.status != "running" ||
                item.status == prev.status
            if (wins) bestIndexBySession[key] = idx
        }
    }
    val deduped = active.filterIndexed { idx, item ->
        val key = item.sessionId.trim()
        key.isEmpty() || bestIndexBySession[key] == idx
    }
    if (deduped.isEmpty()) return null
    return plan.copy(items = deduped)
}

/**
 * 폴더 기반 오케스트레이션 실행기.
 * 같은 작업 폴더(`workDir`)에 속한 하위 세션들에게 역할을 배분하고,
 * 배분 결과를 카드로 보여 주며 바로 실행한다.
 * 메인 세션을 정지하면 실행 중인 하위 세션도 함께 정지한다.
 */
class FolderOrchestrator(
    private val repo: SessionRepository,
    private val state: ChatRunState,
    private val gateway: AgentGateway,
    private val scope: CoroutineScope,
    private val env: OrchEnv,
    private val cancelWeb: (String) -> Unit,
    private val cancelBridge: suspend (String) -> Unit,
    /** 오케가 끝나 쉴 때 길어진 팀 세션을 자동 압축 */
    private val compactor: com.mbta.app.chat.SessionCompactor? = null,
    /** 다른 일로 바쁜 서브를 기다리는 최대 시간. 넘으면 그 서브는 건너뛰고 메인에 알림 */
    private val busyWaitMs: Long = BUSY_WAIT_MS,
    /** 현재 시각(ms). 한도 재개 시각 계산·점검에 쓰며 시험에서 바꿀 수 있게 함 */
    private val clock: () -> Long = { com.mbta.app.util.AppClock.now() }
) {
    /** 웹에 질문 카드가 떠 있으면 새 지시를 보내지 못하므로, 답할 때까지(최대 [QUESTION_WAIT_MS]) 기다림 */
    private suspend fun waitWebQuestion(sessionId: String, webKey: String) {
        var waited = 0L
        var card = suspendRunCatching { gateway.pendingQuestion(webKey) }.getOrNull()
        while (card != null && waited < QUESTION_WAIT_MS) {
            state.webQuestionMap[sessionId] = card
            kotlinx.coroutines.delay(QUESTION_POLL_MS)
            waited += QUESTION_POLL_MS
            card = suspendRunCatching { gateway.pendingQuestion(webKey) }.getOrNull()
        }
        if (card == null) state.webQuestionMap.remove(sessionId)
    }

    /**
     * 폴더 정지: 이번 오케에 참여한 서브(실행 중 목록)와 흐름 차트에서 진행 중·질문 대기인 서브만 멈춤.
     * 같은 폴더라도 오케와 무관하게 쓰던 세션은 건드리지 않음
     */
    fun cancelFolder(mainSession: AgentSession) {
        val trackedIds = state.folderActiveWorkerIds.remove(mainSession.id).orEmpty()
        state.removeDeferredOf(mainSession.id)
        // 정지하면 예약된 한도 재개(메인 계획·취합과 서브 단계 모두)도 취소
        repo.updateSession(mainSession.id) { s ->
            val chart = s.flowChart?.withoutResumes()
            if (s.limitResumeAt == 0L && chart === s.flowChart) s else s.copy(limitResumeAt = 0L, flowChart = chart)
        }
        // 앱이 줄 세운 자동 다시 보내기도 취소 (정지 뒤 큐를 이어 보낼 때 실행되지 않게). 사용자가 쓴 글·직접 누른 다시 보내기는 그대로
        queueOfMain(mainSession.id).let { q ->
            val kept = q.filterNot { isRetryQueueText(it) && retryIsAuto(it) }
            if (kept != q) setQueueOf(mainSession.id, kept)
        }
        val chart = repo.sessions.find { it.id == mainSession.id }?.flowChart ?: mainSession.flowChart
        val workers = folderCancelTargets(mainSession.id, trackedIds, chart, repo.sessions)
        val conns = env.connectionList()
        workers.forEach { w ->
            val wasRunning = state.sendingMap[w.id] == true || state.activeJobs.containsKey(w.id)
            state.activeJobs.remove(w.id)?.cancel()
            state.sendingMap[w.id] = false
            state.webQuestionMap.remove(w.id)
            if (!wasRunning) return@forEach
            val wConn = conns.find { it.id == w.connectionId }
            if (wConn != null && wConn.usesHiddenWebBridge()) {
                cancelWeb(webSessionKey(wConn.id, w.id))
            } else if (wConn == null || wConn.kind == ConnectionKind.REMOTE_CONTROL || wConn.kind == ConnectionKind.TERMUX_CLI) {
                scope.launch { cancelBridge(w.id) }
            }
            repo.updateSession(w.id) { s ->
                val closed = InterruptedMessages.interrupt(s, InterruptedMessages.CANCELLED, "메인 폴더 작업 정지로 중단됨")
                    .copy(pendingRequestId = "")
                if (closed.messages != s.messages) closed
                else closed.copy(messages = closed.messages + ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.SYSTEM, content = InterruptedMessages.CANCELLED))
            }
        }
        val ids = workers.map { it.id }.toSet()
        if (ids.isNotEmpty()) repo.updateSession(mainSession.id) { s ->
            val next = s.flowChart?.stopSessions(ids)
            if (next == s.flowChart) s else s.copy(flowChart = next)
        }
    }

    private fun setQueueOf(sessionId: String, items: List<String>) {
        if (items.isEmpty()) state.queuedPromptsMap.remove(sessionId) else state.queuedPromptsMap[sessionId] = items
        repo.updateSession(sessionId) { if (it.queuedPrompts == items) it else it.copy(queuedPrompts = items) }
    }

    private fun queueOfMain(sessionId: String): List<String> =
        state.queuedPromptsMap[sessionId] ?: repo.sessions.find { it.id == sessionId }?.queuedPrompts.orEmpty()

    /**
     * 흐름도의 실패·정지 단계를 같은 서브에 같은 지시로 다시 보냄 (결과는 메인 취합으로 이어짐).
     * - 단계에 기록된 실행의 배분 글이 서브의 마지막 배분이고 그 뒤 일을 마치지 않았을 때만 보냄([retryVerdict]). 이미 끝난 일은 완료로 고치고, 판단할 수 없으면 이유만 알림
     * - 메인이 일하는 중이거나 보낼 글 큐에 일이 있으면 끊거나 대체하지 않고 기존 큐 뒤에 줄을 섬(같은 단계는 한 번만). 사용자의 새 글은 항상 그 앞
     * - 서브가 다른 일로 응답 중이면 보내지 않음. [auto] 면 사용자 조치 없이 앱이 보내는 것(단계에 한 번만 표시). [fromQueue] 는 줄 서 있다 순서가 온 경우
     */
    fun retrySteps(mainSession: AgentSession, stepIds: List<String>, auto: Boolean, fromQueue: Boolean = false, limitResume: Boolean = false): RetryOutcome {
        val main = repo.sessions.find { it.id == mainSession.id } ?: return RetryOutcome.NOTHING
        com.mbta.app.util.AppEvents.emit("retry-steps") { "main=${main.id.take(8)} steps=${stepIds.joinToString(",")} auto=$auto fromQueue=$fromQueue limit=$limitResume" }
        val chart = main.flowChart ?: return RetryOutcome.NOTHING
        val conn = env.enabledConnections().find { it.id == main.connectionId } ?: return RetryOutcome.NOTHING
        class Pick(val stepId: String, val sub: AgentSession, val task: String)
        val picks = mutableListOf<Pick>()
        val reasons = mutableListOf<String>()
        var skippedByVerdict = false
        stepIds.distinct().forEach { id ->
            val task = chart.step(id)?.retryTask() ?: return@forEach
            val sub = repo.sessions.find { it.id == task.sessionId } ?: return@forEach
            if (state.sendingMap[sub.id] == true || state.activeJobs.containsKey(sub.id) || state.compactingSince.containsKey(sub.id)) return@forEach
            when (val v = retryVerdict(task, sub)) {
                is RetryVerdict.Send -> picks += Pick(id, sub, v.task)
                is RetryVerdict.Skip -> {
                    skippedByVerdict = true
                    reasons += "서브 '${sub.title}': ${v.reason}"
                    // 서브가 이미 마친 일이면 흐름도의 낡은 실패·정지 기록을 완료로 고침
                    if (v.finished) updateMainChart(main.id) { it.finish(id, sub.id, task.runId, FLOW_DONE) }
                }
            }
        }
        if (picks.isEmpty()) {
            if (reasons.isNotEmpty() && !auto) env.toast("다시 보내지 않음 — ${reasons.first()}", true)
            return if (skippedByVerdict) RetryOutcome.NO_TASK else RetryOutcome.NOTHING
        }
        // 메인이 일하는 중이거나 줄 선 글이 있으면 끼어들지 않고 기존 큐 뒤에 줄을 섬
        val queueNow = queueOfMain(main.id)
        if (state.sendingMap[main.id] == true || (!fromQueue && queueNow.isNotEmpty())) {
            val titles = chart.steps.associate { it.id to it.title }
            com.mbta.app.util.AppEvents.emit("retry-queued") { "main=${main.id.take(8)} steps=${picks.joinToString(",") { it.stepId }} mainBusy=${state.sendingMap[main.id] == true}" }
            val next = queueWithRetry(queueNow, titles, picks.map { it.stepId }, auto)
            if (next != queueNow) setQueueOf(main.id, next)
            if (!auto) env.toast("앞의 일이 끝난 뒤 다시 보냅니다(보낼 글 큐에 줄 섬)", false)
            return RetryOutcome.QUEUED
        }
        // 같은 서브의 여러 단계는 한 서브 한 글로 (원래 지시는 한 번만 붙임)
        val assignments = JSONArray()
        picks.groupBy { it.sub.id }.values.forEach { same ->
            same.forEachIndexed { i, p ->
                assignments.put(JSONObject().put("sessionId", p.sub.id).put("stepId", p.stepId).put("task", if (i == 0) p.task else "(위 지시와 같은 작업)"))
            }
        }
        val plan = JSONObject().put("summary", "실패한 단계 다시 보냄").put("assignments", assignments).put("directAnswer", "").toString()
        updateMainChart(main.id) { it.markAutoRetried(picks.map { p -> p.stepId }.toSet(), on = auto) }
        val names = picks.map { it.sub.title }.distinct().joinToString(", ") { "'$it'" }
        env.toast(
            when {
                limitResume -> "한도 해제 — 자동으로 다시 보냄(서브 $names)"
                auto -> "자동으로 다시 보냄(서브 $names)"
                else -> "서브 $names 에 다시 보냄"
            },
            false
        )
        val titles = picks.joinToString(", ") { chart.step(it.stepId)?.title.orEmpty() }
        run(repo.sessions.find { it.id == main.id } ?: main, conn, "$RETRY_RUN_LABEL: $titles", "실패한 단계($titles)를 다시 보냄", 1, plan)
        return RetryOutcome.SENT
    }

    private fun updateMainChart(mainId: String, change: (FlowChart) -> FlowChart) {
        repo.updateSession(mainId) { m -> m.flowChart?.let { c -> val n = change(c); if (n != c) com.mbta.app.util.AppEvents.emit("flow") { flowDiffText(mainId, c, n) }; if (n == c) m else m.copy(flowChart = n) } ?: m }
    }

    /** 줄 서 있다 순서가 온 다시 보내기: 그 사이 새 지시를 받았거나 완료됐으면 보낼 것이 없어 다음 큐 글로 넘어감 */
    private fun runQueuedRetry(mainSession: AgentSession, conn: AiConnection, textRaw: String) {
        val outcome = retrySteps(mainSession, retryStepIdsOf(textRaw), auto = retryIsAuto(textRaw), fromQueue = true)
        if (outcome != RetryOutcome.SENT && outcome != RetryOutcome.QUEUED) drainQueueOf(mainSession.id, conn)
    }

    /**
     * 사용자가 오케 폴더의 메인이나 서브 세션을 열었을 때 호출 (화면은 '열렸다'는 신호만 줌).
     * 사용자 조치 없이 되는 실패(연결 끊김·시간 초과·앱 재시작 등)이고 아직 자동으로 보낸 적 없는 단계를 한 번만 다시 보냄
     */
    fun onSessionOpened(sessionId: String) {
        val opened = repo.sessions.find { it.id == sessionId } ?: return
        val main = if (opened.isFolderMain) opened else repo.sessions.firstOrNull {
            it.isFolderMain && it.id != opened.id && it.groupFolderKey() == opened.groupFolderKey() && opened.groupFolderKey().isNotBlank()
        } ?: return
        if (!com.mbta.app.model.isOrchMain(main)) return
        if (state.compactingSince.containsKey(main.id) || !env.isOnline()) return
        val ids = autoRetryStepIds(main.flowChart, repo.sessions, onlySub = opened.id.takeUnless { opened.isFolderMain }) { state.sendingMap[it] == true }
        if (ids.isNotEmpty()) {
            com.mbta.app.util.AppEvents.emit("auto-retry") { "main=${main.id.take(8)} steps=${ids.joinToString(",")} opened=${opened.id.take(8)}" }
            retrySteps(main, ids, auto = true)
        }
    }

    /** 메인 계획·취합 요청이 한도로 멈췄음을 기록: 리셋 뒤 재개 시각과 원래 지시, 재개 횟수 */
    private fun recordMainLimit(mainId: String, original: String, src: String) {
        val now = clock()
        repo.updateSession(mainId) { s ->
            val tries = s.limitResumeTries + 1
            val at = if (tries <= MAX_LIMIT_RESUMES) com.mbta.app.model.limitResumeAt(src, now) ?: 0L else 0L
            com.mbta.app.util.AppEvents.emit("limit-main") { "main=${mainId.take(8)} resumeAt=$at tries=$tries" }
            s.copy(limitResumeAt = at, limitResumeText = original.take(4000), limitResumeTries = tries)
        }
    }

    private fun mainLimitAt(mainId: String): Long? = repo.sessions.find { it.id == mainId }?.limitResumeAt?.takeIf { it > 0L }

    /**
     * 실패·정지 단계의 서브가 그 뒤 끝난 답을 썼으면(직접 대화로 일을 끝낸 경우 등) 단계를 완료로 고침.
     * 질문 대기·한도·로그인 같은 확인이 필요한 답은 여기서 완료로 보지 않음([finishedAfterDispatch])
     */
    private fun tidyFinishedFailures(main: AgentSession) {
        val chart = main.flowChart ?: return
        chart.steps.forEach { st ->
            val t = st.tasks.lastOrNull() ?: return@forEach
            if (t.status != FLOW_FAILED && t.status != FLOW_STOPPED) return@forEach
            val sub = repo.sessions.find { it.id == t.sessionId } ?: return@forEach
            if (state.sendingMap[sub.id] == true || state.activeJobs.containsKey(sub.id)) return@forEach
            if (state.deferredOf(main.id).any { sub.id in it.pending }) return@forEach
            if (finishedAfterDispatch(t, sub)) updateMainChart(main.id) { it.finish(st.id, t.sessionId, t.runId, FLOW_DONE) }
        }
    }

    /**
     * 예약된 한도 재개를 실행할 때가 됐는지 봄 (주기 점검이 부름). 서브 단계는 재전송 경로(줄 서기·배분 글 판정 포함)로,
     * 메인 계획·취합은 원래 지시를 다시 실행. 재개는 한 번만 예약돼 있고, 시도하면 예약을 지움.
     * 그 사이 사용자가 새 지시를 보냈거나 정지했으면 판정 경로가 취소함(배분 글 판정·run 의 예약 취소)
     */
    private fun resumeLimited(main: AgentSession) {
        val now = clock()
        main.flowChart?.steps?.forEach { st ->
            val t = st.tasks.lastOrNull() ?: return@forEach
            if (t.status == FLOW_FAILED && t.resumeAt > 0L && now >= t.resumeAt) com.mbta.app.util.AppEvents.emit("limit-due") { "main=${main.id.take(8)} step=${st.id} sub=${t.sessionId.take(8)}" }
        }
        if (main.limitResumeAt in 1..now) com.mbta.app.util.AppEvents.emit("limit-due") { "main=${main.id.take(8)} mainRun=true" }
        val conn = env.enabledConnections().find { it.id == main.connectionId } ?: return
        main.flowChart?.steps?.forEach { st ->
            val t = st.tasks.lastOrNull() ?: return@forEach
            if (t.status != FLOW_FAILED || t.resumeAt <= 0L || now < t.resumeAt) return@forEach
            com.mbta.app.util.AppEvents.emit("limit-resume") { "main=${main.id.take(8)} step=${st.id} sub=${t.sessionId.take(8)}" }
            updateMainChart(main.id) { it.setResumeAt(st.id, t.sessionId, t.runId, 0L) }
            val latest = repo.sessions.find { it.id == main.id } ?: return
            retrySteps(latest, listOf(st.id), auto = true, limitResume = true)
        }
        val m = repo.sessions.find { it.id == main.id } ?: return
        if (m.limitResumeAt <= 0L || now < m.limitResumeAt) return
        if (state.sendingMap[m.id] == true || state.activeJobs.containsKey(m.id)) return
        val original = m.limitResumeText
        repo.updateSession(m.id) { it.copy(limitResumeAt = 0L) }
        if (original.isBlank()) return
        env.toast("한도 해제 — 자동으로 다시 보냄", false)
        run(repo.sessions.find { it.id == m.id } ?: m, conn, "$LIMIT_RESUME_PREFIX: 원래 지시", original)
    }

    /**
     * 앱을 다시 켠 뒤에도 브리지·웹에서 돌던 서브 일(흐름도에 '진행'으로 남은 것)이 끝났는지 살핌.
     * 끝났으면 서브의 마지막 글로 단계 상태를 맞추고(완료·실패·질문 대기), 더 돌고 있는 서브가 없고 메인이 쉬면 결과를 메인에 넘겨 취합하게 함.
     * 서브가 아직 응답 중이거나 이어받는 중이면 실패로 보지 않고 그대로 둠 (화면이 주기적으로 부름)
     */
    fun reconcileRunning() {
        com.mbta.app.util.AppEvents.emit("reconcile") { "mains=${repo.sessions.count { it.isFolderMain }}" }
        repo.sessions.filter { it.isFolderMain && com.mbta.app.model.isOrchMain(it) }.forEach { main ->
            // 주기 점검: 실패 뒤 서브가 끝난 답을 썼으면 그 단계를 완료로, 한도 재개 시각이 지났으면 다시 보냄 (메인이 쉴 때만)
            if (state.sendingMap[main.id] != true) {
                tidyFinishedFailures(main)
                resumeLimited(main)
            }
            // 흐름도에 진행 중 단계가 없어도 폴더 내 서브에 낡은 '답 이어받는 중'이 남았으면 정리 (폴더 배지가 파랑으로 고정되는 현상 방지)
            val folderKey = main.groupFolderKey()
            if (folderKey.isNotBlank()) {
                repo.sessions.filter { !it.isFolderMain && it.groupFolderKey() == folderKey }.forEach { sub ->
                    if (state.sendingMap[sub.id] != true && !state.activeJobs.containsKey(sub.id) &&
                        sub.messages.lastOrNull()?.let { InterruptedMessages.isChecking(it) } == true
                    ) {
                        settleUnreattachable(main.id, sub)
                    }
                }
            }
            val chart = main.flowChart ?: return@forEach
            if (state.sendingMap[main.id] == true) return@forEach
            val running = chart.steps.flatMap { st -> st.tasks.filter { it.status == FLOW_RUNNING } }.distinctBy { it.sessionId }
            if (running.isEmpty()) return@forEach
            // 메인 연결이 없으면 결과를 넘길 수 없으므로 단계도 그대로 둠 (맞춰 놓고 못 넘기면 결과를 잃음)
            val conn = env.enabledConnections().find { it.id == main.connectionId } ?: return@forEach
            val statuses = running.map { task ->
                val sid = task.sessionId
                val sub = repo.sessions.find { it.id == sid }
                val status = when {
                    state.sendingMap[sid] == true || state.activeJobs.containsKey(sid) -> null
                    // 질문 답을 기다리는 보관 라운드의 서브는 질문 답 흐름(`trackSubAnswer`)이 맡음
                    state.deferredOf(main.id).any { sid in it.pending } -> null
                    // 이어받는 중인데 다시 붙을 길이 없는 서브는 정리를 시작 (끝나면 다음 점검에서 정지로 보임)
                    else -> restoredTaskStatus(sub, false, task).also { if (it == null && sub != null) settleUnreattachable(main.id, sub) }
                }
                Triple(sid, sub, status)
            }
            // 아직 돌고 있는 서브가 있으면 아무것도 맞추지 않고 다음 점검에서 한꺼번에 (먼저 끝난 결과를 '완료'로만 바꾸고 못 넘겨 잃지 않게).
            // 질문 대기(FLOW_ASKING) 서브는 진행 기록이 아니므로 막지 않음 — 그 서브는 답이 오면 질문 답 흐름이 맡음
            if (statuses.any { it.third == null }) return@forEach
            val settled = mutableListOf<Pair<AgentSession, String>>()
            statuses.forEach { (sid, sub, status) ->
                val st = status ?: return@forEach
                updateMainChart(main.id) { it.settleSession(sid, st) }
                if (sub != null) settled += sub to st
            }
            val finished = settled.filter { it.second == FLOW_DONE || it.second == FLOW_FAILED }
            if (finished.isNotEmpty()) {
                val body = finished.joinToString("\n\n") { (sub, st) ->
                    "### ${sub.title} (${if (st == FLOW_DONE) "완료" else "막힘·실패"})\n" + sub.messages.lastOrNull()?.content.orEmpty().take(2500)
                }
                // 자동 결과는 사용자가 줄 세운 글보다 뒤에 둠 (사용자 글을 앞지르지 않게). 줄이 비었으면 바로 보냄
                val note = "$RESTORED_NOTE_PREFIX 앱을 다시 켠 뒤 끝난 서브 결과입니다. 결과를 취합해 남은 작업을 이어서 진행하거나 사용자에게 보고하세요.\n\n$body"
                setQueueOf(main.id, queueWithUserPrompt(queueOfMain(main.id), note))
                drainQueueOf(main.id, conn)
            }
        }
    }

    /** 지금 확인 중인 서브 (같은 서브를 두 번 확인하지 않게) */
    private val unreattachChecks = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * 앱을 다시 켠 뒤 '답 이어받는 중'으로 남았는데 다시 붙을 길이 없는 서브(요청 ID 로 다시 붙는 Remote Control 이 아닌 것:
     * Termux CLI·요청 ID 없는 브리지 등)를 정리. 브리지에서 더 돌지 않으면 중단으로 적고 단계를 '정지'로 바꿈.
     * 보고 있는 세션만 읽는 화면 점검에 맡기면 진행 기록이 영영 남아 메인 취합도 막힘
     */
    private fun settleUnreattachable(mainId: String, sub: AgentSession) {
        val last = sub.messages.lastOrNull() ?: return
        if (!InterruptedMessages.isChecking(last)) return
        val conn = env.connectionList().find { it.id == sub.connectionId }
        // 웹은 화면 새로고침이, 요청 ID 가 있는 Remote Control 은 다시 붙기(`ChatRunner.reattach`)가 맡음
        if (conn != null && conn.usesHiddenWebBridge()) return
        if (conn != null && conn.enabled && conn.kind == ConnectionKind.REMOTE_CONTROL && sub.pendingRequestId.isNotBlank()) return
        if (!unreattachChecks.add(sub.id)) return
        scope.launch {
            try {
                // 확인에 실패하면(브리지 꺼짐 등) 돌고 있는지 알 수 없으므로 돌지 않는 것으로 봄: 브리지가 꺼졌으면 이어받을 답도 없음
                if (suspendRunCatching { gateway.isBridgeRunning(sub.id) }.getOrDefault(false)) return@launch
                if (state.sendingMap[sub.id] == true || state.activeJobs.containsKey(sub.id)) return@launch
                var closed = false
                repo.updateSession(sub.id) { s ->
                    s.copy(messages = s.messages.map { m ->
                        if (m.id == last.id && InterruptedMessages.isChecking(m)) { closed = true; m.copy(content = InterruptedMessages.RESTARTED, isError = true) } else m
                    })
                }
                if (!closed) return@launch
                com.mbta.app.util.AppEvents.emit("sub-unreattachable") { "main=${mainId.take(8)} sub=${sub.id.take(8)}" }
                updateMainChart(mainId) { it.settleSession(sub.id, FLOW_STOPPED) }
            } finally {
                unreattachChecks.remove(sub.id)
            }
        }
    }

    /**
     * 질문 답을 받고 끝난 서브의 결과 글([note])을 메인에 넘김 (화면의 `trackSubAnswer` 가 부름, 보관 라운드가 없을 때).
     * 지금 못 보내도 버리지 않게 늘 메인의 보낼 글 큐에 넣고(사용자가 줄 세운 글 뒤), 메인이 쉬고 진행·질문 대기 서브가 없을 때만 바로 큐를 비움.
     * 그렇지 않으면 메인 라운드가 끝날 때나 남은 서브가 끝나 이 함수를 다시 부를 때 큐에서 차례로 보내짐 (대기 서브가 둘이면 둘 다 넘어감)
     */
    fun handSubResultToMain(mainId: String, note: String) {
        val main = repo.sessions.find { it.id == mainId } ?: return
        setQueueOf(main.id, queueWithUserPrompt(queueOfMain(main.id), note))
        com.mbta.app.util.AppEvents.emit("sub-answer-queued") { "main=${main.id.take(8)} mainBusy=${state.sendingMap[main.id] == true}" }
        if (state.sendingMap[main.id] == true || !main.flowChart?.activeSessions().isNullOrEmpty()) return
        val conn = env.enabledConnections().find { it.id == main.connectionId } ?: return
        drainQueueOf(main.id, conn)
    }

    /** 대기열의 다음 글을 보냄 (응답이 끝난 세션에서 호출). 보냈으면 true */
    private fun drainQueueOf(sessionId: String, conn: AiConnection): Boolean {
        val q = state.queuedPromptsMap[sessionId] ?: repo.sessions.find { it.id == sessionId }?.queuedPrompts.orEmpty()
        if (q.isEmpty()) return false
        val rest = q.drop(1)
        com.mbta.app.util.AppEvents.emit("queue-drain") { "session=${sessionId.take(8)} left=${rest.size}" }
        if (rest.isEmpty()) state.queuedPromptsMap.remove(sessionId) else state.queuedPromptsMap[sessionId] = rest
        repo.updateSession(sessionId) { it.copy(queuedPrompts = rest) }
        val latest = repo.sessions.find { it.id == sessionId } ?: return false
        env.sendNextQueued(latest, conn, q.first())
        return true
    }

    /**
     * 메인 지시 한 번 = 라운드 반복: 계획 → 서브 실행 → 메인 취합. 취합에서 메인이 다음 배분을 내면 다음 라운드(최대 [MAX_ROUNDS]),
     * 최종 보고면 끝. 질문 대기 서브가 있거나 사용자 대기 글이 있으면 라운드를 멈춤.
     * [presetPlan]: 앞 라운드 취합에서 이미 받은 다음 배분(다시 묻지 않음)
     */
    fun run(mainSession: AgentSession, conn: AiConnection, textRaw: String, text: String, roundArg: Int = 1, presetPlan: String? = null) {
        com.mbta.app.util.AppEvents.emit("orch-run-start") { "main=${mainSession.id.take(8)} round=$roundArg text=${textRaw.length}자 preset=${presetPlan != null}" }
        // 줄 서 있던 '실패 단계 다시 보내기'가 순서가 와서 들어옴: 단계를 다시 검증해 보냄 (새 사용자 글처럼 계획을 묻지 않음)
        if (roundArg == 1 && isRetryQueueText(textRaw)) {
            runQueuedRetry(mainSession, conn, textRaw)
            return
        }
        // 질문 대기 서브가 모두 답해 끝난 보관 라운드는 자동 글로만 이어 취합. 새 지시가 와도 다른 보관분·질문 대기 기록은 그대로 두고 독립된 라운드로 실행
        val carried = if (roundArg == 1 && textRaw.startsWith(DEFERRED_RESUME_PREFIX)) state.deferredOf(mainSession.id).firstOrNull { it.ready } else null
        if (carried != null) state.deferredRounds.remove(carried.id)
        val round = carried?.round ?: roundArg
        val connections = env.connectionList()
        // 사용자가 새 지시를 보내면 예약된 한도 재개는 취소 (앱이 보내는 재개 글은 제외)
        if (!textRaw.startsWith(LIMIT_RESUME_PREFIX) && mainSession.limitResumeAt > 0L) {
            repo.updateSession(mainSession.id) { it.copy(limitResumeAt = 0L) }
        }
        // 사용자가 새 지시를 보내면 한도로 멈춘 서브 단계의 재개 예약도 취소 (앱이 넣는 자동 글·다음 라운드·다시 보내기는 제외)
        if (roundArg == 1 && !isAutoUserText(textRaw)) updateMainChart(mainSession.id) { it.withoutResumes() }
        val enabled = env.enabledConnections()
        val folderKey = mainSession.groupFolderKey()
        var workers = repo.sessions.filter {
            !it.isFolderMain && !it.archived && it.id != mainSession.id && it.groupFolderKey() == folderKey && folderKey.isNotBlank()
        }
        val sessionProject = env.projectFor(mainSession)
        val effectiveDir = mainSession.effectiveWorkDir(sessionProject.workDir)
        val mainModelFinal = modelWithEffort(mainSession.selectedModel, mainSession.selectedEffort, availableModelsFor(conn))
        val effectiveMainConn = if (mainModelFinal.isNotBlank()) conn.copy(model = mainModelFinal) else conn
        val agentLabel = "${conn.labelIn(connections)} (폴더 메인창)"

        val userMsg = ChatMessage(id = "msg_${UUID.randomUUID()}", role = MessageRole.USER, content = textRaw)
        val placeholderId = "msg_${UUID.randomUUID()}"
        val placeholder = ChatMessage(
            id = placeholderId,
            role = MessageRole.ASSISTANT,
            content = if (carried != null) "⏳ 서브 결과를 취합하는 중..." else "⏳ 작업 계획을 세우는 중...",
            agentName = agentLabel
        )
        val baseHistory = mainSession.messages
        // 직전 지시가 정지·대체로 중단됐으면 이번 지시와 함께 알려 줌 (이전 지시를 아예 잊지 않도록)
        val promptText = if (carried != null) carried.text else kotlin.run {
            val msgs = mainSession.messages
            val lastUser = msgs.indexOfLast { it.role == MessageRole.USER && !isAutoUserText(it.content) }
            val tail = if (lastUser >= 0) msgs.drop(lastUser) else emptyList()
            val stopped = round == 1 && tail.any { it.content.contains(InterruptedMessages.CANCELLED) || it.content.contains(InterruptedMessages.REPLACED) }
            if (stopped) {
                val prev = stripAttMarker(msgs[lastUser].content).trim().take(300)
                "[참고] 직전 지시는 사용자가 정지하거나 새 메시지로 대체해 중단됐습니다(일부 팀원은 이미 일부 작업을 했을 수 있음). 현재 상태를 확인하고 이번 지시에 반영하세요.\n직전 지시: $prev\n\n이번 지시: $text"
            } else text
        }
        // 응답이 끝나면 대기열의 다음 글을 보냄 (정지·취소는 따로 처리)
        // 보관 라운드가 모두 답을 받아 끝났는데 그때 메인이 바빴다면(또는 새 지시로 대체돼 끝났다면) 이제 한 번 취합
        fun resumeReadyDeferred(): Boolean {
            if (state.deferredOf(mainSession.id).none { it.ready }) return false
            val latest = repo.sessions.find { it.id == mainSession.id } ?: return false
            com.mbta.app.util.AppEvents.emit("round-deferred-resume") { "main=${mainSession.id.take(8)}" }
            env.sendNextQueued(latest, conn, DEFERRED_RESUME_PREFIX + "이전 라운드' 의 질문 대기가 끝나 보관해 둔 결과를 취합합니다.")
            return true
        }
        fun drainQueue(): Boolean = drainQueueOf(mainSession.id, conn) || resumeReadyDeferred()
        repo.updateSession(mainSession.id) { it.copy(messages = it.messages + userMsg + placeholder, flowChart = it.flowChart) }
        state.sendingMap[mainSession.id] = true

        var runJob: kotlinx.coroutines.Job? = null
        /**
         * 이 실행이 아직 메인의 현재 실행일 때만 '전송 중'·실행 표시를 풂. 정지된 예전 실행이 늦게 끝나면서
         * 새 실행의 표시를 지워 오케가 둘 돌지 않게 함. 풀었으면(이 실행이 주인) true
         */
        fun releaseMain(clearWorkers: Boolean = true): Boolean {
            val cur = state.activeJobs[mainSession.id]
            if (cur != null && cur !== runJob) return false
            if (clearWorkers) state.folderActiveWorkerIds.remove(mainSession.id)
            state.activeJobs.remove(mainSession.id)
            state.sendingMap[mainSession.id] = false
            return true
        }
        fun updatePlaceholder(content: String, isErr: Boolean = false, inTok: Long = 0L, outTok: Long = 0L) {
            // 취소한 뒤 뒤늦게 끝나는 하위 작업이 중단 표시를 진행 중으로 되돌리지 않게 함
            if (runJob?.isCancelled == true) return
            repo.updateUnsaved { list ->
                list.map { s ->
                    if (s.id != mainSession.id) s
                    else s.copy(messages = s.messages.map { m ->
                        if (m.id == placeholderId) m.copy(content = content, isError = isErr, inputTokens = inTok, outputTokens = outTok, timestamp = System.currentTimeMillis()) else m
                    })
                }
            }
        }

        fun updateChart(transform: (FlowChart) -> FlowChart) {
            repo.updateSession(mainSession.id) { s ->
                val current = s.flowChart ?: FlowChart()
                val next = transform(current)
                if (next != current) com.mbta.app.util.AppEvents.emit("flow") { flowDiffText(mainSession.id, current, next) }
                if (next == current) s else s.copy(flowChart = next)
            }
        }

        val job = scope.launch {
            runJob = coroutineContext[kotlinx.coroutines.Job]
            var totalIn = 0L
            var totalOut = 0L
            try {
                val isWebMain = effectiveMainConn.usesHiddenWebBridge()
                val isMainApi = !isWebMain &&
                    effectiveMainConn.kind != ConnectionKind.REMOTE_CONTROL &&
                    effectiveMainConn.kind != ConnectionKind.TERMUX_CLI
                val mainRules = if (isMainApi) suspendRunCatching { env.fetchGlobalRules() }.getOrDefault("").trim() else ""
                // 웹 모델·effort 설정은 이번 실행의 첫 요청에만 적용 (기록 유무로 정하면 취합 요청 때 적용돼 순서가 뒤바뀜)
                var mainTurns = 0

                suspend fun askMain(promptIn: String, hist: List<ChatMessage>): Pair<String, String?> {
                    val live = repo.sessions.find { it.id == mainSession.id } ?: mainSession
                    // 다른 AI 로 바꾼 뒤 첫 요청: 새 AI 가 앞 대화를 모르므로 이번 지시 전 대화 원문을 붙임
                    val carry = live.carryTranscript
                    // 압축·대화 비우기 뒤 첫 요청: 웹 창·브리지 대화를 새로 시작하고, history 를 안 읽는 웹·브리지에는 압축 요약을 붙임
                    val fresh = live.freshConversation
                    val freshCarry = if (fresh && (isWebMain || effectiveMainConn.kind == ConnectionKind.REMOTE_CONTROL)) com.mbta.app.chat.ContextCompaction.carryBlock(live.messages) else ""
                    val prompt = (if (carry) HandoffText.carryBlock(baseHistory) else "") + freshCarry + promptIn
                    val reqId = if (!isWebMain && effectiveMainConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else ""
                    if (reqId.isNotBlank()) repo.updateSession(mainSession.id) { it.copy(pendingRequestId = reqId) }
                    val mainReq = AgentRequest(
                        connection = effectiveMainConn,
                        requestId = reqId,
                        prompt = prompt,
                        webKey = webSessionKey(effectiveMainConn.id, mainSession.id),
                        conversationUrl = live.webConversationUrl,
                        webModel = mainSession.selectedModel,
                        webEffort = mainSession.selectedEffort,
                        applyWebSettings = ++mainTurns == 1,
                        history = hist,
                        sessionId = mainSession.id,
                        cwd = effectiveDir,
                        cliSessionId = live.cliSessionId,
                        effort = mainSession.selectedEffort,
                        skipPermissions = mainSession.skipPermissions,
                        systemPrompt = mainRules,
                        newConversation = fresh
                    )
                    val mainListener = object : AgentListener {
                        override fun onNotice(message: String, long: Boolean) = env.toast(message, long)
                    }
                    var reply = gateway.ask(mainReq, mainListener)
                    // 통신 오류 자동 재시도: 서브와 같게 아무 답도 못 받은 웹이 아닌 메인만 1번 (한도 초과·질문 대기는 다시 보내도 같아 뺌).
                    // Remote Control 은 같은 requestId 라 브리지가 기존 작업에 다시 붙으므로 두 번 실행되지 않음
                    if (!isWebMain && reply.error != null && !reply.heldForQuestion && reply.text.isBlank() && limitSourceOf(reply.error, "") == null) {
                        env.recordReplyUsage(effectiveMainConn, reply)
                        com.mbta.app.util.AppEvents.emit("main-retry") { "main=${mainSession.id.take(8)}" }
                        delay(WORKER_RETRY_DELAY_MS)
                        reply = gateway.ask(mainReq, mainListener)
                    }
                    if (reqId.isNotBlank()) repo.updateSession(mainSession.id) { it.copy(pendingRequestId = "") }
                    if (carry && reply.error == null && !reply.heldForQuestion) repo.updateSession(mainSession.id) { it.copy(carryTranscript = false) }
                    if (fresh && reply.error == null && !reply.heldForQuestion) repo.updateSession(mainSession.id) { it.copy(freshConversation = false) }
                    env.recordReplyUsage(effectiveMainConn, reply)
                    totalIn += reply.inputTokens
                    totalOut += reply.outputTokens
                    if (isWebMain && reply.conversationUrl != null) {
                        repo.updateSession(mainSession.id) { it.copy(webConversationUrl = reply.conversationUrl) }
                    } else if (reply.cliSessionId.isNotBlank()) {
                        repo.updateSession(mainSession.id) { it.copy(cliSessionId = reply.cliSessionId) }
                    }
                    return reply.text to reply.error
                }

                fun teamDesc() = workers.joinToString("\n") { w ->
                    val wConn = connections.find { it.id == w.connectionId }
                    val ai = wConn?.labelIn(connections) ?: "연결 없음"
                    val role = w.role.ifBlank { "역할 미지정" }
                    "- sessionId: \"${w.id}\" | 이름: \"${w.title}\" | 역할: \"$role\" | AI: \"$ai\""
                }
                /** 배분 규칙·팀 목록·차트·JSON 형식 (첫 계획과 라운드 취합이 같이 씀) */
                fun planGuide(): String = buildString {
                    append("[배분 규칙]\n")
                    append("- 사용자가 오케(서브 배분) 버튼으로 보낸 지시입니다. 메인이 직접 구현하거나 일반 답변으로 끝내지 말고 원칙적으로 서브에게 배분하세요.\n")
                    append("- 예외: 지시가 모호해 배분 자체가 불가능할 때만 assignments 를 비우고 directAnswer 에 <<ASK>> 확인 질문을 적으세요.\n")
                    append("- 엘리펀트-골드피쉬 원칙: 큰 작업은 플랜(.mbta/plans/<작업id>.md)을 기준으로 새 서브(newWorkers, 최대 $MAX_NEW_WORKERS 개)에게 깨끗하게 맡기고, 진행 중인 작업의 후속·연속 수정일 때만 기존 서브를 재사용합니다.\n")
                    append("- verify: test|adb 를 지정하면 앱이 자동으로 독립 평가 디버깅 세션을 실행합니다(반려 재시도 최대 2회). 별도 평가 서브를 수동으로 만들지 마세요(단순 문서·조회 작업은 none).\n")
                    append("- 한 단계는 한 서브만 맡습니다. 이미 담당 서브가 있는 단계는 그 서브에게 줍니다(앱이 강제).\n")
                    append("- APK 빌드·커밋·푸시·릴리즈 같은 저장소 작업은 서브에게 배분하지 않습니다(서브가 동시에 하면 기록이 꼬임). 필요하면 서브 작업이 모두 끝난 취합 단계에서 당신(메인)이 하거나 사용자에게 안내합니다.\n")
                    append("- 각 assignment 의 stepId 는 [프로젝트 흐름 차트]에 있거나 chart.add 로 새로 만드는 단계의 id 여야 합니다(없는 id 는 단계 표시 없이 실행됩니다).\n\n")
                    append("[새 서브에 쓸 수 있는 AI]\n")
                    append(env.enabledConnections().let { all -> all.joinToString("\n") { "- \"${it.labelIn(all)}\" (${it.kindBadge()})" } }.ifBlank { "(없음)" }).append("\n")
                    append("- 사용자가 특정 AI 를 지정했거나 다른 AI 의 검토·토론·디버깅이 필요할 때만 newWorkers 의 ai 에 위 이름을 적고, 아니면 비우세요(폴더 기본 AI 사용).\n\n")
                    append("[팀 세션 목록]\n").append(teamDesc().ifBlank { "(없음)" }).append("\n\n")
                    val chartNow = repo.sessions.find { it.id == mainSession.id }?.flowChart
                    append(FlowPatchParser.prompt(chartNow)).append("\n\n")
                    append("[출력 JSON 형식]\n")
                    append("""{"summary":"전체 작업 요약(1줄)","newWorkers":[{"key":"new1","title":"새 서브 이름(짧게)","role":"역할","ai":"사용할 AI 이름(선택)"}],"assignments":[{"sessionId":"세션ID 또는 newWorkers 의 key","role":"담당역할","task":"해당 세션에 전달할 구체적 작업 지시","scope":"수정 대상 파일/범위(선택)","acceptance":"완료 기준(선택)","stepId":"단계id","verify":"none|test|adb"}],"chart":{"add":[],"rename":[],"link":[],"archive":[]},"directAnswer":"지시가 모호해 확인 질문(<<ASK>>)이 꼭 필요할 때만 작성, 아니면 빈 문자열"}""")
                }
                val planPrompt = buildString {
                    append("당신은 작업 폴더($effectiveDir)의 메인 오케스트레이터입니다.\n")
                    append("당신은 명령·작업 분배·결과 취합만 합니다. 실제 작업은 서브 세션이 합니다.\n")
                    append("아래 팀 세션 목록을 보고 사용자 지시를 각 세션의 역할에 맞게 배분하세요.\n")
                    append("필요한 세션에만 배분하고, JSON 객체 하나만 출력하세요(설명·마크다운 금지).\n\n")
                    append("[사용자 지시]\n").append(promptText).append("\n\n")
                    append(planGuide())
                }

                var currentView = FolderPlanView(state = "running", summary = "", items = emptyList())
                var results: List<Pair<FolderPlanItem, String>> = emptyList()
                val createdWorkerIds = mutableSetOf<String>()
                if (carried != null) {
                    // 보관한 라운드 결과로 바로 취합 단계로 감 (계획·서브 실행은 이미 끝남)
                    val view = FolderPlanCodec.extract(carried.planBlock).first
                    val items = view?.items.orEmpty().map { if (it.sessionId in carried.failed) it.copy(status = "error") else it }
                    currentView = FolderPlanView(state = "running", summary = view?.summary.orEmpty(), items = items)
                    results = items.map { it to (carried.results[it.sessionId] ?: "(결과 없음)") }
                } else {
                    val (firstPlan, planErr) = if (presetPlan != null) presetPlan to null else askMain(planPrompt, baseHistory)
                    if (planErr != null) {
                        if (!releaseMain(clearWorkers = false)) return@launch
                        val planLimit = limitSourceOf(planErr, "")
                        if (planLimit != null) recordMainLimit(mainSession.id, text, planLimit)
                        updatePlaceholder(planLimit?.let { limitNotice(it, mainLimitAt(mainSession.id)) } ?: "❌ 배분 계획 실패: $planErr", isErr = true, inTok = totalIn, outTok = totalOut)
                        repo.save()
                        drainQueue()
                        return@launch
                    }

                    // 형식 오류 재요청: 배분 JSON 을 못 읽거나 배분 대상이 하나도 맞지 않으면 이유를 알려 다시 쓰게 함 (최대 [MAX_PLAN_REWRITES] 번)
                    var planRaw = firstPlan
                    var rewrites = 0
                    val keyMap = mutableMapOf<String, String>()
                    suspend fun rewritePlan(reason: String): Boolean {
                        if (rewrites >= MAX_PLAN_REWRITES) return false
                        rewrites++
                        updatePlaceholder("⏳ 배분 형식 오류로 메인에 다시 요청하는 중... ($rewrites/$MAX_PLAN_REWRITES)")
                        val prompt = buildString {
                            append("[배분 형식 오류] ").append(reason).append("\n")
                            append("방금 낸 답:\n").append(planRaw.take(3000)).append("\n\n")
                            append("아래 형식에 맞는 올바른 JSON 객체 하나만 다시 출력하세요(설명·마크다운 금지). 지시가 모호해 확인 질문이 꼭 필요할 때만 directAnswer 에 <<ASK>> 질문을 쓰세요.\n")
                            if (keyMap.isNotEmpty()) append("이미 만든 새 서브는 팀 목록에 있으니 newWorkers 는 비우고 그 sessionId 를 쓰세요.\n")
                            append("\n").append(planGuide())
                        }
                        val (raw, err) = askMain(prompt, baseHistory)
                        if (err != null) return false
                        planRaw = raw
                        return true
                    }
                    while (true) {
                        val reason = planFormatError(planRaw) ?: break
                        if (!rewritePlan(reason)) break
                    }

                    // 새 서브: 사용자가 서브마다 AI·모델을 고른 뒤(기본 = 폴더 서브 설정, 없으면 메인) 폴더에 만듦
                    val newSpecs = usedNewWorkers(planRaw, parseNewWorkers(planRaw))
                    if (newSpecs.isNotEmpty()) {
                        val latestMain = repo.sessions.find { it.id == mainSession.id } ?: mainSession
                        val subDef = resolveSubDefaults(latestMain, connections)
                        val defaultSubConn = subDef.connection ?: conn
                        val defaultSubModel = if (subDef.connection != null) subDef.model else mainSession.selectedModel
                        val defaultSubEffort = if (subDef.connection != null) subDef.effort else mainSession.selectedEffort
                        updatePlaceholder("⏳ 새 서브 ${newSpecs.size}개의 AI·모델 선택을 기다리는 중...")
                        env.notifyEvent(mainSession.id, "새 서브 ${newSpecs.size}개", "서브의 AI·모델을 골라 주세요", true, emptyList())
                        val enabled = env.enabledConnections()
                        val defaults = newSpecs.map { spec ->
                            val wanted = findConnectionByName(enabled, spec.ai, prefer = defaultSubConn)
                            if (wanted == null && spec.ai.isNotBlank()) env.toast("'${spec.ai}' AI 연결을 찾지 못해 기본 AI 로 엽니다", true)
                            if (wanted == null || wanted.id == defaultSubConn.id) defaultSubConn to defaultSubModel else wanted to initialModelFor(wanted)
                        }
                        val picks = env.pickNewWorkerModels(mainSession.id, newSpecs, defaults)
                        val created = newSpecs.mapIndexed { i, spec ->
                            val (pc, pm) = picks.getOrNull(i) ?: defaults[i]
                            val pe = if (pc.id == defaultSubConn.id && pm == defaultSubModel) defaultSubEffort else ""
                            AgentSession(
                                id = UUID.randomUUID().toString(),
                                projectId = mainSession.projectId,
                                title = spec.title.ifBlank { spec.role.ifBlank { "서브 ${i + 1}" } }.take(24),
                                connectionId = pc.id,
                                selectedModel = pm,
                                selectedEffort = pe,
                                workDir = folderKey,
                                role = spec.role.take(18)
                            ).also { keyMap[spec.key] = it.id }
                        }
                        repo.update { it + created }
                        createdWorkerIds.addAll(created.map { it.id })
                        workers = workers + created
                    }
                    // 한 단계는 한 서브만: 차트에서 이미 맡은 서브가 있으면 그 서브에게
                    val owners = stepOwners(repo.sessions.find { it.id == mainSession.id }?.flowChart, workers.map { it.id }.toSet())
                    // 차트에 없는 단계 id(상한 12개 초과·오타)는 단계 없이 실행: 없는 id 를 '한 단계는 한 서브'로 묶어 다른 서브의 일을 가로채지 않게
                    var patch = FlowPatchParser.parse(planRaw)
                    fun knownSteps(): Set<String> =
                        (repo.sessions.find { it.id == mainSession.id }?.flowChart ?: FlowChart()).apply(patch).steps.map { it.id }.toSet()
                    var parsedPlan = parsePlanJson(planRaw, workers, connections, keyMap, owners, knownSteps())
                    while (parsedPlan != null && parsedPlan.items.isEmpty() && planHasAssignments(planRaw) &&
                        rewritePlan("assignments 의 sessionId 가 팀 목록에 없거나 task 가 비어 있어 배분할 수 없습니다.")
                    ) {
                        patch = FlowPatchParser.parse(planRaw)
                        parsedPlan = parsePlanJson(planRaw, workers, connections, keyMap, owners, knownSteps())
                    }
                    if (!patch.isEmpty) {
                        repo.updateSession(mainSession.id) { s ->
                            val current = s.flowChart ?: FlowChart()
                            val next = current.apply(patch)
                            if (next == current) s else s.copy(flowChart = next, prevFlowChart = s.flowChart)
                        }
                    }
                    if (parsedPlan == null || parsedPlan.items.isEmpty()) {
                        // 차트만 바꾼 답은 JSON 대신 요약을 보여 줌. 다시 요청해도 못 읽으면 깨진 JSON 대신 오류로 보임
                        val formatErr = planFormatError(planRaw)
                        // 배분하려 했지만 대상 세션·작업이 맞지 않아 끝내 못 보냄: 깨진 JSON 을 답처럼 보이지 않게 오류로
                        val unusable = formatErr == null && planHasAssignments(planRaw)
                        val direct = formatErr?.let { "❌ 메인 배분을 읽지 못했습니다($rewrites 번 다시 요청): $it" }
                            ?: (if (unusable) "❌ 메인 배분의 sessionId 가 팀에 없거나 task 가 비어 있어 보내지 못했습니다($rewrites 번 다시 요청)." else null)
                            ?: parsedPlan?.directAnswer?.ifBlank { null }
                            ?: parsedPlan?.summary?.takeIf { it.isNotBlank() && !patch.isEmpty }
                            ?: mainReplyForDisplay(planRaw).ifBlank { "(응답 없음)" }
                        if (!releaseMain(clearWorkers = false)) return@launch
                        updatePlaceholder(direct, isErr = formatErr != null || unusable, inTok = totalIn, outTok = totalOut)
                        repo.save()
                        drainQueue()
                        return@launch
                    }

                    // 배분받은 팀원이 압축 중이면 끝날 때까지 기다림 (압축이 새 대화로 바꾸는 중에 지시가 섞이지 않게, 최대 3분)
                    val assignedIds = parsedPlan.items.map { it.sessionId }.toSet()
                    // 질문 대기 중인 서브에 새 일을 주면 예전 보관분에서 그 서브는 대체된 것으로 정리 (결과를 새 라운드와 섞지 않음)
                    state.supersedeDeferred(mainSession.id, assignedIds)
                    // 줄 서 있던 다시 보내기에서 이번에 새 지시를 받은 단계는 뺌
                    kotlin.run {
                        val assignedSteps = parsedPlan.items.flatMap { it.chartSteps() }.toSet()
                        val q = queueOfMain(mainSession.id)
                        val titles = (repo.sessions.find { it.id == mainSession.id }?.flowChart?.steps ?: emptyList()).associate { it.id to it.title }
                        val cleaned = queueWithoutRetrySteps(q, assignedSteps, titles)
                        if (cleaned != q) setQueueOf(mainSession.id, cleaned)
                    }
                    if (assignedIds.any { state.compactingSince.containsKey(it) }) {
                        updatePlaceholder("⏳ 팀원 컨텍스트 압축이 끝나길 기다리는 중...")
                        withTimeoutOrNull(180_000L) { while (assignedIds.any { state.compactingSince.containsKey(it) }) delay(500) }
                    }

                    // 1. 배분 결과를 실행 상태로 바로 표시
                    val planMutex = Mutex()
                    currentView = FolderPlanView(
                        state = "running",
                        summary = parsedPlan.summary.ifBlank { "${parsedPlan.items.size}개 세션에 작업 배분" },
                        items = parsedPlan.items.map { it.copy(status = "running") }
                    )
                    updatePlaceholder(FolderPlanCodec.encode(currentView) + "\n\n🔄 팀 세션이 작업 중입니다...")
                    state.folderActiveWorkerIds[mainSession.id] = currentView.items.map { it.sessionId }.toSet()
                    updateChart { chart ->
                        currentView.items.fold(chart) { c, item -> item.chartSteps().fold(c) { cc, st -> cc.assign(st, item.sessionId, item.task, placeholderId) } }
                    }

                    /** 배분 글을 넣지 못하고 실패로 끝냄: 그 지시를 기록해 두어 단계를 터치·자동으로 다시 보낼 수 있게 함 */
                    fun markUndelivered(item: FolderPlanItem) = updateChart { c ->
                        item.chartSteps().fold(c) { cc, st -> cc.finish(st, item.sessionId, placeholderId, FLOW_FAILED).setUndelivered(st, item.sessionId, placeholderId, item.task) }
                    }
                    val webLock = Mutex()
                    // 같은 폴더를 쓰는 CLI 서브는 한 번에 하나만 실행 (워크트리 격리가 없어 동시에 같은 파일을 고치지 않도록)
                    val dirLocks = HashMap<String, Mutex>()
                    fun dirLock(dir: String): Mutex = synchronized(dirLocks) { dirLocks.getOrPut(normalizedFolderKey(dir)) { Mutex() } }
                    val planned = currentView.items
                    results = coroutineScope {
                        planned.map { item ->
                            async {
                                val worker = repo.sessions.find { it.id == item.sessionId }
                                val wConn = worker?.let { w -> enabled.find { it.id == w.connectionId } ?: connections.find { it.id == w.connectionId } }
                                if (worker == null || wConn == null) {
                                    markUndelivered(item)
                                    planMutex.withLock {
                                        currentView = currentView.copy(items = currentView.items.map {
                                            if (it.sessionId == item.sessionId) it.copy(status = "error") else it
                                        })
                                        updatePlaceholder(FolderPlanCodec.encode(currentView))
                                    }
                                    return@async item to "연결을 찾을 수 없습니다."
                                }
                                // 다른 일(앞 라운드·이어받는 중인 작업 등)로 응답 중이면 끝날 때까지 기다린 뒤 보냄 (실패로 끝내지 않음)
                                var busyWaited = 0L
                                while (state.sendingMap[worker.id] == true && busyWaited < busyWaitMs) {
                                    delay(BUSY_POLL_MS)
                                    busyWaited += BUSY_POLL_MS
                                }
                                if (state.sendingMap[worker.id] == true) {
                                    // 끝내 응답 중: 겹쳐 보내지 않고 건너뛰어 메인 취합에 알림
                                    markUndelivered(item)
                                    planMutex.withLock {
                                        currentView = currentView.copy(items = currentView.items.map {
                                            if (it.sessionId == item.sessionId) it.copy(status = "error") else it
                                        })
                                        updatePlaceholder(FolderPlanCodec.encode(currentView))
                                    }
                                    return@async item to WORKER_BUSY
                                }
                                if (!worker.rolePinnedByUser && worker.role.isBlank() && item.role.isNotBlank()) {
                                    repo.updateSession(worker.id) { it.copy(role = item.role.take(18)) }
                                }
                                val wUserMsg = ChatMessage(
                                    // 이 실행의 배분 글을 나중에 알아볼 수 있게 실행·서브로 정한 id (실패 단계를 다시 보낼 때 같은 실행인지 확인)
                                    id = dispatchMessageId(placeholderId, worker.id),
                                    role = MessageRole.USER,
                                    content = "[메인 배분 · ${item.role.ifBlank { worker.title }}]\n${item.task}"
                                )
                                val wPhId = "msg_${UUID.randomUUID()}"
                                com.mbta.app.util.AppEvents.emit("sub-dispatch") { "main=${mainSession.id.take(8)} sub=${item.sessionId.take(8)} steps=${item.chartSteps().joinToString(",")} run=${wPhId.takeLast(6)}" }
                                val wPh = ChatMessage(
                                    id = wPhId,
                                    role = MessageRole.ASSISTANT,
                                    content = "⏳ 배분된 작업을 실행 중...",
                                    agentName = wConn.labelIn(connections)
                                )
                                val wHistory = worker.messages
                                val isWebW = wConn.usesHiddenWebBridge()
                                val wReqId = if (!isWebW && wConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else ""
                                repo.updateSession(worker.id) {
                                    it.copy(
                                        messages = it.messages + wUserMsg + wPh,
                                        pendingRequestId = wReqId.ifBlank { it.pendingRequestId }
                                    )
                                }
                                state.sendingMap[worker.id] = true

                                var resultText = ""
                                var finalStatus = "done"
                                var asked = false
                                var limited = false
                                var limitAt: Long? = null
                                val wJob = coroutineContext[kotlinx.coroutines.Job]
                                if (wJob != null) state.activeJobs[worker.id] = wJob
                                try {
                                    val modelFinal = modelWithEffort(worker.selectedModel, worker.selectedEffort, availableModelsFor(wConn))
                                    val effWConn = if (modelFinal.isNotBlank()) wConn.copy(model = modelFinal) else wConn
                                    val wDir = worker.effectiveWorkDir(effectiveDir)
                                    val verifyLevel = VerifyLevel.parse(item.verify.ifBlank { "none" })
                                    val planId = "${placeholderId.takeLast(8)}_${item.stepId.ifBlank { worker.id.take(6) }}"
                                    val savedPlanPath = suspendRunCatching {
                                        env.writePlanFile(
                                            wDir,
                                            TaskPlan(
                                                id = planId,
                                                title = item.role.ifBlank { worker.title },
                                                goal = item.task,
                                                scope = item.scope,
                                                acceptance = item.acceptance,
                                                verify = verifyLevel
                                            )
                                        )
                                    }.getOrNull()
                                    val taskBody = if (!savedPlanPath.isNullOrBlank()) {
                                        PlanFileStore.formatWorkerDirective(savedPlanPath, item.task, verifyLevel)
                                    } else {
                                        item.task
                                    }
                                    val isCliW = wConn.kind == ConnectionKind.REMOTE_CONTROL || wConn.kind == ConnectionKind.TERMUX_CLI
                                    // 브리지 CLI(REMOTE_CONTROL)는 no_ship=true 로 NO_SHIP_RULE·VERDICT_MEANING 을 시스템 프롬프트에 주입하므로 중복 제거
                                    val subRuleSuffix = if (wConn.kind == ConnectionKind.REMOTE_CONTROL) "" else SUB_GUARD_RULE + SUB_VERDICT_RULE
                                    // API 서브도 메인처럼 전역 규칙을 받음 (웹·CLI 는 자기 설정 파일·대화에서 읽음)
                                    val wRules = if (!isWebW && !isCliW) suspendRunCatching { env.fetchGlobalRules() }.getOrDefault("").trim() else ""
                                    val req = AgentRequest(
                                        connection = effWConn,
                                        requestId = wReqId,
                                        // 끝에 판정 줄을 쓰게 해 메인이 취합 때 완료·막힘·실패를 구분
                                        // 다른 AI 로 바꾼 뒤 첫 작업이면 앞 대화 원문을 붙임
                                        // 압축 뒤 첫 작업이면(웹·브리지) 압축 요약을 붙이고 새 대화로 시작
                                        prompt = (if (worker.carryTranscript) HandoffText.carryBlock(wHistory) else "") +
                                            (if (worker.freshConversation && (isWebW || wConn.kind == ConnectionKind.REMOTE_CONTROL)) com.mbta.app.chat.ContextCompaction.carryBlock(worker.messages) else "") +
                                            taskBody + subRuleSuffix,
                                        webKey = webSessionKey(effWConn.id, worker.id),
                                        conversationUrl = worker.webConversationUrl,
                                        webModel = worker.selectedModel,
                                        webEffort = worker.selectedEffort,
                                        history = wHistory,
                                        sessionId = worker.id,
                                        cwd = wDir,
                                        cliSessionId = worker.cliSessionId,
                                        effort = worker.selectedEffort,
                                        skipPermissions = worker.skipPermissions,
                                        noShip = true,
                                        systemPrompt = wRules,
                                        newConversation = worker.freshConversation
                                    )
                                    // 웹 질문 카드는 그 세션 화면과 폴더 메인창의 질문창에 띄움 (일반 대화와 같은 방식)
                                    val wListener = object : AgentListener {
                                        override fun onQuestion(json: String?) {
                                            if (json == null) state.webQuestionMap.remove(worker.id) else state.webQuestionMap[worker.id] = json
                                            // 흐름 차트에도 '질문 대기' 로 보임 (답하면 다시 진행)
                                            updateChart { if (json == null) it.resumeAsking(worker.id) else it.askSession(worker.id) }
                                        }
                                    }
                                    if (isWebW) waitWebQuestion(worker.id, req.webKey)
                                    suspend fun send() = if (isWebW) {
                                        webLock.withLock { gateway.ask(req, wListener) }
                                    } else if (isCliW && wDir.isNotBlank()) {
                                        dirLock(wDir).withLock { gateway.ask(req, wListener) }
                                    } else {
                                        gateway.ask(req, wListener)
                                    }
                                    var reply = send()
                                    // 통신 오류 자동 재시도: 아무 답도 못 받은 CLI·API 서브만 1번 (웹은 같은 글이 두 번 올라갈 수 있어 뺌).
                                    // 브리지는 같은 requestId 면 새로 실행하지 않고 기존 작업에 다시 붙으므로 두 번 실행되지 않음
                                    // 사용 한도 초과는 통신 오류가 아니라 다시 보내도 같으므로 재시도하지 않음
                                    if (!isWebW && reply.error != null && !reply.heldForQuestion && reply.text.isBlank() && limitSourceOf(reply.error, "") == null) {
                                        env.recordReplyUsage(effWConn, reply)
                                        delay(WORKER_RETRY_DELAY_MS)
                                        reply = send()
                                    }
                                    env.recordReplyUsage(effWConn, reply)
                                    if (worker.carryTranscript && reply.error == null && !reply.heldForQuestion) {
                                        repo.updateSession(worker.id) { it.copy(carryTranscript = false) }
                                    }
                                    if (worker.freshConversation && reply.error == null && !reply.heldForQuestion) {
                                        repo.updateSession(worker.id) { it.copy(freshConversation = false) }
                                    }
                                    if (reply.heldForQuestion) {
                                        // 앞서 남은 질문 카드에 답이 없어 보내지 못함 → 완료로 보지 않음
                                        finalStatus = "error"
                                        asked = true
                                        resultText = "❓ 서브 세션의 질문에 답이 없어 작업을 보내지 못했습니다. 그 세션에서 질문에 답한 뒤 다시 지시하세요."
                                    } else if (limitSourceOf(reply.error, reply.text) != null) {
                                        // 사용 한도 초과: 실패·막힘으로 보이지 않게 문구를 분명히 하고 카드에는 ⏳(기다림)로 보임
                                        finalStatus = "error"
                                        limited = true
                                        val src = limitSourceOf(reply.error, reply.text).orEmpty()
                                        // 리셋 뒤 자동 재개: 재개 횟수 한도 안에서만 예약
                                        limitAt = if (worker.limitResumeTries + 1 <= MAX_LIMIT_RESUMES) com.mbta.app.model.limitResumeAt(src, clock()) else null
                                        resultText = limitNotice(src, limitAt)
                                    } else if (reply.error != null) {
                                        finalStatus = "error"
                                        resultText = reply.error
                                    } else if (com.mbta.app.agent.hasActiveAskMarker(reply.text)) {
                                        // 답이 질문으로 끝남: 완료가 아니라 사용자 답을 기다리는 중
                                        asked = true
                                        resultText = "$ASKED_RESULT_PREFIX(사용자 답 필요, 완료 아님).\n" + reply.text
                                    } else {
                                        resultText = reply.text.ifBlank { "(응답 없음)" }
                                        // 서브 스스로 막힘·실패로 판정하면 완료로 보이지 않게
                                        if (subVerdict(reply.text) in setOf("막힘", "실패")) finalStatus = "error"
                                    }
                                    if (!savedPlanPath.isNullOrBlank()) {
                                        suspendRunCatching {
                                            env.appendPlanSection(wDir, planId, "구현 결과 ($finalStatus)", resultText.take(1500))
                                        }
                                    }
                                    var latestReply = reply
                                    // 평가 골드피쉬(독립 디버깅 세션): 구현 대화 맥락 없이 플랜 기준 PASS/FAIL 판정 (반려 최대 2회 재구현)
                                    if (finalStatus == "done" && !asked && !limited && EvaluatorPolicy.shouldEvaluate(verifyLevel)) {
                                        var rejectCount = 0
                                        while (true) {
                                            val diffStat = suspendRunCatching { env.fetchDiffStat(wDir) }.getOrDefault("")
                                            val evalPrompt = EvaluatorPolicy.buildEvaluatorPrompt(
                                                planRelPath = savedPlanPath.orEmpty(),
                                                verify = verifyLevel,
                                                diffStat = diffStat,
                                                attempt = rejectCount + 1,
                                                fallbackGoal = if (savedPlanPath.isNullOrBlank()) item.task else "",
                                                implementationSummary = if (savedPlanPath.isNullOrBlank()) resultText else ""
                                            )
                                            val evalReq = AgentRequest(
                                                connection = effWConn,
                                                requestId = if (!isWebW && effWConn.kind == ConnectionKind.REMOTE_CONTROL) "eval_${UUID.randomUUID()}" else "",
                                                prompt = evalPrompt,
                                                webKey = webSessionKey(effWConn.id, "eval_${UUID.randomUUID()}"),
                                                webModel = worker.selectedModel,
                                                webEffort = worker.selectedEffort,
                                                history = emptyList(),
                                                sessionId = "eval_${UUID.randomUUID()}",
                                                cwd = wDir,
                                                cliSessionId = "",
                                                effort = worker.selectedEffort,
                                                skipPermissions = worker.skipPermissions,
                                                noShip = true,
                                                systemPrompt = wRules,
                                                newConversation = true
                                            )
                                            val evalReply = if (isWebW) {
                                                webLock.withLock { gateway.ask(evalReq) }
                                            } else if (isCliW && wDir.isNotBlank()) {
                                                dirLock(wDir).withLock { gateway.ask(evalReq) }
                                            } else {
                                                gateway.ask(evalReq)
                                            }
                                            env.recordReplyUsage(effWConn, evalReply)
                                            if (evalReply.error != null) {
                                                resultText = "$resultText\n\n[평가 디버깅 세션 오류 — 수동 확인 권장: ${evalReply.error}]"
                                                break
                                            }
                                            val evalRes = EvaluatorPolicy.parseVerdict(evalReply.text)
                                            if (evalRes.verdict == EvalVerdict.PASS) {
                                                if (!savedPlanPath.isNullOrBlank()) {
                                                    suspendRunCatching {
                                                        env.appendPlanSection(wDir, planId, "평가 통과 (#${rejectCount + 1})", evalRes.summary.ifBlank { "PASS" })
                                                    }
                                                }
                                                break
                                            }
                                            if (evalRes.verdict == EvalVerdict.UNKNOWN) {
                                                val snippet = evalReply.text.trim().take(300).ifBlank { "(판정 형식 없음)" }
                                                resultText = "$resultText\n\n[평가 판정 불명확 — 수동 확인 권장]\n$snippet"
                                                if (!savedPlanPath.isNullOrBlank()) {
                                                    suspendRunCatching {
                                                        env.appendPlanSection(wDir, planId, "평가 판정 불명확 (#${rejectCount + 1})", snippet)
                                                    }
                                                }
                                                break
                                            }
                                            // FAIL (반려)
                                            rejectCount++
                                            val fb = evalRes.feedback.ifBlank { evalRes.summary.ifBlank { "평가 반려" } }
                                            if (!savedPlanPath.isNullOrBlank()) {
                                                suspendRunCatching {
                                                    env.appendPlanSection(wDir, planId, "평가 반려 #$rejectCount", fb)
                                                }
                                            }
                                            if (!EvaluatorPolicy.canRetryAfterReject(rejectCount - 1)) {
                                                finalStatus = "error"
                                                resultText = "$resultText\n\n[평가 반려 ${rejectCount}회 초과 — 사용자 확인 필요]\n$fb"
                                                break
                                            }
                                            // 반려 피드백으로 구현 재시도 (이전 구현 세션의 cliSessionId·conversationUrl 이어감)
                                            val retryReq = req.copy(
                                                requestId = if (!isWebW && effWConn.kind == ConnectionKind.REMOTE_CONTROL) "req_${UUID.randomUUID()}" else "",
                                                prompt = "[평가 디버깅 세션 반려 피드백 #$rejectCount]\n$fb\n\n위 피드백을 반영해 수정하고 다시 보고하세요.$subRuleSuffix",
                                                cliSessionId = latestReply.cliSessionId.ifBlank { req.cliSessionId },
                                                conversationUrl = latestReply.conversationUrl ?: req.conversationUrl,
                                                newConversation = false
                                            )
                                            val retryReply = if (isWebW) {
                                                webLock.withLock { gateway.ask(retryReq, wListener) }
                                            } else if (isCliW && wDir.isNotBlank()) {
                                                dirLock(wDir).withLock { gateway.ask(retryReq, wListener) }
                                            } else {
                                                gateway.ask(retryReq, wListener)
                                            }
                                            env.recordReplyUsage(effWConn, retryReply)
                                            latestReply = retryReply
                                            if (retryReply.error != null) {
                                                finalStatus = "error"
                                                resultText = retryReply.error
                                                break
                                            }
                                            if (com.mbta.app.agent.hasActiveAskMarker(retryReply.text)) {
                                                asked = true
                                                resultText = "$ASKED_RESULT_PREFIX(사용자 답 필요, 완료 아님).\n" + retryReply.text
                                                break
                                            }
                                            resultText = retryReply.text.ifBlank { resultText }
                                            if (subVerdict(retryReply.text) in setOf("막힘", "실패")) {
                                                finalStatus = "error"
                                                break
                                            }
                                            if (!savedPlanPath.isNullOrBlank()) {
                                                suspendRunCatching {
                                                    env.appendPlanSection(wDir, planId, "재구현 결과 #$rejectCount", resultText.take(1500))
                                                }
                                            }
                                        }
                                    }
                                    val finalMsg = ChatMessage(
                                        id = wPhId,
                                        role = MessageRole.ASSISTANT,
                                        content = resultText,
                                        inputTokens = latestReply.inputTokens,
                                        outputTokens = latestReply.outputTokens,
                                        agentName = effWConn.labelIn(connections),
                                        isError = finalStatus == "error"
                                    )
                                    repo.updateSession(worker.id) { s ->
                                        s.copy(
                                            messages = s.messages.map { m -> if (m.id == wPhId) finalMsg else m },
                                            webConversationUrl = latestReply.conversationUrl ?: reply.conversationUrl ?: s.webConversationUrl,
                                            cliSessionId = latestReply.cliSessionId.ifBlank { reply.cliSessionId }.ifBlank { s.cliSessionId },
                                            limitResumeTries = if (finalStatus == "done") 0 else s.limitResumeTries,
                                            pendingRequestId = ""
                                        )
                                    }
                                } catch (_: CancellationException) {
                                    finalStatus = "cancelled"
                                    resultText = "중단되었습니다."
                                    throw CancellationException()
                                } catch (e: Exception) {
                                    finalStatus = "error"
                                    resultText = internalErrorText(e)
                                    repo.updateSession(worker.id) { s ->
                                        s.copy(messages = s.messages.map { m ->
                                            if (m.id == wPhId) m.copy(content = resultText, isError = true) else m
                                        })
                                    }
                                } finally {
                                    // 이 서브의 현재 작업이 이 실행일 때만 표시를 풂 (정지 뒤 새로 시작한 일의 '응답 중'을 지우지 않게)
                                    val curW = state.activeJobs[worker.id]
                                    if (curW == null || curW === wJob) {
                                        state.activeJobs.remove(worker.id)
                                        state.sendingMap[worker.id] = false
                                    }
                                    if (finalStatus == "cancelled") state.webQuestionMap.remove(worker.id)
                                    // 서브가 끝났는데 아직 안 열어 봤으면 '완료(새 결과)' 로 남김 (안 그러면 확인 전인데도 쉬는 표시가 됨)
                                    else if (!env.isSessionInView(worker.id)) state.unreadDoneSessions[worker.id] = true
                                    val flowStatus = when {
                                        asked && finalStatus != "cancelled" -> FLOW_ASKING
                                        finalStatus == "done" -> FLOW_DONE
                                        finalStatus == "cancelled" -> FLOW_STOPPED
                                        else -> FLOW_FAILED
                                    }
                                    com.mbta.app.util.AppEvents.emit("sub-result") { "sub=${worker.id.take(8)} status=$flowStatus limited=$limited resumeAt=${limitAt ?: 0L} kind=${if (flowStatus == FLOW_FAILED) com.mbta.app.model.classifyFailure(resultText) else "-"} len=${resultText.length}" }
                                    updateChart { c -> item.chartSteps().fold(c) { cc, st -> cc.finish(st, item.sessionId, placeholderId, flowStatus) } }
                                    if (limited) {
                                        // 한도로 멈춘 단계: 재개 시각을 기록(없으면 0) 하고 이 서브의 한도 재개 횟수를 올림
                                        updateChart { c -> item.chartSteps().fold(c) { cc, st -> cc.setResumeAt(st, item.sessionId, placeholderId, limitAt ?: 0L) } }
                                        repo.updateSession(worker.id) { it.copy(limitResumeTries = it.limitResumeTries + 1) }
                                    }
                                    planMutex.withLock {
                                        currentView = currentView.copy(items = currentView.items.map {
                                            if (it.sessionId == item.sessionId) it.copy(status = if (limited) "limit" else finalStatus) else it
                                        })
                                        updatePlaceholder(FolderPlanCodec.encode(currentView))
                                    }
                                }
                                // 폴더 작업 중에 그 서브 세션에 쌓인 글을 이어서 보냄 (질문 대기면 답한 뒤에)
                                if (!asked) drainQueueOf(worker.id, wConn)
                                item to resultText
                            }
                        }.mapIndexed { i, d ->
                            // 서브 하나만 정지한 경우: 전체를 끝내지 않고 중단으로 기록한 뒤 나머지 결과로 취합
                            try {
                                d.await()
                            } catch (_: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                planned[i] to WORKER_STOPPED
                            }
                        }
                    }

                }
                // 3. 메인 AI 취합: 남은 일이 있으면 다음 배분(다음 라운드), 다 끝났으면 최종 보고
                val anyAsking = results.any { (_, res) -> res.startsWith("❓") }
                val hasQueued = (state.queuedPromptsMap[mainSession.id] ?: repo.sessions.find { it.id == mainSession.id }?.queuedPrompts).orEmpty().any { !isRetryQueueText(it) }
                val failedIds = currentView.items.filter { it.status == "error" || it.status == "cancelled" || it.status == "limit" }.map { it.sessionId }.toSet()
                // 질문(<<ASK>>)으로 멈춘 서브가 있으면 취합·다음 라운드를 미룸: 끝난 결과를 보관하고, 모두 답해 끝나면 한 번에 취합 (`trackSubAnswer`)
                val askedItems = results.filter { (_, res) -> res.startsWith(ASKED_RESULT_PREFIX) }.map { it.first }
                if (askedItems.isNotEmpty() && !hasQueued) {
                    currentView = currentView.copy(state = "done")
                    com.mbta.app.util.AppEvents.emit("round-deferred") { "main=${mainSession.id.take(8)} round=$round asking=${askedItems.size}" }
                    state.deferredRounds[placeholderId] = DeferredRound(
                        id = placeholderId, mainId = mainSession.id, round = round, text = promptText, planBlock = FolderPlanCodec.encode(currentView),
                        results = results.filter { (item, _) -> askedItems.none { it.sessionId == item.sessionId } }.associate { (item, res) -> item.sessionId to res },
                        failed = failedIds, pending = askedItems.map { it.sessionId }.toSet()
                    )
                    val names = askedItems.joinToString(", ") { "'${it.title}'" }
                    if (!releaseMain()) return@launch
                    updatePlaceholder(
                        FolderPlanCodec.encode(currentView) + "\n\n❓ 서브 $names 의 질문 답 대기 중... (그 서브에서 답하면 끝난 결과와 합쳐 취합합니다)",
                        inTok = totalIn, outTok = totalOut
                    )
                    repo.save()
                    if (!env.isSessionInView(mainSession.id)) state.unreadDoneSessions[mainSession.id] = true
                    env.notifyEvent(mainSession.id, "❓ 서브 질문 답 필요", "$names 의 질문에 답해 주세요", true, emptyList())
                    // 줄 선 글(다시 보내기 표식 포함)이나 준비된 보관분이 있으면 이어서 보냄 (다음 실행까지 기다리지 않게)
                    drainQueue()
                    return@launch
                }
                // 모든 서브가 실패하면 다음 라운드로 넘어가지 않고 이유만 보고
                val allFailed = !anyAsking && results.isNotEmpty() && results.all { (item, _) -> item.sessionId in failedIds }
                val mayContinue = !anyAsking && !hasQueued && !allFailed && round < MAX_ROUNDS
                val summaryPrompt = buildString {
                    append("아래는 팀 세션들이 각자 수행한 결과입니다 (라운드 $round).\n")
                    append("원래 지시: ").append(promptText).append("\n\n")
                    results.forEach { (item, res) ->
                        append("### ${item.title} (${item.role})\n").append(res.take(2500)).append("\n\n")
                    }
                    if (allFailed) {
                        append("모든 서브가 실패했습니다. 다음 배분은 하지 말고(JSON 을 내지 마세요), 실패 원인을 간단히 요약하고 사용자 확인이 필요하다고 보고하세요.")
                        append(" 한도 초과(⏳)로 끝난 서브는 실패가 아니라 리셋 뒤 다시 보내면 된다고 안내하세요.")
                    } else if (mayContinue) {
                        append("각 결과 마지막의 [결과] 줄(완료·막힘·실패)을 보고 결과를 취합하세요. 본문에 '확인하지 못함'이 적혀 있어도 [결과] 가 완료면 완료로 보세요(막힘은 사용자 결정·외부 조치가 필요할 때만). 남은 작업이 있으면 아래 JSON 형식으로 다음 배분만 출력하고(설명 금지), ")
                        append("모두 끝났으면 JSON 없이 사용자에게 최종 결과를 간결하게 종합 보고하세요.\n\n")
                        append(planGuide())
                    } else {
                        append("사용자에게 결과를 간결하게 종합 보고하세요.")
                        if (round >= MAX_ROUNDS) append(" 자동 반복 한도($MAX_ROUNDS 라운드)에 도달했으니 남은 일이 있으면 사용자에게 알리세요.")
                        if (anyAsking) append(" 질문에 사용자 답을 기다리는 서브가 있으면 그 사실을 알리세요(사용자가 그 서브에서 답하면 이어서 진행됩니다).")
                    }
                }
                val (finalAns, finalErr) = askMain(summaryPrompt, emptyList())
                // 깨진 배분 JSON 도 다음 라운드로 넘겨 형식 오류 재요청을 거치게 함 (사용자에게 깨진 JSON 을 보고로 보이지 않게)
                val nextPlan = finalAns.takeIf { mayContinue && finalErr == null && (planHasAssignments(it) || planFormatError(it) != null) }
                currentView = currentView.copy(state = "done")
                // 취합이 성공하면 한도 재개 횟수를 되돌림
                if (finalErr == null) repo.updateSession(mainSession.id) { it.copy(limitResumeTries = 0) }
                // 통신 오류로 끝난 취합(재시도 뒤에도): 서브 결과를 잃지 않게 다시 취합할 글로 큐에 남김 (곧바로 다시 보내 오류를 되풀이하지 않게 자동으로는 보내지 않음)
                val recollect = if (finalErr != null && limitSourceOf(finalErr, "") == null && results.isNotEmpty()) recollectNote(promptText, results) else null
                val reportText = if (nextPlan != null) "🔁 라운드 $round 취합 → 다음 배분 (라운드 ${round + 1}/$MAX_ROUNDS)"
                    else finalErr?.let { e -> limitSourceOf(e, "")?.let { src -> recordMainLimit(mainSession.id, text, src); limitNotice(src, mainLimitAt(mainSession.id)) } ?: "❌ 취합 오류: $e${if (recollect != null) "\n\n$RECOLLECT_KEPT_NOTICE" else ""}" } ?: mainReplyForDisplay(finalAns).ifBlank { "작업이 완료되었습니다." }
                val finalBody = FolderPlanCodec.encode(currentView) + "\n\n" + reportText
                com.mbta.app.util.AppEvents.emit("orch-run-end") { "main=${mainSession.id.take(8)} round=$round err=${finalErr != null} next=${nextPlan != null}" }
                if (!releaseMain()) return@launch
                updatePlaceholder(finalBody, isErr = finalErr != null, inTok = totalIn, outTok = totalOut)
                // 취합이 정상 종료되면 이번 실행에서 새로 만든 단명 서브(골드피쉬) 중 완료된 서브는 자동 아카이브
                if (finalErr == null && nextPlan == null && !anyAsking && createdWorkerIds.isNotEmpty()) {
                    val doneCreated = createdWorkerIds.filter { it !in failedIds }.toSet()
                    val archived = archiveCompletedFolderSubs(repo.sessions, folderKey, doneCreated) { state.sendingMap[it] == true }
                    if (archived.archivedIds.isNotEmpty()) repo.update { archived.sessions }
                }
                repo.save()
                if (nextPlan != null) {
                    val latest = repo.sessions.find { it.id == mainSession.id } ?: mainSession
                    run(latest, conn, "🔁 다음 라운드 (자동 ${round + 1}/$MAX_ROUNDS)", carried?.text ?: text, round + 1, nextPlan)
                    return@launch
                }
                if (!env.isSessionInView(mainSession.id)) state.unreadDoneSessions[mainSession.id] = true
                env.notifyEvent(mainSession.id, "✅ 폴더 오케스트레이션 완료", currentView.summary.take(120), false, emptyList())
                // 다음 지시가 없으면 쉬는 동안 길어진 팀 세션을 압축 (다음 지시가 있으면 다음에 쉴 때)
                val drained = drainQueue()
                // 다시 취합할 글은 줄 선 글을 보낸 뒤에 넣어 곧바로 나가지 않게 함 (사용자가 큐에서 보내거나 다음 일이 끝난 뒤 나감)
                if (recollect != null) setQueueOf(mainSession.id, queueWithUserPrompt(queueOfMain(mainSession.id), recollect))
                if (!drained) compactor?.compactFolder(repo.sessions.find { it.id == mainSession.id } ?: mainSession, onlyLong = true)
            } catch (_: CancellationException) {
                // 메인 정지(또는 앱 종료)로 전체가 끝남: 이 실행의 카드와 차트를 닫음
                repo.updateSession(mainSession.id) { s ->
                    s.copy(
                        messages = s.messages.map { m ->
                            if (m.id != placeholderId) m
                            else InterruptedMessages.closeFolder(m.content, InterruptedMessages.CANCELLED)?.let { m.copy(content = it) } ?: m
                        },
                        flowChart = s.flowChart?.stopRunning(placeholderId)
                    )
                }
                releaseMain()
            } catch (e: Exception) {
                // 그 밖의 예외: 전송 중 표시를 풀고 카드·차트를 닫은 뒤 오류를 남김 (앱이 죽거나 '작업 중'으로 멈추지 않게)
                val err = internalErrorText(e)
                repo.updateSession(mainSession.id) { s ->
                    s.copy(
                        messages = s.messages.map { m ->
                            if (m.id != placeholderId) m
                            else m.copy(content = listOfNotNull(InterruptedMessages.closeFolder(m.content, InterruptedMessages.CANCELLED), "❌ $err").joinToString("\n\n"), isError = true)
                        },
                        flowChart = s.flowChart?.stopRunning(placeholderId)
                    )
                }
                if (releaseMain()) {
                    env.notifyEvent(mainSession.id, "❌ 폴더 오케스트레이션 오류", err, true, emptyList())
                    drainQueue()
                }
            }
        }
        // 실행이 이미 끝났으면(곧바로 끝난 경우) 끝난 작업을 남기지 않음
        if (!job.isCompleted) state.activeJobs[mainSession.id] = job
    }

    private data class ParsedPlan(
        val summary: String,
        val directAnswer: String,
        val items: List<FolderPlanItem>
    )

    private fun parsePlanJson(
        raw: String, workers: List<AgentSession>, connections: List<AiConnection>,
        keyMap: Map<String, String> = emptyMap(), owners: Map<String, String> = emptyMap(),
        knownSteps: Set<String>? = null
    ): ParsedPlan? {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        val s = cleaned.indexOf('{')
        val e = cleaned.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        val obj = runCatching { JSONObject(cleaned.substring(s, e + 1)) }.getOrNull() ?: return null
        val arr = obj.optJSONArray("assignments") ?: JSONArray()
        val claimed = owners.toMutableMap()
        val items = (0 until arr.length()).mapNotNull { i ->
            val it = arr.optJSONObject(i) ?: return@mapNotNull null
            val stepId = it.optString("stepId").trim().let { v -> if (knownSteps != null && v !in knownSteps) "" else v }
            val asked = it.optString("sessionId").trim().let { k -> keyMap[k] ?: k }
            if (workers.none { w -> w.id == asked }) return@mapNotNull null
            // 한 단계는 한 서브만 맡음: 이미 맡은 서브(차트·이번 계획의 앞 배분)가 있으면 그 서브에게 넘김
            val sid = if (stepId.isBlank()) asked else claimed.getOrPut(stepId) { asked }
            val worker = workers.find { w -> w.id == sid } ?: return@mapNotNull null
            val task = it.optString("task").trim()
            if (task.isBlank()) return@mapNotNull null
            val aiLabel = connections.find { c -> c.id == worker.connectionId }?.labelIn(connections) ?: "연결 없음"
            FolderPlanItem(
                sessionId = worker.id,
                title = worker.title,
                role = it.optString("role").trim().ifBlank { worker.role.ifBlank { "담당" } },
                aiLabel = aiLabel,
                task = task,
                status = "pending",
                stepId = stepId,
                verify = it.optString("verify").trim().ifBlank { "none" },
                scope = it.optString("scope").trim(),
                acceptance = it.optString("acceptance").trim()
            )
        }
        return ParsedPlan(
            summary = obj.optString("summary").trim(),
            directAnswer = obj.optString("directAnswer").trim(),
            items = mergeSameWorker(items)
        )
    }
}

/** [FolderOrchestrator.retrySteps] 결과: 보냄 / 앞의 일 뒤에 줄 섬 / 다시 보내면 안 되는 상태(이유 알림) / 보낼 것 없음 */
enum class RetryOutcome { SENT, QUEUED, NO_TASK, NOTHING }

/** 한 실행에서 서브에 보낸 배분 글의 id (같은 실행·서브면 늘 같음) */
internal fun dispatchMessageId(runId: String, subId: String): String = "disp_${runId}_$subId"

private fun isDispatchMessage(m: ChatMessage) = m.role == MessageRole.USER && m.content.startsWith("[메인 배분 ·")

/** 다시 보내기 판정: 보낼 원래 지시, 또는 보내지 않는 이유([finished]: 서브가 이미 마친 일이라 단계를 완료로 고쳐도 됨) */
internal sealed interface RetryVerdict {
    data class Send(val task: String) : RetryVerdict
    data class Skip(val reason: String, val finished: Boolean = false) : RetryVerdict
}


/**
 * 단계에 기록된 실행([FlowTask.runId])의 배분 글이 서브의 마지막 배분 글이고, 그 뒤 서브가 일을 마치지 않았을 때만 다시 보냄.
 * 배분 글을 못 찾음(예전 기록)·그 뒤 새 지시를 받음·사용자가 직접 말함·아직 이어받는 중·이미 마침이면 보내지 않고 이유를 돌려줌
 */
internal fun retryVerdict(task: FlowTask, sub: AgentSession): RetryVerdict {
    val msgs = sub.messages
    val idx = msgs.indexOfFirst { it.id == dispatchMessageId(task.runId, sub.id) }
    // 서브가 바쁘거나 연결이 없어 배분 글을 넣지 못한 실행: 기록해 둔 지시를 보냄
    if (idx < 0 && task.undelivered.isNotBlank()) return RetryVerdict.Send(task.undelivered)
    if (idx < 0) return RetryVerdict.Skip("그 실행의 배분 글을 찾을 수 없어 어떤 일이었는지 알 수 없습니다")
    if (msgs.indexOfLast { isDispatchMessage(it) } > idx) return RetryVerdict.Skip("그 뒤 새 지시를 받아 예전 일은 다시 보내지 않습니다")
    val after = msgs.drop(idx + 1)
    if (after.any { it.role == MessageRole.USER }) return RetryVerdict.Skip("그 뒤 사용자가 서브에 직접 말해 상태를 알 수 없습니다")
    val last = after.lastOrNull { it.role == MessageRole.ASSISTANT }
    if (last != null) {
        if (com.mbta.app.model.InterruptedMessages.isChecking(last)) return RetryVerdict.Skip("서브가 아직 일을 이어받는 중입니다")
        val interrupted = last.isError || com.mbta.app.model.InterruptedMessages.isStoppedNotice(last.content)
        if (!interrupted) return RetryVerdict.Skip("서브가 이미 일을 마쳤습니다(단계를 완료로 고침)", finished = true)
    }
    val text = msgs[idx].content.substringAfter('\n', "").trim()
    return if (text.isBlank()) RetryVerdict.Skip("원래 지시 글이 비어 있습니다") else RetryVerdict.Send(text)
}

/**
 * 앱을 다시 켠 뒤 '진행'으로 남은 서브 일의 지금 상태. 서브가 아직 일하는 중·이어받는 중이면 null(그대로 둠).
 * 끝났으면 마지막 글로: 오류·막힘·실패=실패, 질문=질문 대기, 사용자 글이 마지막(답 없이 끊김)=정지, 그 밖=완료
 */
internal fun restoredTaskStatus(sub: AgentSession?, sending: Boolean, task: FlowTask? = null): String? {
    if (sub == null) return FLOW_STOPPED
    // 이 실행의 배분 글이 서브 대화에 없으면 서브가 그 일을 시작하지 못한 것(시작 직전에 앱이 꺼짐).
    // 그때 서브의 마지막 글은 예전 답이라, 그것을 이 실행의 결과로 보면 안 됨
    if (task != null && sub.messages.none { it.id == dispatchMessageId(task.runId, sub.id) }) return FLOW_STOPPED
    val last = sub.messages.lastOrNull() ?: return FLOW_FAILED
    if (sending || com.mbta.app.model.InterruptedMessages.isChecking(last)) return null
    // 진행 문구만 남은 답(앱이 끊김 전에 쓰던 줄)은 끝난 결과가 아님
    val stillProgress = last.content.trimStart().startsWith("⏳") && com.mbta.app.model.InterruptedMessages.close(last.content, "x") != null
    return when {
        last.role != MessageRole.ASSISTANT -> FLOW_STOPPED
        stillProgress -> FLOW_STOPPED
        last.isError || com.mbta.app.model.InterruptedMessages.isStoppedNotice(last.content) -> FLOW_FAILED
        com.mbta.app.agent.hasActiveAskMarker(last.content) -> FLOW_ASKING
        subVerdict(last.content) in setOf("막힘", "실패") -> FLOW_FAILED
        else -> FLOW_DONE
    }
}

/**
 * 실패·정지 기록 뒤 서브가 확인이 필요 없는 끝난 답을 썼는지. 배분 글 뒤의 마지막 글이 정상 답(오류·정지·진행 문구·질문·한도·막힘/실패 판정이 아님)이면 참.
 * 배분 글이 없으면(그 실행이 서브에 시작되지 않음) 거짓
 */
internal fun finishedAfterDispatch(task: FlowTask, sub: AgentSession): Boolean {
    val msgs = sub.messages
    val idx = msgs.indexOfFirst { it.id == dispatchMessageId(task.runId, sub.id) }
    if (idx < 0 || idx >= msgs.lastIndex) return false
    val last = msgs.last()
    if (last.role != MessageRole.ASSISTANT || last.isError) return false
    if (com.mbta.app.model.InterruptedMessages.isChecking(last) || com.mbta.app.model.InterruptedMessages.isStoppedNotice(last.content)) return false
    if (com.mbta.app.agent.hasActiveAskMarker(last.content)) return false
    if (subVerdict(last.content) in setOf("막힘", "실패")) return false
    if (last.content.trimStart().startsWith("⏳") && com.mbta.app.model.InterruptedMessages.close(last.content, "x") != null) return false
    if (limitSourceOf(null, last.content) != null) return false
    return true
}

/** 사용자가 직접 쓴 글이 아니라 앱이 자동으로 넣은 글(다시 보내기·라운드·자동 취합): 새 지시의 '직전 지시'로 보지 않음 */
internal fun isAutoUserText(content: String): Boolean =
    content.startsWith("🔁 ") || content.startsWith("[자동] ") || content.startsWith(RESTORED_NOTE_PREFIX) || content.startsWith(RETRY_QUEUE_PREFIX)

/** 다시 보내기 실행을 메인창에 남기는 글의 머리 */
internal const val RETRY_RUN_LABEL = "🔁 실패한 단계 다시 보냄"

/** 메인 취합이 통신 오류로 끝났을 때 서브 결과를 다시 취합하게 큐에 남기는 자동 글의 머리 */
internal const val RECOLLECT_NOTE_PREFIX = "[자동] 취합 다시 요청:"

/** 취합 오류 안내 뒤에 붙는, 결과를 큐에 남겼다는 글 */
internal const val RECOLLECT_KEPT_NOTICE = "서브 결과는 보낼 글 큐에 남겨 두었습니다. 연결을 확인한 뒤 큐의 '취합 다시 요청' 글을 보내면 다시 취합합니다."

/** 취합을 다시 요청하는 글: 원래 지시와 서브 결과 */
internal fun recollectNote(original: String, results: List<Pair<FolderPlanItem, String>>): String = buildString {
    append(RECOLLECT_NOTE_PREFIX).append(" 앞선 취합 요청이 통신 오류로 끝나 서브 결과를 다시 보냅니다. 결과를 취합해 남은 작업을 이어서 진행하거나 사용자에게 보고하세요.\n")
    append("원래 지시: ").append(original.take(1000)).append("\n\n")
    results.forEach { (item, res) -> append("### ${item.title} (${item.role})\n").append(res.take(2500)).append("\n\n") }
}.trimEnd()

/** 앱을 다시 켠 뒤 끝난 서브 결과를 메인에 넘기는 자동 글의 머리 */
internal const val RESTORED_NOTE_PREFIX = "[자동] 이어받은 서브 결과:"

/** 응답 중인 서브를 기다리는 최대 시간과 확인 간격 */
internal const val BUSY_WAIT_MS = 30 * 60_000L
internal const val BUSY_POLL_MS = 500L

/**
 * 자동으로 다시 보낼 단계 id: 실패·정지 단계 중 아직 자동으로 보낸 적 없고([FlowStep.autoRetried]), 서브의 마지막 글이
 * 사용자 조치 없이 되는 실패([com.mbta.app.model.classifyFailure])이며 서브가 지금 응답 중이 아닌 것. [onlySub] 가 있으면 그 서브의 단계만
 */
internal fun autoRetryStepIds(chart: FlowChart?, sessions: List<AgentSession>, onlySub: String?, isSending: (String) -> Boolean): List<String> =
    chart?.steps.orEmpty().filter { st ->
        val task = st.retryTask() ?: return@filter false
        if (st.autoRetried || (onlySub != null && task.sessionId != onlySub) || isSending(task.sessionId)) return@filter false
        val sub = sessions.find { it.id == task.sessionId } ?: return@filter false
        com.mbta.app.model.classifyFailure(sub.messages.lastOrNull()?.content.orEmpty()) == com.mbta.app.model.FailureKind.AUTO_RETRY
    }.map { it.id }

/** 폴더 정지 대상: 이번 오케 참여 서브([trackedIds]) ∪ 흐름 차트에서 진행 중·질문 대기인 서브. 폴더 메인은 제외 */
internal fun folderCancelTargets(mainId: String, trackedIds: Set<String>, chart: FlowChart?, sessions: List<AgentSession>): List<AgentSession> {
    val active = chart?.activeSessions().orEmpty()
    return sessions.filter { !it.isFolderMain && it.id != mainId && (it.id in trackedIds || it.id in active) }
}

/** 같은 서브에 두 번 배분하면 한 번에 이어 보냄 (같은 세션에 동시에 두 글을 보내지 않도록). 단계는 앞 항목 것이 대표, 나머지는 [FolderPlanItem.moreStepIds] */
internal fun mergeSameWorker(items: List<FolderPlanItem>): List<FolderPlanItem> =
    items.groupBy { it.sessionId }.values.map { same ->
        if (same.size == 1) same[0] else same[0].copy(
            task = same.joinToString("\n\n") { it.task },
            moreStepIds = same.drop(1).flatMap { listOf(it.stepId) + it.moreStepIds }.filter { it.isNotBlank() && it != same[0].stepId }.distinct()
        )
    }

/** 메인 계획의 newWorkers. key 가 없거나 겹치면 빼고, 최대 [MAX_NEW_WORKERS] 개 */
internal fun parseNewWorkers(raw: String): List<NewWorkerSpec> {
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val s = cleaned.indexOf('{')
    val e = cleaned.lastIndexOf('}')
    if (s < 0 || e <= s) return emptyList()
    val arr = runCatching { JSONObject(cleaned.substring(s, e + 1)).optJSONArray("newWorkers") }.getOrNull() ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val key = o.optString("key").trim()
        if (key.isBlank()) null else NewWorkerSpec(
            key, o.optString("title").trim(), o.optString("role").trim(),
            ai = listOf("ai", "connectionId").firstNotNullOfOrNull { k -> if (o.isNull(k)) null else o.optString(k).trim().ifBlank { null } }.orEmpty()
        )
    }.distinctBy { it.key }.take(MAX_NEW_WORKERS)
}

/** 배분(assignments)이 실제로 쓰는 새 서브만 (안 쓰이는 정의로 빈 서브를 만들고 모델을 묻지 않게) */
internal fun usedNewWorkers(raw: String, specs: List<NewWorkerSpec>): List<NewWorkerSpec> {
    if (specs.isEmpty()) return specs
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val s = cleaned.indexOf('{')
    val e = cleaned.lastIndexOf('}')
    if (s < 0 || e <= s) return emptyList()
    val arr = runCatching { JSONObject(cleaned.substring(s, e + 1)).optJSONArray("assignments") }.getOrNull() ?: return emptyList()
    val used = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("sessionId")?.trim() }.toSet()
    return specs.filter { it.key in used }
}

/** 서브가 `<<ASK>>` 질문으로 멈췄을 때 결과 글의 머리 (취합 보류 판정) */
internal const val ASKED_RESULT_PREFIX = "❓ 서브 세션이 사용자 질문으로 멈췄습니다"

internal const val MAX_NEW_WORKERS = 6

/** 메인 지시 하나에서 자동으로 이어 가는 최대 라운드 수 */
internal const val MAX_ROUNDS = 5

/** 배분 JSON 을 다시 쓰게 하는 최대 횟수 */
internal const val MAX_PLAN_REWRITES = 2

/** 배분하려던 답(assignments 키가 있음)인데 JSON 으로 읽을 수 없으면 그 이유. 배분이 아닌 답·정상 JSON 이면 null */
internal fun planFormatError(raw: String): String? {
    if (!raw.contains("\"assignments\"")) return null
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val s = cleaned.indexOf('{')
    val e = cleaned.lastIndexOf('}')
    if (s < 0 || e <= s) return "JSON 객체({ ... })를 찾을 수 없습니다."
    val obj = runCatching { JSONObject(cleaned.substring(s, e + 1)) }.getOrNull()
        ?: return "JSON 문법 오류로 읽을 수 없습니다(따옴표·쉼표·괄호 확인)."
    if (obj.opt("assignments") !is JSONArray) return "assignments 가 배열이 아닙니다."
    return null
}

/** 메인 답이 다음 배분(JSON 의 assignments 가 비어 있지 않음)인지 */
internal fun planHasAssignments(raw: String): Boolean {
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val s = cleaned.indexOf('{')
    val e = cleaned.lastIndexOf('}')
    if (s < 0 || e <= s) return false
    return runCatching { (JSONObject(cleaned.substring(s, e + 1)).optJSONArray("assignments")?.length() ?: 0) > 0 }.getOrDefault(false)
}

/** 흐름 차트에서 단계마다 맡은 서브(마지막 기록). 지금 폴더에 있는 서브([alive])만 */
internal fun stepOwners(chart: FlowChart?, alive: Set<String>): Map<String, String> =
    chart?.steps.orEmpty().mapNotNull { st -> st.tasks.lastOrNull()?.sessionId?.takeIf { it in alive }?.let { st.id to it } }.toMap()

/** 서브 작업 지시에 붙이는 공통 규칙: 저장소 작업 금지(메인만), 질문은 `<<ASK>>` 형식 (웹·API 서브는 브리지 규칙을 못 받음) */
internal const val SUB_GUARD_RULE = "\n\n■ 당신은 오케스트레이션의 서브입니다. git commit·push·태그, 릴리즈, gradle·APK 빌드는 하지 마세요(메인이 합니다). 필요하면 결과에 적어 메인에게 넘기세요. 사용자에게 꼭 물어야 하면 <<ASK>>{\"question\":\"질문\",\"options\":[\"선택1\",\"선택2\"]}<</ASK>> 형식으로 묻고 멈추세요."

/**
 * [결과] 줄의 뜻. 서브 지시문(`SUB_VERDICT_RULE`)과 CLI 브리지의 `NO_SHIP_RULE`(scripts/mbta-bridge.py)이 같은 말을 씀 (tests/bridge 가 같은지 확인).
 * 이 환경에서 확인할 수 없는 것을 막힘으로 쓰면 일이 끝났는데도 흐름도가 '확인 필요'로 남음
 */
internal const val VERDICT_MEANING = "맡은 일을 다 했으면 완료다. 이 환경에서 확인할 수 없는 것(Kotlin 컴파일·CI·폰 확인)은 막힘으로 쓰지 말고 완료로 쓰되 확인하지 못한 것을 본문에 적는다. 막힘은 사용자의 결정이나 외부 조치 없이는 다음 일을 진행할 수 없을 때만, 실패는 시도했지만 되지 않았을 때만 쓴다."

/** 사용 한도 초과로 끝난 서브의 결과 글: 실패·막힘이 아니라 리셋 뒤 다시 보내면 되는 상태임을 분명히 함 */
internal fun limitNotice(raw: String, resumeAt: Long? = null): String {
    val reset = com.mbta.app.model.limitResetOf(raw)
    val head = "⏳ 사용 한도 초과 — 실패·막힘이 아닙니다. 리셋${reset?.let { "($it)" }.orEmpty()}"
    val tail = if (resumeAt != null) " 뒤 ${hhmm(resumeAt)}에 자동으로 다시 보냅니다(앱이 켜져 있을 때)."
        else " 뒤에 이 단계를 터치해 다시 보내세요(앱이 자동으로 다시 보내지는 않습니다)."
    return "$head$tail\n\n$raw"
}

private fun hhmm(at: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(java.util.Date(at))

/** 한도 재개 글의 머리 (사용자가 직접 보낸 글이 아니라 앱이 한도 해제 뒤 다시 보내는 글) */
internal const val LIMIT_RESUME_PREFIX = "🔁 한도 해제 — 다시 시도"

/** 한도 초과로 멈춘 일을 자동으로 다시 보내는 최대 횟수 (서브·메인 각각) */
internal const val MAX_LIMIT_RESUMES = 3

/** 응답이 사용 한도 초과면 그 원문(오류 문구, 또는 짧은 본문). 아니면 null — 긴 정상 답이 한도를 언급한 것은 무시 */
private val limitTextRegex = Regex("""hit your .{0,24}limit|usage limit|limit reached""", RegexOption.IGNORE_CASE)

internal fun limitSourceOf(error: String?, text: String): String? {
    if (error != null) return error.takeIf { com.mbta.app.model.classifyFailure(it) == com.mbta.app.model.FailureKind.LIMIT_WAIT }
    // 오류가 아니라 본문으로 온 CLI 한도 안내: 영어 정해진 문구만 (한국어 '한도' 는 정상 답에도 흔해 쓰지 않음)
    return text.takeIf { it.length <= 300 && limitTextRegex.containsMatchIn(it) }
}

/** 서브 작업 지시 끝에 붙이는 판정 줄 규칙 */
internal const val SUB_VERDICT_RULE = "\n\n■ 마지막 줄에 `[결과] 완료|막힘|실패 — 한 줄 요약` 을 쓴다. $VERDICT_MEANING"

private val subVerdictRegex = Regex("""(?m)^\s*`?\[결과]\s*(완료|막힘|실패)""")

/** 서브 답의 마지막 판정(완료·막힘·실패). 없으면 null */
internal fun subVerdict(text: String): String? = subVerdictRegex.findAll(text).lastOrNull()?.groupValues?.get(1)

internal const val WORKER_STOPPED = "⏹ 사용자가 이 서브만 정지해 중단되었습니다."
internal const val WORKER_BUSY = "⚠️ 이 서브는 다른 작업에 응답 중이라 이번 배분을 보내지 않았습니다(서브 사용 중)."
private const val WORKER_RETRY_DELAY_MS = 2_000L
private const val QUESTION_WAIT_MS = 10 * 60_000L
private const val QUESTION_POLL_MS = 1_500L

/** 흐름도 변경 중 단계 상태가 달라진 것만 한 줄로 (이벤트 로그용, 대화 내용 없음) */
internal fun flowDiffText(mainId: String, old: FlowChart, next: FlowChart): String {
    val before = old.steps.associate { it.id to it.status() }
    val parts = next.steps.mapNotNull { st ->
        val b = before[st.id]
        val a = st.status()
        if (b == a && old.step(st.id)?.tasks?.size == st.tasks.size) null
        else "${st.id}:${b ?: "new"}->$a(t=${st.tasks.size})"
    }
    return "main=${mainId.take(8)} " + parts.joinToString(" ").ifBlank { "(상태 그대로, 기록 변경)" }
}
