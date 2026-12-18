package com.mbta.app.chat.v2

import com.mbta.app.model.orch2.TaskState

/** 라우터 route 5개. 이 밖의 값은 없다 (설계 "라우터 route 값") */
enum class Route { CHAT, NEW, FOLLOW, ACK, UNSURE }

/** 규칙 분류에 쓰는 메시지 한 개 */
data class Incoming(
    val msgId: Long,
    val text: String,
    /** 작업 메시지(또는 그 작업을 전한 메인 메시지)에 대한 답장·인용이면 그 작업 id */
    val replyToTaskId: String? = null,
)

/** 열린 작업 한 줄 (규칙 분류·배분 직전 확인용) */
data class OpenTask(val id: String, val state: TaskState, val title: String = "")

/** 규칙 분류 결과: 정해짐 또는 모델(라우터)에게 물어야 함 */
sealed interface RuleResult {
    data class Decided(val route: Route, val taskId: String? = null, val why: String) : RuleResult
    data object NeedModel : RuleResult
}

/**
 * 취소·승인 단어. 짧은 말(명령투)에 이런 단어가 있으면 규칙으로 정하지 않고 메인에게 넘긴다 (설계: 취소·승인은 unsure).
 * 긴 글은 작업 설명 안에 단어가 섞인 것일 뿐이라(예: "승인 화면을 고쳐 줘") 해당하지 않는다.
 */
private val CANCEL_OR_APPROVE = listOf("취소", "중단", "중지", "멈춰", "그만", "승인", "허용", "허락", "허가")

/** 맺음말 목록 (공백·문장부호·대소문자를 지운 뒤 전체가 같을 때만) */
private val ACK_WORDS = setOf(
    "고마워", "고마워요", "고맙다", "고맙습니다", "감사", "감사해", "감사해요", "감사합니다", "땡큐", "thx", "thanks",
    "ㅇㅋ", "ㅇㅋㅇㅋ", "오케이", "오케", "ok", "okay", "ㅇㅇ", "좋아", "좋아요", "굿", "👍", "수고", "수고해", "수고했어",
    "수고하셨습니다", "ㄱㅅ", "ㄳ", "ㅎㅎ감사",
)

/** 정규화: 소문자, 공백·문장부호 제거 */
internal fun normalizeForAck(text: String): String =
    text.lowercase().filter { !it.isWhitespace() && it !in ".,!?~^;:'\"…" }

fun isAckText(text: String): Boolean = normalizeForAck(text) in ACK_WORDS

const val CANCEL_OR_APPROVE_MAX_LEN = 20

fun hasCancelOrApproveWord(text: String): Boolean {
    val t = text.trim()
    return t.length <= CANCEL_OR_APPROVE_MAX_LEN && CANCEL_OR_APPROVE.any { t.contains(it) }
}

/** 명시 명령: "/new" 는 새 작업, "/t<id>" 는 그 작업으로 가는 후속 메시지 */
private val TASK_COMMAND = Regex("""^/t(\S+)""")
/** "/new" 뒤에 공백이나 줄바꿈이 오거나 끝일 때만 (/newer 같은 말은 아님) */
private val NEW_COMMAND = Regex("""^/new(\s|$)""")

/**
 * 모델 없는 규칙 분류 (설계 "메시지 흐름 2번"). 맞으면 라우터를 부르지 않는다.
 * 순서: 명시 명령 → 답장 → 맺음말 → 그 밖은 모델에게.
 */
fun classifyByRule(msg: Incoming, tasks: List<OpenTask>): RuleResult {
    val text = msg.text.trim()
    if (NEW_COMMAND.containsMatchIn(text)) return RuleResult.Decided(Route.NEW, why = "명시 명령 /new")
    TASK_COMMAND.find(text)?.let { m ->
        val id = "t" + m.groupValues[1]
        return if (tasks.any { it.id == id }) RuleResult.Decided(Route.FOLLOW, id, "명시 명령 /t")
        else RuleResult.Decided(Route.UNSURE, why = "없는 작업 명령 /t")
    }
    // 취소·승인 말은 어디로 가든 메인이 판단
    if (hasCancelOrApproveWord(text)) return RuleResult.Decided(Route.UNSURE, why = "취소·승인 단어")
    msg.replyToTaskId?.let { id -> return RuleResult.Decided(Route.FOLLOW, id, "작업 메시지에 대한 답장") }
    // 사용자 답을 기다리는 작업이 있으면 맺음말도 답일 수 있으므로 규칙을 끈다
    val waiting = tasks.any { it.state == TaskState.WAITING_USER || it.state == TaskState.WAITING_APPROVAL }
    if (!waiting && isAckText(text)) return RuleResult.Decided(Route.ACK, why = "맺음말")
    return RuleResult.NeedModel
}

/**
 * 배분 직전 상태 확인 (설계 "메시지 흐름 5번"): follow 대상이 승인 대기·확정·취소면 unsure 로 바꾼다.
 * 대상 작업이 없으면(목록에서 사라짐) 역시 unsure.
 */
fun checkBeforeDispatch(route: Route, taskId: String?, tasks: List<OpenTask>): Route {
    if (route != Route.FOLLOW) return route
    val t = tasks.firstOrNull { it.id == taskId } ?: return Route.UNSURE
    return when (t.state) {
        TaskState.WAITING_APPROVAL, TaskState.CLOSED, TaskState.CANCELLED -> Route.UNSURE
        else -> Route.FOLLOW
    }
}

/**
 * 메시지 배분 순서 (설계 "메시지 흐름 4번"): 분류는 병렬로 끝나도 배분은 msg_id 순서로만.
 * 앞 메시지가 아직 분류 중이면 뒤 메시지는 기다린다. [classified] 는 분류가 끝난 msg_id.
 * 지금 배분해도 되는 msg_id 를 순서대로 돌려준다(앞에서부터 끊기지 않는 연속 구간).
 */
fun dispatchableInOrder(pendingIds: List<Long>, classified: Set<Long>): List<Long> =
    pendingIds.sorted().takeWhile { it in classified }

/**
 * 같은 작업으로 가는 뒤 메시지는, 메인에 넘긴 앞 메시지가 아직 처리 전이면 메인 처리 뒤로 보류 (설계 "메시지 흐름 4번").
 * [mainPending] 은 메인에 넘겨 아직 처리 전인 (msg_id, 작업 id) 목록.
 */
fun heldBehindMain(msg: Incoming, routedTaskId: String?, mainPending: List<Pair<Long, String?>>): Boolean =
    routedTaskId != null && mainPending.any { (id, task) -> task == routedTaskId && id < msg.msgId }

/** 라우터는 메시지마다 병렬, 동시에 최대 [MAX_ROUTER_CONCURRENCY] 개 (설계 "동시성") */
const val MAX_ROUTER_CONCURRENCY = 4

fun canStartRouterCall(inFlight: Int): Boolean = inFlight < MAX_ROUTER_CONCURRENCY

/**
 * 규칙에 안 걸린 메시지를 어떻게 할지 (설계: 라우터는 메인이 바쁠 때만).
 * 메인이 쉬고 있으면 라우터를 부르지 않고 메인이 판단(unsure). 바쁘면 라우터가 분류해 바로 배분한다.
 */
sealed interface NeedModelAction {
    data object CallRouter : NeedModelAction
    data object SendToMain : NeedModelAction
}

fun whenNeedModel(mainBusy: Boolean): NeedModelAction = if (mainBusy) NeedModelAction.CallRouter else NeedModelAction.SendToMain
