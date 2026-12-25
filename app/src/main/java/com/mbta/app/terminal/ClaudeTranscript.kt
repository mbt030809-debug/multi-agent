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
        /** 질문 앞의 설명과 마지막 도구 호출 뒤의 답 본문 (마크다운 원문) */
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

    /** 이 길이가 넘거나 여러 줄인 중간 글은 진행 안내가 아니라 답으로 봄 */
    private const val ANSWER_LENGTH = 200
    private const val INTERRUPTED = "[Request interrupted by user"
    private val TOOL_ARG_KEYS = listOf("command", "file_path", "pattern", "description", "query", "url", "prompt")
    private val whitespace = Regex("\\s+")
    private val localOutput = Regex("<local-command-stdout>([\\s\\S]*?)</local-command-stdout>")
    private val ansi = Regex("\u001b\\[[0-9;]*[A-Za-z]")

    /** 사용자 글이나 답 기록이 있는지. CLI 를 켤 때 생기는 부가 기록(모드 등)은 세지 않음 */
    fun hasMessage(lines: List<String>): Boolean = lines.any { line ->
        val obj = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@any false
        isMessage(obj)
    }

    private fun isMessage(obj: JsonObject): Boolean {
        if (obj.flag("isSidechain") || obj.flag("isMeta")) return false
        return when (obj.str("type")) {
            "user", "assistant" -> true
            "system" -> obj.str("subtype") == "local_command"
            else -> false
        }
    }

    fun parseTurn(lines: List<String>): Turn = Reader().apply { lines.forEach(::add) }.turn()

    /** 줄을 차례로 받아 마지막 턴을 읽음. 어디까지 받았든 [turn] 은 그때까지의 줄을 한꺼번에 읽은 결과와 같음 */
    class Reader : TranscriptReader {
        override var hasMessage = false
            private set
        private val tasks = ClaudeBackground()
        override val background: AgyStreamParser.Background get() = tasks.state()
        override var answers = 0
            private set
        override var lastAnswer = ""
            private set
        private var answeredId = ""
        private val log = mutableListOf<String>()
        private val texts = mutableListOf<String>()
        private val usage = linkedMapOf<String, Pair<Int, Int>>()
        private var done = false
        private var isError = false
        private var model = ""
        private var questionId = ""
        private var question: String? = null
        // 로그로 넘긴 글의 원문 (로그 줄 번호 → 글). 질문이 나오면 답에 해당하는 글을 본문으로 되돌림
        private val notes = linkedMapOf<Int, String>()
        // 마지막 도구 뒤의 생각 기록. 질문 앞 설명이 글이 아니라 여기에만 남는 때가 있음
        private val thoughts = mutableListOf<String>()
        // 질문 앞의 설명. 뒤에 도구를 더 써도 본문에 남김
        private val pinned = mutableListOf<String>()
        private var lastToolIsQuestion = false
        private var questionClosed = false

        private fun reset() {
            log.clear(); texts.clear(); usage.clear(); done = false; isError = false; question = null
            notes.clear(); thoughts.clear(); pinned.clear(); lastToolIsQuestion = false; questionClosed = false
        }

        /** 질문 앞에서 한 말을 본문으로 옮김: 로그에 묻힌 답과, 질문에 가장 가까운 설명 */
        private fun pinBeforeQuestion() {
            if (texts.isEmpty()) texts.addAll(thoughts)
            val nearest = if (texts.isEmpty()) notes.keys.lastOrNull() else null
            val raised = notes.filter { (at, note) -> at == nearest || note.length >= ANSWER_LENGTH || '\n' in note }
            pinned.addAll(raised.values)
            pinned.addAll(texts)
            texts.clear()
            val rest = log.filterIndexed { at, _ -> at !in raised }
            log.clear(); log.addAll(rest)
            notes.clear()
        }

        override fun add(line: String) {
            val obj = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return
            if (isMessage(obj)) hasMessage = true
            if (obj.flag("isSidechain")) return
            tasks.add(obj)
            val message = obj["message"] as? JsonObject
            when (obj.str("type")) {
                "user" -> {
                    if (obj.flag("isMeta")) return
                    val content = message?.get("content")
                    val blocks = (content as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    if (blocks.any { it.str("type") == "tool_result" }) {
                        if (blocks.any { it.str("tool_use_id") == questionId }) question = null
                        done = false
                        return
                    }
                    val prompt = (content as? JsonPrimitive)?.contentOrNull
                        ?: blocks.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text") }
                    if (prompt.startsWith(INTERRUPTED)) {
                        done = true
                        questionClosed = lastToolIsQuestion
                    }
                    // 새 질문이면 앞 턴을 버림. `<…>` 로 시작하는 것은 CLI 가 끼워 넣은 알림·명령 출력
                    else if (!prompt.startsWith("<")) {
                        // 앱은 질문창을 닫고 답을 글로 보냄. 그 글은 새 질문이 아니라 같은 턴의 이어짐
                        if (questionClosed) { done = false; questionClosed = false; lastToolIsQuestion = false } else reset()
                    }
                }
                "assistant" -> {
                    message ?: return
                    val blocks = (message["content"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    var hasText = false
                    for (block in blocks) {
                        when (block.str("type")) {
                            "text" -> block.str("text").trim().takeIf { it.isNotEmpty() }?.let { texts.add(it); hasText = true }
                            "thinking" -> block.str("thinking").trim().takeIf { it.isNotEmpty() }?.let { thoughts.add(it) }
                            "tool_use" -> {
                                // 질문 앞의 설명은 읽고 답해야 하므로 로그로 넘기지 않고 본문에 둠
                                lastToolIsQuestion = block.str("name") == "AskUserQuestion"
                                if (lastToolIsQuestion) {
                                    pinBeforeQuestion()
                                } else {
                                    texts.forEach { notes[log.size] = it; log.add("💬 " + oneLine(it)) }
                                    texts.clear()
                                    log.add(toolLine(block))
                                }
                                thoughts.clear()
                                done = false
                                if (lastToolIsQuestion) {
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
                    if (failed || (hasText && (stop == "end_turn" || stop == "stop_sequence" || stop == "max_tokens"))) {
                        done = true
                        tasks.answered()
                        // 글이 여러 줄로 나뉘어 기록된 답은 하나로 셈
                        val id = message.str("id")
                        if (id.isEmpty() || id != answeredId) { answers++; lastAnswer = "" }
                        answeredId = id
                        lastAnswer = listOf(lastAnswer, blocks.filter { it.str("type") == "text" }.joinToString("\n\n") { it.str("text").trim() })
                            .filter { it.isNotEmpty() }.joinToString("\n\n")
                    }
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

        override fun turn() = Turn(
            text = (pinned + texts).joinToString("\n\n"),
            log = log.toList(),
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
