package com.mbta.app.orch.v2

import com.mbta.app.model.orch2.ReportKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json

/** 워커가 구현 중 공유 계약 변경이 필요할 때 올리는 공식 요청 (CHANGE_REQUEST) */
data class WorkerChangeRequest(
    val contractId: String,
    val reason: String,
)

/** 워커가 마지막에 낸 보고 (중간 보고 없음) */
data class WorkerReport(
    val kind: ReportKind,
    val summary: String,
    val question: String,
    val step: String?,
    val outputs: List<String>,
    val memorySuggestions: List<String>,
    val changeRequest: WorkerChangeRequest? = null,
)

/** 워커 시스템 지시 (상수). 도구·명령은 권한 플래그가 막고, 위험한 일은 보고로 넘긴다 */
const val WORKER_SYSTEM_PROMPT = """너는 워커다. 맡은 작업 폴더에서 맡은 일만 한다.
중간 보고 없이 일을 끝낸 뒤, 마지막에 보고 JSON 객체 하나만 출력한다. 다른 말은 붙이지 마라.
git commit·push·태그, 릴리즈, APK 빌드·배포·삭제처럼 위험한 명령은 실행하지 말고 need_approval 로 보고한다(step 에 단계 이름).
사용자의 답이 있어야 하면 need_user 로 보고하고 question 에 물을 말을 적는다."""

/** 보고 형식 (상수). 상태 값은 done · need_user · need_approval 셋뿐 */
const val WORKER_REPORT_FORMAT = """{"status":"done|need_user|need_approval","summary":"한 줄 요약","question":"need_user 일 때 질문, 아니면 빈 문자열","step":"need_approval 일 때 단계 이름, 아니면 빈 문자열","outputs":["만든 파일 경로"],"memory_suggestions":["남길 가치가 있는 사실"]}"""

/** 첫 실행 브리프: 사용자 원문(inbox 줄들) + 메모리 + 작업 규칙 + 보고 형식 */
fun buildWorkerPrompt(title: String, lines: List<String>, memory: String): String = buildString {
    append("[작업] ").append(title).append('\n')
    append("\n[사용자 요청 원문]\n")
    lines.forEachIndexed { i, l -> append("(").append(i + 1).append(") ").append(l).append('\n') }
    append("\n[메모리]\n").append(memory.ifBlank { "(없음)" }).append('\n')
    append("\n[작업 규칙]\n- 맡은 폴더 밖은 건드리지 않는다.\n- 질문이 필요하면 need_user, 위험한 단계는 need_approval.\n")
    append("\n[보고 형식]\n").append(WORKER_REPORT_FORMAT).append('\n')
}

/** 재개 프롬프트: 턴이 끝난 뒤 도착한 후속 메시지만 붙인다 */
fun buildWorkerResumePrompt(unread: List<String>): String = buildString {
    append("[새 메시지]\n")
    unread.forEach { append("- ").append(it).append('\n') }
    append("\n이어서 하고, 끝나면 보고 JSON 을 출력하라.\n[보고 형식]\n").append(WORKER_REPORT_FORMAT)
}

/** 보고 형식이 깨졌을 때 같은 세션에 한 번 더 요청하는 글 */
fun buildWorkerFormatRetryPrompt(): String =
    "보고 형식이 맞지 않았다. 일은 다시 하지 말고 보고 JSON 객체 하나만 다시 출력하라.\n[보고 형식]\n$WORKER_REPORT_FORMAT"

/**
 * 보고 읽기 (순수 함수). 마지막 `{`~`}` 를 JSON 으로 읽는다.
 * 상태 값이 셋 밖이거나, need_approval 인데 step 이 없으면 null (재요청 대상).
 */
fun parseWorkerReport(raw: String): WorkerReport? {
    val s = raw.indexOf('{')
    val e = raw.lastIndexOf('}')
    if (s < 0 || e <= s) return null
    val obj = runCatching { Json.parseToJsonElement(raw.substring(s, e + 1)).let { it as JsonObject } }.getOrNull() ?: return null
    val kind = when (obj["status"]?.let { (it as? JsonPrimitive)?.contentOrNull }) {
        "done" -> ReportKind.DONE
        "need_user" -> ReportKind.NEED_USER
        "need_approval" -> ReportKind.NEED_APPROVAL
        else -> return null
    }
    fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    fun list(k: String) = (obj[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { v -> v.isNotEmpty() } }.orEmpty()
    val step = str("step").takeIf { it.isNotEmpty() }
    if (kind == ReportKind.NEED_APPROVAL && step == null) return null
    val crObj = obj["change_request"] as? JsonObject
    val changeRequest = crObj?.let { cr ->
        val cid = (cr["contract_id"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        val reason = (cr["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        if (cid.isNotEmpty()) WorkerChangeRequest(cid, reason) else null
    }
    return WorkerReport(kind, str("summary"), str("question"), step, list("outputs"), list("memory_suggestions"), changeRequest)
}
