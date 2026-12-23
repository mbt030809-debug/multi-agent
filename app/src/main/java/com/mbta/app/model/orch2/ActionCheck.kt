package com.mbta.app.model.orch2

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** 메인 액션 6개 (설계의 actions). 이 밖의 액션은 없다 */
sealed interface MainAction {
    data class StartTask(
        val title: String,
        val note: String = "",
        val srcMsgIds: List<Long>,
        val scopeGlobs: List<String> = emptyList(),
        val sharedResources: Set<ResourceTag> = emptySet(),
        val contractId: String? = null,
        val contractHash: String? = null,
        val estimatedFiles: Int = 1,
        val role: String = "",
    ) : MainAction
    data class SendToTask(val taskId: String, val text: String) : MainAction
    data class Approve(val taskId: String, val stepId: String) : MainAction
    data class CancelTask(val taskId: String) : MainAction
    data class CloseTask(val taskId: String) : MainAction
    data class MemoryWrite(val op: String, val text: String) : MainAction
}

/** 거부된 액션과 이유 (action_rejected 이벤트의 내용) */
data class Rejection(val index: Int, val reason: String)

/** 메인 답 한 번: 말(say)과 액션 목록. 파싱 실패는 [parseMainReply] 가 null. [ask] 는 사용자 결정이 필요해 바로 보여 줄 말 */
data class MainReply(val say: String, val actions: List<MainAction>, val parseErrors: List<Rejection>, val ask: Boolean = false)

/** 최대 열린 작업 수 (설계: 라우터 입력은 열린 작업 최대 20개) */
const val MAX_OPEN_TASKS = 20
const val MAX_MEMORY_TEXT = 4000
const val MAX_TITLE = 60

/**
 * 액션 묶음을 검사한다. 하나라도 거부되면 묶음 전체를 거부한다(say 는 표시하지 않고 action_rejected 로 메인을 다시 부른다).
 * 같은 묶음 안의 start_task 로 만든 작업은 [idFor] 가 준 id 로 뒤 액션에서 참조할 수 있다.
 * 묶음 안의 앞 액션 결과는 상태 전이로 시뮬레이션하지 않는다(시작 하나만 반영). 상태 변화는 실행 때 전이 함수가 맡는다.
 */
fun validateBatch(tasks: Map<String, Task>, actions: List<MainAction>, idFor: (Int) -> String): List<Rejection> {
    val out = mutableListOf<Rejection>()
    val known = tasks.toMutableMap()
    actions.forEachIndexed { i, a ->
        fun reject(reason: String) { out += Rejection(i, reason) }
        fun open(id: String): Task? = known[id]?.takeIf { it.isOpen }
        when (a) {
            is MainAction.StartTask -> {
                val title = a.title.trim()
                when {
                    title.isEmpty() -> reject("제목이 비어 있음")
                    title.length > MAX_TITLE -> reject("제목이 너무 김 (최대 $MAX_TITLE 자)")
                    a.srcMsgIds.isEmpty() -> reject("근거 메시지(src_msg_ids)가 없음")
                    known.values.count { it.isOpen } >= MAX_OPEN_TASKS -> reject("열린 작업이 최대 $MAX_OPEN_TASKS 개")
                    else -> known[idFor(i)] = Task(id = idFor(i), title = title, state = TaskState.QUEUED)
                }
            }
            is MainAction.SendToTask ->
                when {
                    a.text.isBlank() -> reject("보낼 글이 비어 있음")
                    known[a.taskId] == null -> reject("없는 작업 ${a.taskId}")
                    open(a.taskId) == null -> reject("끝난 작업 ${a.taskId}")
                }
            is MainAction.Approve -> {
                val t = known[a.taskId]
                when {
                    t == null -> reject("없는 작업 ${a.taskId}")
                    t.state != TaskState.WAITING_APPROVAL -> reject("승인 대기 중이 아님 (${t.state})")
                    t.pendingStep != a.stepId -> reject("승인 대상 단계가 아님 (대상 ${t.pendingStep}, 요청 ${a.stepId})")
                    a.stepId in t.approvedSteps -> reject("이미 승인한 단계 ${a.stepId}")
                }
            }
            is MainAction.CancelTask ->
                when {
                    known[a.taskId] == null -> reject("없는 작업 ${a.taskId}")
                    open(a.taskId) == null -> reject("이미 끝난 작업 ${a.taskId}")
                }
            is MainAction.CloseTask -> {
                val t = known[a.taskId]
                when {
                    t == null -> reject("없는 작업 ${a.taskId}")
                    t.state != TaskState.WAITING_USER && t.state != TaskState.DONE && t.state != TaskState.FAILED ->
                        reject("확정할 수 없는 상태 (${t.state})")
                }
            }
            is MainAction.MemoryWrite -> {
                val text = a.text.trim()
                when {
                    a.op != "append" && a.op != "replace" -> reject("memory_write 의 op 은 append 또는 replace")
                    text.isEmpty() -> reject("메모리 글이 비어 있음")
                    text.length > MAX_MEMORY_TEXT -> reject("메모리 글이 너무 김 (최대 $MAX_MEMORY_TEXT 자)")
                }
            }
        }
    }
    return out
}

