package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.OrchV2BoardSnapshot
import com.mbta.app.chat.v2.OrchV2ContractSnapshot
import com.mbta.app.chat.v2.OrchV2LaneSnapshot
import com.mbta.app.model.orch2.MAX_ATTEMPTS
import com.mbta.app.model.orch2.OrchRequest
import com.mbta.app.model.orch2.OrchTrack
import com.mbta.app.model.orch2.TaskBoard
import com.mbta.app.model.orch2.TaskState

// 보드(불변 스냅샷)를 읽어 화면·진단용 값으로 바꾸는 순수 함수. 런타임 상태를 바꾸지 않는다.

/** 작업 id("t12") 의 숫자 (정렬용). 숫자가 아니면 0 */
internal fun taskNumber(id: String): Int = id.drop(1).toIntOrNull() ?: 0

/** S2 상단 보드 및 상세 시트용 구조화 스냅샷 */
internal fun buildUiBoardSnapshot(
    snap: TaskBoard,
    activeMergeTaskId: String?,
    mainCalls: Int,
    mainErrors: Int,
    mainBusy: Boolean,
    intakeBusy: Boolean,
    mainPhase: String,
    intakePhase: String,
    requests: List<OrchRequest> = emptyList(),
): OrchV2BoardSnapshot {
    val open = snap.open.sortedBy { taskNumber(it.id) }
    val activeMerge = activeMergeTaskId ?: snap.mergeQueue.activeTaskId
    val isFull = open.any { it.track == OrchTrack.FULL } ||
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
    val allOpenDone = open.isNotEmpty() && open.all { it.state == TaskState.DONE } &&
        activeMerge == null && snap.mergeQueue.entries.isEmpty()
    val busy = mainBusy || intakeBusy
    val phase = when {
        intakeBusy && intakePhase.isNotBlank() -> intakePhase
        mainBusy && allOpenDone -> "최종 답변 작성 중…"
        mainBusy && mainPhase.isNotBlank() -> mainPhase
        intakeBusy -> "분류 중…"
        mainBusy -> "브리지 전송·응답 대기 중…"
        else -> ""
    }
    val (done, total) = roundProgress(requests, snap.tasks)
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
        roundDone = done,
        roundTotal = total,
    )
}

/** UI 상단 상태 줄용 요약 (열린 작업이 없으면 null) */
internal fun buildStatusSummary(board: TaskBoard): String? {
    val open = board.open
    if (open.isEmpty()) return null
    val isFull = open.any { it.track == OrchTrack.FULL } || open.size > 1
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

/** 진단용 요약 줄 (adb v2-status 덤프) */
internal fun buildDumpLines(
    board: TaskBoard,
    activeMergeTaskId: String?,
    mainCalls: Int,
    queuedMain: Int,
    mainErrors: Int,
): List<String> {
    val tasks = board.tasks.values.sortedBy { taskNumber(it.id) }.map { t ->
        "${t.id} ${t.state.name.lowercase()} track=${t.track.name.lowercase()} gen=${t.generation} attempts=${t.attempts} " +
            "spent=${t.spentTokens}/${t.budgetTokens} inbox=${t.inboxLines} cursor=${t.cursor} " +
            (t.contractId?.let { "contract=$it " } ?: "") +
            "title=${t.title}"
    }
    val contractSummary = "contracts=${board.contracts.contracts.size}"
    val activeMerge = activeMergeTaskId ?: board.mergeQueue.activeTaskId
    val mqSummary = "mergeQueue=${board.mergeQueue.size}(active=${activeMerge ?: "-"})"
    return tasks + "main calls=$mainCalls queued=$queuedMain errors=$mainErrors $contractSummary $mqSummary"
}
