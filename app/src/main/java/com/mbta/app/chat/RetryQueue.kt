package com.mbta.app.chat

/**
 * 실패한 단계를 다시 보내는 일을 메인의 기존 보낼 글 큐(`queuedPrompts`)에 줄 세우는 표식과 순서 규칙 (순수 함수).
 * 사용자가 새로 보낸 글은 항상 다시 보내기보다 먼저, 같은 단계는 한 번만 줄을 섬
 */
const val RETRY_QUEUE_PREFIX = "🔁 다시 보낼 단계"

private val retryIdsRegex = Regex("〔(a?)#([^〕]*)〕")

/** 큐에 넣을 표식 글: 사람이 읽는 단계 이름 뒤에 단계 id 를 붙임. [auto] 면 앱이 자동으로 보내는 것(`a#`) */
fun retryQueueText(titles: List<String>, stepIds: List<String>, auto: Boolean = false): String =
    "$RETRY_QUEUE_PREFIX: ${titles.joinToString(", ")} 〔${if (auto) "a" else ""}#${stepIds.joinToString(",")}〕"

/** 표식 글이 앱의 자동 다시 보내기인지 */
fun retryIsAuto(text: String): Boolean = retryIdsRegex.find(text)?.groupValues?.get(1) == "a"

fun isRetryQueueText(text: String): Boolean = text.startsWith(RETRY_QUEUE_PREFIX)

/** 표식 글의 단계 id 들. 표식이 아니면 빈 목록 */
fun retryStepIdsOf(text: String): List<String> =
    if (!isRetryQueueText(text)) emptyList()
    else retryIdsRegex.find(text)?.groupValues?.get(2)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

/** 사용자가 보낸 글을 큐에 더함: 다시 보내기 표식들보다 앞(표식이 없으면 맨 뒤) */
fun queueWithUserPrompt(queue: List<String>, text: String): List<String> {
    val firstRetry = queue.indexOfFirst { isRetryQueueText(it) }
    return if (firstRetry < 0) queue + text else queue.take(firstRetry) + text + queue.drop(firstRetry)
}

/** 다시 보내기 표식을 큐에 더함(뒤에). 이미 줄 선 단계는 빼고, 새로 줄 설 단계가 없으면 그대로 */
fun queueWithRetry(queue: List<String>, titles: Map<String, String>, stepIds: List<String>, auto: Boolean = false): List<String> {
    val queued = queue.flatMap { retryStepIdsOf(it) }.toSet()
    val fresh = stepIds.distinct().filter { it !in queued }
    if (fresh.isEmpty()) return queue
    return queue + retryQueueText(fresh.map { titles[it].orEmpty().ifBlank { it } }, fresh, auto)
}

/** 줄 서 있던 다시 보내기에서 [stepIds] 단계를 뺌(새 지시를 받았거나 완료됨). 남는 단계가 없으면 표식 글도 없앰 */
fun queueWithoutRetrySteps(queue: List<String>, stepIds: Set<String>, titles: Map<String, String>): List<String> =
    queue.mapNotNull { text ->
        val ids = retryStepIdsOf(text)
        if (ids.isEmpty() || ids.none { it in stepIds }) text
        else ids.filter { it !in stepIds }.takeIf { it.isNotEmpty() }?.let { retryQueueText(it.map { id -> titles[id].orEmpty().ifBlank { id } }, it, retryIsAuto(text)) }
    }
