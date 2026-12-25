package com.mbta.app.orch.v2

import com.mbta.app.model.FailureKind
import com.mbta.app.model.InterruptedMessages
import com.mbta.app.model.classifyFailure
import com.mbta.app.model.limitNoticeOf
import com.mbta.app.model.limitResetOf
import com.mbta.app.data.TaskMeta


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

/**
 * 워커 작업 하나의 브리지 세션 이름 (작업마다 늘 같음: 진행 표시·중지를 이 이름으로 함).
 * 작업 번호는 폴더마다 t1 부터라, 폴더 id 를 넣어야 다른 폴더와 CLI 세션이 겹치지 않음
 */
fun workerSessionId(folderId: String, taskId: String): String = "orch2-$folderId-$taskId"

/** 메인 호출 창구. 구현은 폴더 메인이 쓰는 연결 그대로 */
interface OrchMainPort {
    suspend fun turn(prompt: String, cliSessionId: String): TurnResult
    /** [newConversation] 이면 저장된 CLI 대화를 잊고 새로 시작 (메인 교체) */
    suspend fun turn(prompt: String, cliSessionId: String, newConversation: Boolean): TurnResult = turn(prompt, cliSessionId)
    /** 진행 중인 메인 브리지·웹 호출을 중지 (사용자 취소 시) */
    suspend fun cancel() {}
}

/** 승인된 위험 단계를 앱이 실행하는 창구. 실제 구현은 OrchV2Engine 의 `GatewayApprovedRunner`, 기본값은 실행하지 않음 (아래 [DisabledApprovedCommandRunner]) */
interface ApprovedCommandRunner {
    /** 사용자에게 보일 결과 글(고정 문구) */
    suspend fun run(taskId: String, step: String): String
    /** [note] 는 워커가 승인을 요청하며 적은 설명 (기본 구현은 [run] 위임해 기존 테스트 호환) */
    suspend fun runWithNote(taskId: String, step: String, note: String): String = run(taskId, step)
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

/** 작업 하나에서 자동 승인하는 단계 수 한도. 넘으면 사용자에게 물음 (승인 요청이 끝없이 도는 것을 막음) */
const val MAX_AUTO_APPROVALS = 5

/** 메인 세션의 메타 파일 키 (작업 id 와 겹치지 않는 이름) */
const val MAIN_META_KEY = "_main"

/** 기다려도 낫지 않는 설정 오류인지 판별 ("연결" 이 들어가도 일시 지연이 아님) */
internal fun isConfigError(error: String): Boolean =
    listOf("메인 연결이 없음", "지원하지 않는 연결", "Remote Control 오류 (405)").any { error.contains(it) }

private val shortRateLimit = Regex("""rate[ _-]?limit""", RegexOption.IGNORE_CASE)

/**
 * 사용 한도에 걸려 일을 못 한 턴이면 그 안내, 아니면 null. 리셋 전에는 다시 해도 같으므로 재시도하지 않음.
 * 리셋 시각이 없는 짧은 속도 제한(rate limit)과, CLI 가 죽은 것(쓰던 답에 "한도" 같은 말이 있을 수 있음)은 전처럼 잠시 뒤 다시 시도함
 */
internal fun usageLimitOf(turn: TurnResult): String? {
    val error = turn.error
    if (error == null) return if (limitResetOf(turn.text) != null) limitNoticeOf(turn.text) else null
    if (error.contains(InterruptedMessages.CLI_DIED) || classifyFailure(error) != FailureKind.LIMIT_WAIT) return null
    return error.takeIf { limitResetOf(it) != null || !shortRateLimit.containsMatchIn(it) }
}

/** 네트워크 끊김·타임아웃 등 일시 응답 지연 오류인지 판별 (오류 사유 대신 앱 복귀 시 재시도) */
internal fun isTransientDelayError(error: String): Boolean {
    if (isConfigError(error)) return false
    val msg = error.lowercase()
    if (msg.contains("job not found")) return false
    return listOf(
        "timeout", "timed out", "failed to connect", "unable to resolve",
        "connection reset", "connection refused", "connection closed", "connection abort",
        "broken pipe", "eof", "socket", "network", "unreachable", "stream was reset",
        "연결", "시간 초과", "응답 지연", "지연", "네트워크", "통신",
    ).any { msg.contains(it) }
}
