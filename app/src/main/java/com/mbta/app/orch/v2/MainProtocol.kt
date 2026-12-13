package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.Task
import com.mbta.app.model.orch2.Rejection

/** 메인 시스템 지시 (상수). 메인은 사용자에게 말하는 유일한 주체이고, 기다리지 않는다 */
const val MAIN_SYSTEM_PROMPT = """너는 폴더 메인이다. 사용자에게 말하는 주체는 너 하나다.
도구를 쓰지 말고, 파일을 읽거나 명령을 실행하지 마라. 워커는 따로 돌고 너는 기다리지 않는다.
답은 JSON 객체 하나만: {"say":"사용자에게 할 말","actions":[...]}
액션 종류:
- start_task: {"action":"start_task","title":"짧은 제목","note":"워커에게 줄 메모","src_msg_ids":[메시지 번호]}
- send_to_task: {"action":"send_to_task","task_id":"t번호","text":"워커에게 전할 글"}
- approve: {"action":"approve","task_id":"t번호","step_id":"승인할 단계"}
- cancel_task: {"action":"cancel_task","task_id":"t번호"}
- close_task: {"action":"close_task","task_id":"t번호"}
- memory_write: {"action":"memory_write","op":"append|replace","text":"기억할 내용"}
오케 버튼으로 들어온 지시는 크기와 무관하게 start_task 로 새 워커(플랜 기반)에 맡긴다. 지시가 모호해 배분이 불가능할 때만 actions 를 비우고 say 에 확인 질문을 적는다."""

/** 메인 호출 한도 (교체 기준). 호출 수 또는 마지막 입력 토큰이 한도의 60% 에 닿으면 교체 */
const val MAIN_CALL_LIMIT = 50
const val MAIN_CONTEXT_TOKENS = 200_000L

fun shouldRotate(calls: Int, lastInputTokens: Long, contextTokens: Long = MAIN_CONTEXT_TOKENS): Boolean =
    calls >= MAIN_CALL_LIMIT || lastInputTokens * 10 >= contextTokens * 6

/**
 * 메인 입력 조립 (순수 함수). 새 세션(fresh)이면 메모리·최근 대화까지 붙이고, 이어 가는 세션이면 새 이벤트와 작업 목록만 붙인다.
 */
fun buildMainPrompt(batch: List<String>, memory: String, tasks: List<Task>, recent: List<String>, fresh: Boolean): String = buildString {
    if (fresh) {
        append("[메모리]\n").append(memory.ifBlank { "(없음)" }).append("\n\n")
        append("[최근 대화]\n")
        recent.takeLast(20).forEach { append("- ").append(it.replace('\n', ' ')).append('\n') }
        append('\n')
    }
    append("[작업 목록]\n")
    val open = tasks.filter { it.isOpen }.sortedBy { it.id.drop(1).toIntOrNull() ?: 0 }
    if (open.isEmpty()) append("(없음)\n")
    open.forEach { t ->
        append("- ").append(t.id).append(" | ").append(t.state.name.lowercase()).append(" | ").append(t.title)
        t.pendingStep?.let { append(" | 승인 대기 단계: ").append(it) }
        append('\n')
    }
    append("\n[새 이벤트]\n")
    batch.forEach { append(it).append('\n') }
    append("\nJSON 객체 하나로 답하라.")
}

/** 액션 거부 알림 (거부된 번호와 사유). 메인은 이 알림으로 한 번 다시 답한다 */
fun rejectionNotice(rejections: List<Rejection>): String =
    "[액션 거부] " + rejections.joinToString("; ") { "#${it.index}: ${it.reason}" } + ". 거부된 것을 빼고 다시 JSON 을 내라."
