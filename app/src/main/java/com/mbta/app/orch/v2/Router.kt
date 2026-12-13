package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.OpenTask
import com.mbta.app.chat.v2.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 라우터 호출 백엔드. 지금은 브리지 Claude Code(haiku), 나중에 API 나 상주 프로세스로 바꿔 끼운다 */
interface RouterBackend {
    /** 시스템 지시와 입력을 보내고 답 글을 돌려줌. 실패하면 예외 */
    suspend fun complete(system: String, user: String): String
}

/** 라우터 입력: 메시지 1개 + 열린 작업(최대 20) + 최근 대화(최대 3) */
data class RouterInput(val message: String, val openTasks: List<OpenTask>, val recent: List<String>)

/** 라우터 결정. [parsed] 는 답을 JSON 으로 읽었는지(준수율 측정용) */
data class RouteDecision(val route: Route, val taskId: String?, val conf: Double, val parsed: Boolean, val reason: String)

/** 확신이 이 값보다 낮으면 unsure (설계 "conf < 0.7") */
const val ROUTER_MIN_CONF = 0.7

/** 라우터 제한 시간 (실측 약 7.6~7.9초라 여유를 둠) */
const val ROUTER_TIMEOUT_MS = 10_000L

/** 최근 대화와 작업 목록의 길이 한도 */
const val ROUTER_MAX_TASKS = 20
const val ROUTER_MAX_RECENT = 3
private const val LINE_LIMIT = 200

/** 라우터 시스템 지시 (설계의 router.md 에 해당). 도구·파일·명령을 쓰지 않고 답하지도 않는다 */
val ROUTER_SYSTEM_PROMPT: String = """
너는 오케(서브 배분) 전용 메시지 분류기다. 아무 도구도 쓰지 말고, 파일을 읽거나 쓰거나 명령을 실행하지 마라. 답을 하지 마라. 분류만 한다.
사용자가 이미 '오케' 버튼을 눌러 작업 지시로 보낸 메시지이므로, 일반 대화(chat) 여부는 판단하지 않는다.
입력: 사용자 메시지 1개, 열린 작업 목록(id·제목·상태), 최근 대화 몇 개.
route 는 다음 중 하나만 쓴다.
- new: 새로 맡길 독립 작업.
- follow: 열린 작업 하나에 대한 추가 지시·답변. 그때 task_id 를 반드시 쓴다.
- ack: 고마워·ㅇㅋ 같은 단순 맺음말.
- unsure: 판단이 어렵거나, 취소·승인·여러 작업에 걸친 말.
출력은 JSON 한 줄뿐이다. 다른 말을 붙이지 마라.
{"route":"new|follow|ack|unsure","task_id":"작업 id 또는 빈 문자열","conf":0~1 사이 숫자}
""".trimIndent()

/** 라우터 사용자 입력 조립 (순수 함수) */
fun buildRouterUserPrompt(input: RouterInput): String = buildString {
    append("[메시지]\n").append(input.message.take(LINE_LIMIT * 4)).append('\n')
    append("\n[열린 작업]\n")
    val tasks = input.openTasks.take(ROUTER_MAX_TASKS)
    if (tasks.isEmpty()) append("(없음)\n")
    tasks.forEach {
        append("- ").append(it.id)
        if (it.title.isNotBlank()) append(" | ").append(it.title.take(LINE_LIMIT).replace('\n', ' '))
        append(" | ").append(it.state.name.lowercase()).append('\n')
    }
    append("\n[최근 대화]\n")
    val recent = input.recent.takeLast(ROUTER_MAX_RECENT)
    if (recent.isEmpty()) append("(없음)\n")
    recent.forEach { append("- ").append(it.take(LINE_LIMIT).replace('\n', ' ')).append('\n') }
}

/**
 * 라우터 답 읽기 (순수 함수). 깨진 JSON, route 밖의 값, conf 없음·범위 밖, conf < [ROUTER_MIN_CONF],
 * follow 인데 task_id 없음(또는 열린 작업에 없음) 은 모두 unsure.
 */
fun parseRouterReply(raw: String, openTaskIds: Set<String>): RouteDecision {
    fun unsure(why: String) = RouteDecision(Route.UNSURE, null, 0.0, parsed = false, reason = why)
    val s = raw.indexOf('{')
    val e = raw.lastIndexOf('}')
    if (s < 0 || e <= s) return unsure("JSON 객체 없음")
    val obj = runCatching { Json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull()
        ?: return unsure("JSON 문법 오류")
    val routeName = obj["route"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
    val route = when (routeName) {
        "chat" -> Route.CHAT
        "new" -> Route.NEW
        "follow" -> Route.FOLLOW
        "ack" -> Route.ACK
        "unsure" -> Route.UNSURE
        else -> return unsure("route 값이 범위 밖: $routeName")
    }
    val conf = (obj["conf"] as? JsonPrimitive)?.doubleOrNull ?: return unsure("conf 없음")
    if (conf < 0.0 || conf > 1.0) return unsure("conf 범위 밖")
    if (conf < ROUTER_MIN_CONF) return RouteDecision(Route.UNSURE, null, conf, parsed = true, reason = "확신 낮음 $conf")
    if (route == Route.FOLLOW) {
        val id = obj["task_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return RouteDecision(Route.UNSURE, null, conf, parsed = true, reason = "follow 인데 task_id 없음")
        if (id !in openTaskIds) return RouteDecision(Route.UNSURE, null, conf, parsed = true, reason = "열린 작업이 아닌 id $id")
        return RouteDecision(Route.FOLLOW, id, conf, parsed = true, reason = "라우터")
    }
    return RouteDecision(route, null, conf, parsed = true, reason = "라우터")
}

/**
 * 라우터 호출. 백엔드 오류·제한 시간 초과·답 읽기 실패는 모두 unsure (재시도 없음, 설계 "실패와 재시도" 1행).
 * 취소(코루틴 취소)는 삼키지 않고 다시 던진다.
 */
class Router(private val backend: RouterBackend, private val timeoutMs: Long = ROUTER_TIMEOUT_MS) {
    suspend fun route(input: RouterInput): RouteDecision {
        val ids = input.openTasks.map { it.id }.toSet()
        val user = buildRouterUserPrompt(input)
        return try {
            withTimeoutOrNull(timeoutMs) {
                parseRouterReply(backend.complete(ROUTER_SYSTEM_PROMPT, user), ids)
            } ?: RouteDecision(Route.UNSURE, null, 0.0, parsed = false, reason = "제한 시간 초과")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RouteDecision(Route.UNSURE, null, 0.0, parsed = false, reason = "라우터 오류: ${e.javaClass.simpleName}")
        }
    }
}
