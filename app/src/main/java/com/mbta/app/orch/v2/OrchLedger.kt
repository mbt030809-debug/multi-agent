package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.OrchRequest
import com.mbta.app.model.orch2.Task
import com.mbta.app.model.orch2.TaskState

// 명령 장부: 사용자 명령마다 맡은 작업을 적어 두고, 모두 끝났을 때 한 번에 답하기 위한 순수 함수.

private val WORKER_REPORT = Regex("^\\[워커 보고] (t\\d+) (완료|질문|승인 필요)")
private val USER_LINE = Regex("^\\[사용자] #(\\d+): ")
private val HOLDABLE_HEADS = listOf("[작업 실패] ", "[워커 멈춤] ", "[게이트 실패] ", "[머지 완료] ", "[머지 충돌] ", "[자동 승인] ")

/** 다른 작업이 도는 동안 메인에게 보내지 않고 모아 둘 줄인지. 사용자 글·질문·승인 요청·계약 변경 요청은 바로 보냄 */
internal fun isHoldableReport(line: String): Boolean {
    if ("[CHANGE_REQUEST " in line) return false
    val report = WORKER_REPORT.find(line) ?: return HOLDABLE_HEADS.any { line.startsWith(it) }
    return when (report.groupValues[2]) {
        "완료" -> true
        "승인 필요" -> "(자동 승인:" in line
        else -> false
    }
}

/** 워커 보고 줄의 작업 id */
internal fun reportTaskId(line: String): String? = WORKER_REPORT.find(line)?.groupValues?.get(1)

/** `[사용자] #번호: 글` 줄의 메시지 번호 */
internal fun userMsgId(line: String): Long? = USER_LINE.find(line)?.groupValues?.get(1)?.toLongOrNull()

internal fun TaskState?.isWaiting(): Boolean = this == TaskState.WAITING_USER || this == TaskState.WAITING_APPROVAL

internal fun TaskState?.isWorking(): Boolean = this == TaskState.QUEUED || this == TaskState.RUNNING || this == TaskState.RETRYING

/** [msgIds] 명령에 작업을 연결 */
internal fun List<OrchRequest>.linkTask(msgIds: Collection<Long>, taskId: String): List<OrchRequest> =
    map { if (it.msgId in msgIds && taskId !in it.taskIds) it.copy(taskIds = it.taskIds + taskId) else it }

/**
 * 답을 보여 준 뒤 남길 명령: 사용자 답을 기다리는 작업이 딸린 것만.
 * 사용자를 기다린 시간은 일한 시간이 아니므로 보낸 시각을 지움 (다음 글부터 다시 셈)
 */
internal fun List<OrchRequest>.afterAnswer(tasks: Map<String, Task>): List<OrchRequest> =
    filter { r -> r.taskIds.any { tasks[it]?.state.isWaiting() } }.map { it.copy(atMs = 0L) }

/** 답을 모으는 중인 명령들 가운데 가장 먼저 보낸 시각. 없으면 null */
internal fun roundStart(requests: List<OrchRequest>): Long? =
    requests.filter { it.atMs > 0L }.minOfOrNull { it.atMs }

/** (끝난 작업 수, 맡긴 작업 수). 실패·취소도 더 기다릴 것이 없으므로 끝난 것으로 셈 */
internal fun roundProgress(requests: List<OrchRequest>, tasks: Map<String, Task>): Pair<Int, Int> {
    val ids = requests.flatMap { it.taskIds }.distinct()
    return ids.count { val s = tasks[it]?.state; !s.isWorking() && !s.isWaiting() } to ids.size
}

private fun stateLabel(state: TaskState?): String = when (state) {
    TaskState.DONE, TaskState.CLOSED -> "완료"
    TaskState.FAILED -> "실패"
    TaskState.CANCELLED, null -> "취소됨"
    TaskState.WAITING_USER -> "사용자 답 대기"
    TaskState.WAITING_APPROVAL -> "승인 대기"
    else -> "진행 중"
}

/** 일이 남아 있을 때 메인 입력에 덧붙이는 안내 */
internal fun busyNote(tasks: Collection<Task>): String {
    val working = tasks.filter { it.state.isWorking() }.joinToString(", ") { it.id }.ifEmpty { "앱 처리 중" }
    return "[진행 중] $working. 이번 say 는 사용자에게 바로 보이지 않고 앱이 보관했다가 모든 작업이 끝나면 함께 보여 준다. " +
        "워커의 질문·승인 요청이 있거나 지금 사용자의 결정이 꼭 필요하면 \"ask\":true 를 넣고 say 에 그 질문만 적어라."
}

/** 모두 끝났을 때 메인 입력에 덧붙이는 장부. 명령 하나를 작업 하나로 처리했고 보관한 답도 없으면 덧붙이지 않음 */
internal fun summaryNote(requests: List<OrchRequest>, held: List<String>, tasks: Map<String, Task>): String? {
    if (held.isEmpty() && requests.size <= 1 && requests.all { it.taskIds.size <= 1 }) return null
    return buildString {
        append("[명령 장부]\n")
        requests.sortedBy { it.msgId }.forEach { r ->
            append("- #").append(r.msgId).append(' ').append(r.text.replace('\n', ' ').take(200)).append(" → ")
            append(if (r.taskIds.isEmpty()) "맡긴 작업 없음" else r.taskIds.joinToString(", ") { "$it ${stateLabel(tasks[it]?.state)}" })
            append('\n')
        }
        if (held.isNotEmpty()) {
            append("[보관한 답] 사용자는 아직 보지 못했다\n")
            held.forEach { append("- ").append(it.replace("\n", "\n  ")).append('\n') }
        }
        append("[종합] 모든 작업이 끝났다. 장부의 명령마다 결과를 번호 순서로 빠짐없이 say 하나에 정리하라. ")
        append("보관한 답의 내용도 넣되 접수·시작 인사는 빼라. 실패·취소한 작업도 적어라. ")
        append("아직 처리하지 않은 명령이 있으면 지금 start_task 로 시작하라(그러면 이번 say 는 보관된다). 답을 기다리는 질문이 있으면 끝에 함께 적어라.")
    }
}