/**
 * 메인 답 JSON `{"say": "...", "actions": [...]}` 을 읽는다. 깨진 JSON 은 null.
 * 모르는 액션 이름이나 필수 값이 빠진 액션은 [MainReply.parseErrors] 로 모아 거부 대상이 되게 한다.
 */
fun parseMainReply(raw: String): MainReply? {
    val s = raw.indexOf('{')
    val e = raw.lastIndexOf('}')
    if (s < 0 || e <= s) return null
    val obj = runCatching { Json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() ?: return null
    val say = obj["say"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val arr: JsonArray = obj["actions"] as? JsonArray ?: JsonArray(emptyList())
    val errors = mutableListOf<Rejection>()
    val actions = arr.mapIndexedNotNull { i, el ->
        val o = el as? JsonObject
        val parsed = o?.let { toAction(it) }
        if (parsed == null) errors += Rejection(i, "알 수 없거나 값이 빠진 액션")
        parsed
    }
    val ask = (obj["ask"] as? JsonPrimitive)?.booleanOrNull == true
    return MainReply(say = say, actions = actions, parseErrors = errors, ask = ask)
}

private fun toAction(o: JsonObject): MainAction? {
    fun str(k: String) = o[k]?.jsonPrimitive?.contentOrNull
    return when (str("action")) {
        "start_task" -> {
            val ids = (o["src_msg_ids"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: return null
            val scope = (o["scope"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val resources = (o["resources"] as? JsonArray)
                ?.mapNotNull { el ->
                    el.jsonPrimitive.contentOrNull?.trim()?.uppercase()?.let { name ->
                        runCatching { ResourceTag.valueOf(name) }.getOrNull()
                    }
                }
                ?.toSet()
                .orEmpty()
            val contractId = str("contract_id")?.trim()?.takeIf { it.isNotEmpty() }
            val contractHash = str("contract_hash")?.trim()?.takeIf { it.isNotEmpty() }
            val estFiles = o["estimated_files"]?.jsonPrimitive?.intOrNull ?: scope.size.coerceAtLeast(1)
            val role = str("role")?.trim()?.lowercase().orEmpty()
            MainAction.StartTask(
                title = str("title") ?: return null,
                note = str("note").orEmpty(),
                srcMsgIds = ids,
                scopeGlobs = scope,
                sharedResources = resources,
                contractId = contractId,
                contractHash = contractHash,
                estimatedFiles = estFiles,
                role = role,
            )
        }
        "send_to_task" -> MainAction.SendToTask(taskId = str("task_id") ?: return null, text = str("text") ?: return null)
        "approve" -> MainAction.Approve(taskId = str("task_id") ?: return null, stepId = str("step_id") ?: return null)
        "cancel_task" -> MainAction.CancelTask(taskId = str("task_id") ?: return null)
        "close_task" -> MainAction.CloseTask(taskId = str("task_id") ?: return null)
        "memory_write" -> MainAction.MemoryWrite(op = str("op") ?: return null, text = str("text") ?: return null)
        else -> null
    }
}
