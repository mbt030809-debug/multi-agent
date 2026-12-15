package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/** 직렬 머지 큐에서 발생한 충돌 종류 */
@Serializable
enum class MergeConflictKind {
    /** 충돌 없음 (머지 성공) */
    NONE,
    /** lockfile·생성 인덱스 등 자동 재생성 가능한 기계적 충돌 */
    MECHANICAL,
    /** 소스 코드 의미 충돌 또는 rebase 후 테스트 실패 — 원 워커 반려 대상 */
    SEMANTIC,
}

/** 머지 큐 대기 항목 */
@Serializable
data class MergeQueueEntry(
    val taskId: String,
    val branch: String = "",
    val enqueuedSeq: Long = 0L,
)

/**
 * Gate 통과 작업을 1건씩 직렬 rebase·검증·머지하기 위한 순수 큐 상태.
 */
@Serializable
data class MergeQueueState(
    val entries: List<MergeQueueEntry> = emptyList(),
    val activeTaskId: String? = null,
) {
    val size: Int get() = entries.size

    fun enqueue(entry: MergeQueueEntry): MergeQueueState {
        if (entry.taskId == activeTaskId || entries.any { it.taskId == entry.taskId }) return this
        return copy(entries = entries + entry)
    }

    /** 진행 중인 머지가 없으면 FIFO 맨 앞 작업을 활성화 */
    fun startNext(): Pair<MergeQueueState, MergeQueueEntry?> {
        if (activeTaskId != null || entries.isEmpty()) return this to null
        val head = entries.first()
        return copy(entries = entries.drop(1), activeTaskId = head.taskId) to head
    }

    /** 지정한 작업의 머지가 완료(성공 또는 반려)되면 큐에서 정리 */
    fun complete(taskId: String): MergeQueueState =
        copy(
            entries = entries.filterNot { it.taskId == taskId },
            activeTaskId = if (activeTaskId == taskId) null else activeTaskId,
        )
}
