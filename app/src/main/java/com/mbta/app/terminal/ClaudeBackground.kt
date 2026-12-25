package com.mbta.app.terminal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Claude Code 기록에서 끝나지 않은 백그라운드 작업(명령·서브에이전트·감시)을 셈.
 * 시작은 도구 결과의 작업 ID, 끝은 `<task-notification>` 의 `<status>`. 끝나면 CLI 가 스스로 이어서 답을 씀
 */
internal class ClaudeBackground {
    private val running = LinkedHashSet<String>()
    /** 끝났지만 아직 AI 에게 전달되지 않은 작업 (AI 가 다른 일을 하는 중이면 기다림) */
    private val undelivered = LinkedHashSet<String>()
    private var awaitingReply = false

    fun state() = AgyStreamParser.Background(running.toList(), undelivered.isNotEmpty() || awaitingReply)

    /** 답 하나가 끝남 */
    fun answered() {
        awaitingReply = false
    }

    fun add(obj: JsonObject) {
        when (obj.str("type")) {
            "queue-operation" -> finishedIn(obj.str("content")).forEach { if (running.remove(it)) undelivered.add(it) }
            "attachment" -> deliver((obj["attachment"] as? JsonObject)?.str("prompt").orEmpty())
            "user" -> {
                startedId(obj["toolUseResult"] as? JsonObject)?.let { running.add(it) }
                val text = textOf((obj["message"] as? JsonObject)?.get("content"))
                if (text.startsWith(INTERRUPTED)) awaitingReply = false else deliver(text)
            }
            "assistant" -> ((obj["message"] as? JsonObject)?.get("content") as? JsonArray)?.filterIsInstance<JsonObject>()
                ?.filter { it.str("type") == "tool_use" && it.str("name") in STOP_TOOLS }
                ?.forEach { call ->
                    val input = call["input"] as? JsonObject
                    STOP_KEYS.forEach { key -> input?.str(key)?.let { running.remove(it) } }
                }
        }
    }

    private fun deliver(text: String) {
        val ids = finishedIn(text)
        if (ids.isEmpty()) return
        running.removeAll(ids.toSet())
        undelivered.removeAll(ids.toSet())
        awaitingReply = true
    }

    /** 알림 글에 있는 끝난 작업의 ID. 상태가 없는 알림(감시가 보낸 중간 소식)은 끝난 것이 아님 */
    private fun finishedIn(text: String): List<String> {
        if (!text.trimStart().startsWith("<task-notification>")) return emptyList()
        return text.split("</task-notification>").filter { "<status>" in it }
            .mapNotNull { taskId.find(it)?.groupValues?.get(1)?.trim() }
    }

    private fun startedId(result: JsonObject?): String? {
        result ?: return null
        val async = result.flag("isAsync") || result.str("status") == "async_launched"
        return when {
            result.str("backgroundTaskId").isNotEmpty() -> result.str("backgroundTaskId")
            async -> result.str("agentId").ifEmpty { null }
            "persistent" in result -> result.str("taskId").ifEmpty { null }
            else -> null
        }
    }

    private fun textOf(content: Any?): String = when (content) {
        is JsonPrimitive -> content.contentOrNull.orEmpty()
        is JsonArray -> content.filterIsInstance<JsonObject>().filter { it.str("type") == "text" }.joinToString("\n") { it.str("text") }
        else -> ""
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

    private companion object {
        val taskId = Regex("<task-id>([^<]+)</task-id>")
        const val INTERRUPTED = "[Request interrupted by user"
        val STOP_TOOLS = setOf("TaskStop", "KillShell", "KillBash")
        val STOP_KEYS = listOf("task_id", "shell_id")
    }
}
