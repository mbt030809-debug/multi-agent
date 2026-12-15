package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.MergeCompleted
import com.mbta.app.model.orch2.MergeConflictKind
import com.mbta.app.model.orch2.MergeQueueEntry
import com.mbta.app.model.orch2.MergeQueueState
import com.mbta.app.network.GitBridgeClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 워크트리 브랜치의 직렬 rebase·머지 결과 */
data class MergePortResult(
    val commitSha: String = "",
    val conflictKind: MergeConflictKind = MergeConflictKind.NONE,
    val detail: String = "",
)

/** Git rebase·머지·기계적 충돌 재생성 창구 (운영은 브리지, 테스트는 가짜 주입) */
interface MergePort {
    suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult
    /** lockfile·생성 인덱스 등 기계적 충돌 시 재생성 시도. 성공하면 재머지 1회 허용 */
    suspend fun regenerateMechanical(cwd: String, branch: String): Boolean = false
}

/** 기본 브리지 구현: 별도 브랜치가 있으면 `/git/worktree/merge` 호출, 로컬 워킹트리 직렬 반영은 즉시 통과 */
object BridgeMergePort : MergePort {
    override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
        if (branch.isBlank()) {
            return MergePortResult(commitSha = "local", conflictKind = MergeConflictKind.NONE, detail = "로컬 워킹트리 직렬 반영")
        }
        val (ok, msg) = GitBridgeClient.mergeWorktree(baseCwd = cwd, worktreePath = "", branch = branch, removeAfter = false)
        return if (ok) {
            MergePortResult(commitSha = branch, conflictKind = MergeConflictKind.NONE, detail = msg)
        } else {
            MergePortResult(conflictKind = MergeConflictKind.SEMANTIC, detail = msg)
        }
    }
}

/**
 * Gate를 통과한 작업을 1건씩 직렬로 rebase → 통합 테스트 → 머지하는 러너.
 * - 기계적 충돌(lockfile 등): 자동 재생성 1회 시도 후 재머지
 * - 의미 충돌 또는 rebase 후 통합 테스트 실패: Integrator가 직접 고치지 않고 원 워커 반려(SEMANTIC) 이벤트 발행
 */
class SerialMergeRunner(
    private val mergePort: MergePort,
    private val testPort: GateTestPort = GateTestPort { _, _ -> GateTestResult(true) },
) {
    private val serialLock = Mutex()

    /** 큐에서 1건을 꺼내 직렬 머지·검증하고 [MergeCompleted] 이벤트와 갱신된 큐 상태를 반환 */
    suspend fun processNext(
        cwd: String,
        queue: MergeQueueState,
        nextSeq: () -> Long,
        integrationTestCommand: String = "",
    ): Pair<MergeQueueState, MergeCompleted?> = serialLock.withLock {
        val (startedQueue, entry) = queue.startNext()
        if (entry == null) return@withLock queue to null
        val ev = runSingle(cwd, entry, nextSeq, integrationTestCommand)
        val finalQueue = startedQueue.complete(entry.taskId)
        finalQueue to ev
    }

    /** 큐가 빌 때까지 모든 대기 항목을 1건씩 직렬 처리 */
    suspend fun drainAll(
        cwd: String,
        queue: MergeQueueState,
        nextSeq: () -> Long,
        integrationTestCommand: String = "",
    ): Pair<MergeQueueState, List<MergeCompleted>> = serialLock.withLock {
        var cur = queue
        val events = mutableListOf<MergeCompleted>()
        while (true) {
            val (started, entry) = cur.startNext()
            if (entry == null) break
            val ev = runSingle(cwd, entry, nextSeq, integrationTestCommand)
            events += ev
            cur = started.complete(entry.taskId)
        }
        cur to events
    }

    private suspend fun runSingle(
        cwd: String,
        entry: MergeQueueEntry,
        nextSeq: () -> Long,
        integrationTestCommand: String,
    ): MergeCompleted {
        var res = mergePort.rebaseAndMerge(cwd, entry.branch)
        if (res.conflictKind == MergeConflictKind.MECHANICAL) {
            val regenerated = mergePort.regenerateMechanical(cwd, entry.branch)
            res = if (regenerated) {
                mergePort.rebaseAndMerge(cwd, entry.branch)
            } else {
                MergePortResult(
                    conflictKind = MergeConflictKind.SEMANTIC,
                    detail = "기계적 충돌 자동 재생성 실패: ${res.detail}",
                )
            }
        }
        if (res.conflictKind != MergeConflictKind.NONE) {
            return MergeCompleted(
                seq = nextSeq(),
                taskId = entry.taskId,
                commitSha = "",
                conflictKind = MergeConflictKind.SEMANTIC,
                detail = res.detail.ifBlank { "rebase/머지 충돌 (${entry.branch})" },
            )
        }
        if (integrationTestCommand.isNotBlank()) {
            val testRes = testPort.runTests(cwd, integrationTestCommand)
            if (!testRes.ok) {
                return MergeCompleted(
                    seq = nextSeq(),
                    taskId = entry.taskId,
                    commitSha = "",
                    conflictKind = MergeConflictKind.SEMANTIC,
                    detail = "rebase 후 통합 테스트 실패: ${testRes.summary}",
                )
            }
        }
        return MergeCompleted(
            seq = nextSeq(),
            taskId = entry.taskId,
            commitSha = res.commitSha,
            conflictKind = MergeConflictKind.NONE,
            detail = "머지 완료",
        )
    }
}
