package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/**
 * 작업 목록 스냅샷 (설계의 tasks.json). [lastSeq] 까지 반영했다는 뜻.
 * 같은 이벤트열이면 같은 스냅샷이 나오고, 스냅샷 뒤부터 재생해도 같은 결과여야 한다.
 */
@Serializable
data class TaskBoard(
    val lastSeq: Long = 0L,
    val tasks: Map<String, Task> = emptyMap(),
    val contracts: ContractRegistry = ContractRegistry(),
    val mergeQueue: MergeQueueState = MergeQueueState(),
) {
    val open: List<Task> get() = tasks.values.filter { it.isOpen }
}

/** 재생 결과. 거부·무시된 이벤트는 이유와 함께 남긴다(진단용). */
data class ReplayResult(
    val board: TaskBoard,
    val rejected: List<Pair<Long, String>>,
    val stale: List<Long>,
)

/**
 * 이벤트열을 [from] 스냅샷 뒤부터 재생. 번호가 [TaskBoard.lastSeq] 이하인 이벤트는 이미 반영된 것이라 건너뛴다.
 * 거부·무시된 이벤트도 번호는 반영된 것으로 본다(같은 기록을 다시 재생해도 같은 결과가 되도록).
 */
fun replay(events: List<OrchEvent>, from: TaskBoard = TaskBoard()): ReplayResult {
    var board = from
    val rejected = mutableListOf<Pair<Long, String>>()
    val stale = mutableListOf<Long>()
    events.sortedBy { it.seq }.forEach { e ->
        if (e.seq <= board.lastSeq) return@forEach
        when (val m = transition(board.tasks[e.taskId], e)) {
            is Move.Applied -> {
                var nextContracts = board.contracts
                var nextQueue = board.mergeQueue
                when (e) {
                    is ContractFrozen -> {
                        nextContracts = nextContracts.freeze(
                            e.contractId,
                            e.hash,
                            e.affectedTasks + e.taskId,
                        )
                    }
                    is ContractChangeRequested -> {
                        nextContracts = nextContracts.requestChange(e.contractId).first
                    }
                    is GateEvaluated -> {
                        if (e.passed) {
                            nextQueue = nextQueue.enqueue(MergeQueueEntry(e.taskId, e.branch, e.seq))
                        }
                    }
                    is MergeCompleted -> {
                        if (e.conflictKind != MergeConflictKind.MECHANICAL) {
                            nextQueue = nextQueue.complete(e.taskId)
                        }
                    }
                    is Cancel, is Close -> {
                        nextQueue = nextQueue.complete(e.taskId)
                    }
                    else -> Unit
                }
                board = TaskBoard(
                    lastSeq = e.seq,
                    tasks = board.tasks + (e.taskId to m.task),
                    contracts = nextContracts,
                    mergeQueue = nextQueue,
                )
            }
            is Move.Rejected -> {
                rejected += e.seq to m.reason
                board = board.copy(lastSeq = e.seq)
            }
            is Move.Stale -> {
                stale += e.seq
                board = board.copy(lastSeq = e.seq)
            }
        }
    }
    return ReplayResult(board, rejected, stale)
}

/** 경쟁 방지: 워커가 끝내려는 순간 도착한 메시지가 있는지 (안 읽은 줄 수 > 0) */
fun hasUnreadAtExit(task: Task): Boolean = task.unread > 0
