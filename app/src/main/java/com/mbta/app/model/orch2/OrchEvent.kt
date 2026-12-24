package com.mbta.app.model.orch2

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 워커가 멈춘 이유 (최종 보고 종류). 설계의 done · need_user · need_approval */
@Serializable
enum class ReportKind { DONE, NEED_USER, NEED_APPROVAL }

/**
 * 런타임 이벤트 기록(events.jsonl 에 한 줄씩)의 항목. 재생하면 작업 상태가 된다.
 * [seq] 는 기록 순서 번호(증가), [taskId] 는 대상 작업.
 */
@Serializable
sealed class OrchEvent {
    abstract val seq: Long
    abstract val taskId: String
}

/** 새 작업 (route new 또는 메인 start_task). 상태는 queued */
@Serializable
@SerialName("start")
data class Start(
    override val seq: Long,
    override val taskId: String,
    val title: String,
    val budgetTokens: Long = DEFAULT_TASK_BUDGET_TOKENS,
) : OrchEvent()

/** 워커 슬롯이 나서 실행을 시작 (queued → running, 실행 번호 +1) */
@Serializable
@SerialName("slot")
data class SlotGranted(override val seq: Long, override val taskId: String) : OrchEvent()

/**
 * 워커의 최종 보고. [unread] 는 보고 직후 안 읽은 inbox 줄 수(런타임이 cursor 와 비교해 넣음).
 * 안 읽은 줄이 있으면 done·need_user 는 바로 queued 로 간다(경쟁 방지).
 */
@Serializable
@SerialName("report")
data class Report(
    override val seq: Long,
    override val taskId: String,
    val generation: Int,
    val kind: ReportKind,
    val unread: Int = 0,
    /** need_approval 일 때 위험 단계 step_id */
    val step: String? = null,
) : OrchEvent()

/** 워커 프로세스가 비정상 종료하거나 멈춤 (running → retrying, attempts +1) */
@Serializable
@SerialName("process_failed")
data class ProcessFailed(
    override val seq: Long,
    override val taskId: String,
    val generation: Int,
    /** 다시 해도 같으므로(사용 한도 초과) 재시도하지 않고 바로 실패로 끝냄 */
    val giveUp: Boolean = false,
) : OrchEvent()

/** 재시도 대기가 끝남 (retrying → queued 또는 failed) */
@Serializable
@SerialName("retry_due")
data class RetryDue(override val seq: Long, override val taskId: String) : OrchEvent()

/** 워커가 쓴 토큰 사용량 누적. 예산을 넘으면 failed */
@Serializable
@SerialName("spend")
data class Spend(override val seq: Long, override val taskId: String, val generation: Int, val tokens: Long) : OrchEvent()

/** 후속 메시지(사용자 답·거절 전달·다시 시도)가 inbox 에 추가됨 */
@Serializable
@SerialName("inbox")
data class InboxAppended(override val seq: Long, override val taskId: String, val count: Int = 1) : OrchEvent()

/** 워커 훅이 inbox 를 여기까지 읽음 (상태는 안 바뀜) */
@Serializable
@SerialName("inbox_read")
data class InboxRead(override val seq: Long, override val taskId: String, val cursor: Int) : OrchEvent()

/** 위험 단계 승인 (waiting_approval → queued, 실행 결과는 inbox 로). step 당 한 번만 */
@Serializable
@SerialName("approve")
data class Approve(override val seq: Long, override val taskId: String, val step: String) : OrchEvent()

/** 승인 단계 실행 도중 앱이 꺼져 결과를 확인하지 못함: 재승인 가능하도록 승인 이력에서 해당 step 을 해제 */
@Serializable
@SerialName("approval_lost")
data class ApprovalLost(override val seq: Long, override val taskId: String, val step: String) : OrchEvent()

/** 완료 확정 (waiting_user·done·failed → closed) */
@Serializable
@SerialName("close")
data class Close(override val seq: Long, override val taskId: String) : OrchEvent()

/** 사용자가 취소 (closed·cancelled 가 아니면 어디서든 → cancelled) */
@Serializable
@SerialName("cancel")
data class Cancel(override val seq: Long, override val taskId: String) : OrchEvent()

/** Planner가 작업 트랙(FAST / FULL)을 기계 판정으로 확정 */
@Serializable
@SerialName("track_selected")
data class TrackSelected(
    override val seq: Long,
    override val taskId: String,
    val track: OrchTrack,
    val reason: String = "",
) : OrchEvent()

/** Fast-Track 실행 중 공유 계약 변경이 드러나 Full-Track으로 승격 */
@Serializable
@SerialName("track_escalated")
data class TrackEscalated(
    override val seq: Long,
    override val taskId: String,
    val from: OrchTrack = OrchTrack.FAST,
    val to: OrchTrack = OrchTrack.FULL,
    val reason: String = "",
) : OrchEvent()

/** 계약 파일의 SHA-256 해시를 동결(CONTRACT_FROZEN)하고 영향 워커를 기록 */
@Serializable
@SerialName("contract_frozen")
data class ContractFrozen(
    override val seq: Long,
    override val taskId: String,
    val contractId: String,
    val hash: String,
    val affectedTasks: Set<String> = emptySet(),
) : OrchEvent()

/** 워커가 계약 변경을 공식 요청(CHANGE_REQUEST). 계약 ID별 1회차 자동승인, 2회차 WAITING_USER */
@Serializable
@SerialName("contract_change_requested")
data class ContractChangeRequested(
    override val seq: Long,
    override val taskId: String,
    val contractId: String,
    val count: Int,
    val reason: String = "",
) : OrchEvent()

/** 기계 검사 게이트 결과: scope 이탈 없음 ∧ 계약 해시 일치 ∧ acceptance 테스트 통과 */
@Serializable
@SerialName("gate_evaluated")
data class GateEvaluated(
    override val seq: Long,
    override val taskId: String,
    val scopeOk: Boolean,
    val contractOk: Boolean,
    val testsOk: Boolean,
    val branch: String = "",
    val detail: String = "",
) : OrchEvent() {
    val passed: Boolean get() = scopeOk && contractOk && testsOk
}

/** 직렬 머지 큐 결과: NONE이면 DONE, SEMANTIC이면 원 워커 RETRYING 반려 */
@Serializable
@SerialName("merge_completed")
data class MergeCompleted(
    override val seq: Long,
    override val taskId: String,
    val commitSha: String = "",
    val conflictKind: MergeConflictKind = MergeConflictKind.NONE,
    val detail: String = "",
) : OrchEvent()

/** 이벤트 줄 직렬화. 종류는 "type" 필드 */
object OrchEventCodec {
    private val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
    }

    fun encode(event: OrchEvent): String = json.encodeToString(OrchEvent.serializer(), event)

    /** 한 줄을 읽음. 깨진 줄이나 모르는 종류는 null (재생에서 건너뜀) */
    fun decode(line: String): OrchEvent? = runCatching { json.decodeFromString(OrchEvent.serializer(), line) }.getOrNull()
}
