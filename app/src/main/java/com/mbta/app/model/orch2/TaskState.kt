package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/**
 * 오케 v2 작업 상태 9개 (설계 문서 "작업 상태 머신"). 상태를 바꾸는 것은 [transition] 하나뿐이다.
 */
enum class TaskState { QUEUED, RUNNING, WAITING_USER, WAITING_APPROVAL, RETRYING, DONE, FAILED, CLOSED, CANCELLED }

/** 재시도 가능한 최대 attempts. retrying 에 들어갈 때마다 +1, 이 값을 넘으면 failed */
const val MAX_ATTEMPTS = 2

/** 작업 하나의 토큰 예산 기본값 (프롬프트 캐시 읽기 포함 다회 도구 호출을 수용하도록 1,000만 토큰) */
const val DEFAULT_TASK_BUDGET_TOKENS = 10_000_000L

/** 작업 상태 한 칸. 모든 값은 이벤트 재생으로만 바뀐다 */
@Serializable
data class Task(
    val id: String,
    val title: String,
    val state: TaskState,
    /** 실행 번호. 실행을 시작할 때마다 +1, 지난 실행의 늦은 이벤트는 무시 */
    val generation: Int = 0,
    val attempts: Int = 0,
    val spentTokens: Long = 0L,
    val budgetTokens: Long = DEFAULT_TASK_BUDGET_TOKENS,
    /** 워커 inbox 에 추가된 줄 수 (런타임이 씀) */
    val inboxLines: Int = 0,
    /** 워커 훅이 읽은 줄 수 (워커 쪽이 씀). 안 읽은 줄 = inboxLines - cursor */
    val cursor: Int = 0,
    /** waiting_approval 일 때 승인 대상 step_id */
    val pendingStep: String? = null,
    val approvedSteps: Set<String> = emptySet(),
    /** 누적 승인 횟수 (재승인 해제 후에도 자동 승인 상한 MAX_AUTO_APPROVALS 를 지키기 위해 별도 유지) */
    val approvalAttempts: Int = 0,
    /** 실행 트랙 (FAST / FULL) */
    val track: OrchTrack = OrchTrack.FAST,
    /** 연결된 계약 ID 및 동결 해시 (Full-Track) */
    val contractId: String? = null,
    val contractHash: String? = null,
    /** 이 작업 상태를 마지막으로 바꾼 이벤트 번호 */
    val lastSeq: Long = 0L,
) {
    val unread: Int get() = inboxLines - cursor
    val isOpen: Boolean get() = state != TaskState.CLOSED && state != TaskState.CANCELLED
}
