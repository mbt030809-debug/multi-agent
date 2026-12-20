package com.mbta.app.terminal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Claude Code 가 남기는 대화 기록(`~/.claude/projects/<폴더>/<세션ID>.jsonl`)에서
 * 마지막 턴의 답·도구 호출·종료 여부를 읽는 순수 파서. 화면 글자를 긁지 않으므로 마크다운 원문이 그대로 남는다.
 */
internal object ClaudeTranscript {

    data class Turn(
        /** 마지막 도구 호출 뒤의 답 본문 (마크다운 원문) */
        val text: String = "",
        /** 그 전의 중간 설명(`💬 …`)과 도구 호출(`Bash(…)`), 한 항목이 한 줄 */
        val log: List<String> = emptyList(),
        val done: Boolean = false,
        val isError: Boolean = false,
        val model: String = "",
        val inputTokens: Int = 0,
        val outputTokens: Int = 0,
        /** 답을 기다리는 AskUserQuestion 의 입력(JSON). 없으면 null */
        val question: String? = null
    )

    private const val INTERRUPTED = "[Request interrupted by user"
    private val TOOL_ARG_KEYS = listOf("command", "file_path", "pattern", "description", "query", "url", "prompt")
    private val whitespace = Regex("\\s+")
    private val localOutput = Regex("<local-command-stdout>([\\s\\S]*?)</local-command-stdout>")
    private val ansi = Regex("\u001b\\[[0-9;]*[A-Za-z]")

    /** 사용자 글이나 답 기록이 있는지. CLI 를 켤 때 생기는 부가 기록(모드 등)은 세지 않음 */
    fun hasMessage(lines: List<String>): Boolean = lines.any { line ->
        val obj = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@any false
        if (obj.flag("isSidechain") || obj.flag("isMeta")) return@any false
        when (obj.str("type")) {
            "user", "assistant" -> true
            "system" -> obj.str("subtype") == "local_command"
            else -> false
        }
    }

    fun parseTurn(lines: List<String>): Turn {
        val log = mutableListOf<String>()
        val texts = mutableListOf<String>()
        val usage = linkedMapOf<String, Pair<Int, Int>>()
        var done = false
        var isError = false
        var model = ""
        var questionId = ""
        var question: String? = null

        fun reset() {
            log.clear(); texts.clear(); usage.clear(); done = false; isError = false; question = null
        }

        for (line in lines) {
            val obj = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue
            if (obj.flag("isSidechain")) continue
            val message = obj["message"] as? JsonObject
            when (obj.str("type")) {
                "user" -> {
                    if (obj.flag("isMeta")) continue
                    val content = message?.get("content")
                    val blocks = (content as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    if (blocks.any { it.str("type") == "tool_result" }) {
                        if (blocks.any { it.str("tool_use_id") == questionId }) question = null
                        done = false
                        continue
                    }
                    val prompt = (content as? JsonPrimitive)?.contentOrNull
                        ?: blocks.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text") }
                    if (prompt.startsWith(INTERRUPTED)) done = true
                    // 새 질문이면 앞 턴을 버림. `<…>` 로 시작하는 것은 CLI 가 끼워 넣은 알림·명령 출력
                    else if (!prompt.startsWith("<")) reset()
                }
                "assistant" -> {
                    message ?: continue
                    val blocks = (message["content"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    var hasText = false
                    for (block in blocks) {
                        when (block.str("type")) {
                            "text" -> block.str("text").trim().takeIf { it.isNotEmpty() }?.let { texts.add(it); hasText = true }
                            "tool_use" -> {
                                // 질문 앞의 설명은 읽고 답해야 하므로 로그로 넘기지 않고 본문에 둠
                                if (block.str("name") != "AskUserQuestion") {
                                    texts.forEach { log.add("💬 " + oneLine(it)) }
                                    texts.clear()
                                    log.add(toolLine(block))
                                }
                                done = false
                                if (block.str("name") == "AskUserQuestion") {
                                    questionId = block.str("id")
                                    question = (block["input"] as? JsonObject)?.toString()
                                }
                            }
                        }
                    }
                    val failed = obj.flag("isApiErrorMessage")
                    if (failed) isError = true
                    val stop = message.str("stop_reason")
                    // 생각만 담긴 기록에도 end_turn 이 붙으므로 글이 있는 기록만 끝으로 봄
                    if (failed || (hasText && (stop == "end_turn" || stop == "stop_sequence" || stop == "max_tokens"))) done = true
                    message.str("model").takeIf { it.isNotEmpty() && !it.startsWith("<") }?.let { model = it }
                    (message["usage"] as? JsonObject)?.let { u ->
                        val input = u.int("input_tokens") + u.int("cache_creation_input_tokens") + u.int("cache_read_input_tokens")
                        usage[message.str("id")] = input to u.int("output_tokens")
                    }
                }
                "system" -> when (obj.str("subtype")) {
                    "turn_duration" -> done = true
                    "local_command" -> localOutput.find(obj.str("content"))?.let { m ->
                        val out = m.groupValues[1].replace(ansi, "").trim()
                        if (out.isNotEmpty()) texts.add(out)
                        done = true
                    }
                }
            }
        }
        return Turn(
            text = texts.joinToString("\n\n"),
            log = log,
            done = done,
            isError = isError,
            model = model,
            inputTokens = usage.values.sumOf { it.first },
            outputTokens = usage.values.sumOf { it.second },
            question = question
        )
    }

    private fun toolLine(block: JsonObject): String {
        val input = block["input"] as? JsonObject
        val arg = TOOL_ARG_KEYS.firstNotNullOfOrNull { key -> input?.str(key)?.takeIf { it.isNotBlank() } }
        val name = block.str("name")
        return if (arg == null) name else "$name(${oneLine(arg).take(160)})"
    }

    private fun oneLine(text: String): String = text.replace(whitespace, " ").trim()

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
}
