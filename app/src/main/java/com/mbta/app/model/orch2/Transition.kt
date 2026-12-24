package com.mbta.app.model.orch2

/** 전이 결과: 적용됨 / 표에 없어 거부 / 지난 실행의 늦은 이벤트라 무시 */
sealed interface Move {
    data class Applied(val task: Task) : Move
    data class Rejected(val reason: String) : Move
    data class Stale(val reason: String) : Move
}

/**
 * 작업 상태의 전이 함수 (설계 문서의 전이 표 그대로). [task] 가 null 이면 새 작업 시작 이벤트만 받는다.
 * 표에 없는 전이는 [Move.Rejected]. 실행 번호가 다른 워커 이벤트는 [Move.Stale].
 */
fun transition(task: Task?, event: OrchEvent): Move {
    if (event is Start) {
        return if (task != null) Move.Rejected("이미 있는 작업 ${event.taskId}")
        else Move.Applied(Task(id = event.taskId, title = event.title, state = TaskState.QUEUED, budgetTokens = event.budgetTokens, lastSeq = event.seq))
    }
    if (task == null) return Move.Rejected("없는 작업 ${event.taskId}")
    val next: (Task) -> Move = { Move.Applied(it.copy(lastSeq = event.seq)) }
    val no: (String) -> Move = { Move.Rejected(it) }
    // 실행 번호가 맞지 않는 워커 쪽 이벤트는 지난 실행의 것으로 보고 버림
    val gen = when (event) {
        is Report -> event.generation
        is ProcessFailed -> event.generation
        is Spend -> event.generation
        else -> null
    }
    if (gen != null && gen != task.generation) return Move.Stale("실행 ${gen} 은 지난 실행 (현재 ${task.generation})")
    return when (event) {
        is SlotGranted ->
            if (task.state == TaskState.QUEUED) next(task.copy(state = TaskState.RUNNING, generation = task.generation + 1))
            else no("대기열이 아닌 작업은 실행을 시작할 수 없음 (${task.state})")

        is Report -> {
            if (task.state != TaskState.RUNNING) return no("실행 중이 아닌 작업의 보고 (${task.state})")
            when (event.kind) {
                // 안 읽은 줄이 있으면 done·need_user 는 끝내지 않고 바로 queued (보내기 직전 경쟁 방지)
                ReportKind.DONE ->
                    next(task.copy(state = if (event.unread > 0) TaskState.QUEUED else TaskState.DONE))
                ReportKind.NEED_USER ->
                    next(task.copy(state = if (event.unread > 0) TaskState.QUEUED else TaskState.WAITING_USER))
                ReportKind.NEED_APPROVAL -> {
                    val step = event.step?.takeIf { it.isNotBlank() } ?: return no("need_approval 에 step 이 없음")
                    next(task.copy(state = TaskState.WAITING_APPROVAL, pendingStep = step))
                }
            }
        }

        is ProcessFailed ->
            if (task.state == TaskState.RUNNING) next(
                task.copy(state = if (event.giveUp) TaskState.FAILED else TaskState.RETRYING, attempts = task.attempts + 1)
            )
            else no("실행 중이 아닌 작업의 멈춤 (${task.state})")

        is RetryDue ->
            when {
                task.state != TaskState.RETRYING -> no("재시도 대기가 아님 (${task.state})")
                task.attempts <= MAX_ATTEMPTS -> next(task.copy(state = TaskState.QUEUED))
                else -> next(task.copy(state = TaskState.FAILED))
            }

        is Spend ->
            if (task.state != TaskState.RUNNING) no("실행 중이 아닌 작업의 사용량 (${task.state})")
            else {
                val spent = task.spentTokens + event.tokens
                next(task.copy(spentTokens = spent, state = if (spent >= task.budgetTokens) TaskState.FAILED else TaskState.RUNNING))
            }

        is InboxAppended -> {
            val grown = task.copy(inboxLines = task.inboxLines + event.count)
            when (task.state) {
                TaskState.QUEUED, TaskState.RUNNING, TaskState.RETRYING -> next(grown)
                TaskState.WAITING_USER, TaskState.WAITING_APPROVAL -> next(grown.copy(state = TaskState.QUEUED, pendingStep = null))
                // 끝난 뒤 사용자가 다시 요청하면 attempts 를 0 으로 되돌리고, 예산 소진으로 실패한 작업이면 새 예산 한 몫을 추가 부여
                TaskState.DONE, TaskState.FAILED -> {
                    val nextBudget = if (task.spentTokens >= task.budgetTokens) {
                        task.spentTokens + DEFAULT_TASK_BUDGET_TOKENS
                    } else {
                        task.budgetTokens
                    }
                    next(grown.copy(state = TaskState.QUEUED, attempts = 0, budgetTokens = nextBudget))
                }
                TaskState.CLOSED, TaskState.CANCELLED -> no("끝난 작업에는 후속 메시지를 넣지 않음 (${task.state})")
            }
        }

        is InboxRead ->
            if (event.cursor < task.cursor || event.cursor > task.inboxLines) no("inbox 읽기 위치가 범위를 벗어남")
            else next(task.copy(cursor = event.cursor))

        is Approve ->
            if (task.state == TaskState.WAITING_APPROVAL && task.pendingStep == event.step && event.step !in task.approvedSteps)
                next(task.copy(
                    state = TaskState.QUEUED,
                    pendingStep = null,
                    approvedSteps = task.approvedSteps + event.step,
                    approvalAttempts = task.approvalAttempts + 1,
                    inboxLines = task.inboxLines + 1,
                ))
            else no("승인할 수 없는 상태 (${task.state}, 대상 ${task.pendingStep}, 요청 ${event.step})")

        is ApprovalLost ->
            if (task.isOpen && event.step in task.approvedSteps)
                next(task.copy(approvedSteps = task.approvedSteps - event.step))
            else no("유실 처리할 승인 기록이 없음 (${event.step})")

        is Close ->
            if (task.state == TaskState.WAITING_USER || task.state == TaskState.DONE || task.state == TaskState.FAILED) next(task.copy(state = TaskState.CLOSED))
            else no("확정할 수 없는 상태 (${task.state})")

        is Cancel ->
            if (task.state == TaskState.CLOSED || task.state == TaskState.CANCELLED) no("이미 끝난 작업 (${task.state})")
            else next(task.copy(state = TaskState.CANCELLED, pendingStep = null))

        is TrackSelected ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else next(task.copy(track = event.track))

        is TrackEscalated ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else if (task.track == OrchTrack.FULL) no("이미 FULL 트랙임")
            else next(task.copy(track = event.to))

        is ContractFrozen ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else next(task.copy(contractId = event.contractId, contractHash = event.hash))

        is ContractChangeRequested ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else if (event.count >= 2) next(task.copy(state = TaskState.WAITING_USER))
            else next(task)

        is GateEvaluated ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else if (event.passed) next(task)
            else next(task.copy(state = TaskState.RETRYING, attempts = task.attempts + 1))

        is MergeCompleted ->
            if (!task.isOpen) no("이미 끝난 작업 (${task.state})")
            else when (event.conflictKind) {
                MergeConflictKind.NONE -> next(task.copy(state = TaskState.DONE))
                MergeConflictKind.MECHANICAL -> next(task)
                MergeConflictKind.SEMANTIC -> next(task.copy(state = TaskState.RETRYING, attempts = task.attempts + 1))
            }

        is Start -> no("unreachable")
    }
}
