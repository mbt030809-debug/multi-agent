package com.mbta.app.terminal

import com.mbta.app.terminal.AgyStreamParser.Background
import com.mbta.app.terminal.ClaudeTranscript.Turn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * 이어 읽기([TranscriptTail])의 비교 기준. 턴 전체를 처음부터 해석하던 예전 코드(f264358)를 그대로 옮긴 것.
 * 앱의 해석 규칙을 일부러 바꿀 때만 함께 고친다. 앱 코드를 부르게 바꾸면 비교가 뜻을 잃는다.
 */
internal object FullParse {

    /** 예전 `CliPtyBridge.linesAfter` */
    fun linesAfter(file: File?, offset: Long): List<String> {
        if (file == null || file.length() <= offset) return emptyList()
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val bytes = ByteArray((raf.length() - offset).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8).substringBeforeLast('\n', "").split('\n')
            }
        }.getOrDefault(emptyList())
    }

    object Claude {
        /** 이 길이가 넘거나 여러 줄인 중간 글은 진행 안내가 아니라 답으로 봄 */
        private const val ANSWER_LENGTH = 200
        private const val INTERRUPTED = "[Request interrupted by user"
        private val TOOL_ARG_KEYS = listOf("command", "file_path", "pattern", "description", "query", "url", "prompt")
        private val whitespace = Regex("\\s+")
        private val localOutput = Regex("<local-command-stdout>([\\s\\S]*?)</local-command-stdout>")
        private val ansi = Regex("\u001b\\[[0-9;]*[A-Za-z]")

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
            // 로그로 넘긴 글의 원문 (로그 줄 번호 → 글). 질문이 나오면 답에 해당하는 글을 본문으로 되돌림
            val notes = linkedMapOf<Int, String>()
            // 마지막 도구 뒤의 생각 기록. 질문 앞 설명이 글이 아니라 여기에만 남는 때가 있음
            val thoughts = mutableListOf<String>()
            // 질문 앞의 설명. 뒤에 도구를 더 써도 본문에 남김
            val pinned = mutableListOf<String>()
            var lastToolIsQuestion = false
            var questionClosed = false

            fun reset() {
                log.clear(); texts.clear(); usage.clear(); done = false; isError = false; question = null
                notes.clear(); thoughts.clear(); pinned.clear(); lastToolIsQuestion = false; questionClosed = false
            }

            /** 질문 앞에서 한 말을 본문으로 옮김: 로그에 묻힌 답과, 질문에 가장 가까운 설명 */
            fun pinBeforeQuestion() {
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
                        message ?: continue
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
                text = (pinned + texts).joinToString("\n\n"),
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

    object Agy {
        private val TOOL_ARG_KEYS = listOf(
            "toolSummary",
            "CommandLine",
            "command",
            "Path",
            "AbsolutePath",
            "file_path",
            "Query",
            "query",
            "Pattern",
            "pattern",
            "Url",
            "url",
            "Description",
            "description",
            "Prompt",
            "prompt"
        )
        private val whitespace = Regex("\\s+")
        private val BG_TASK_SPAWN_TOOLS = setOf("run_command", "schedule", "run_workflow")
        private val BG_TASK_STARTED_REGEX = Regex("(?m)^Tool is running as a background task with task id:\\s*(\\S+)")
        private val BG_TASK_FINISHED_REGEX = Regex("Task id \"([^\"]+)\"\\s+(?:was\\s+)?(?:finished|killed|stopped|cancelled|canceled|terminated|failed|exited)", RegexOption.IGNORE_CASE)
        private val SUBAGENT_STARTED_REGEX = Regex("\"conversationId\"\\s*:\\s*\"([^\"]+)\"")
        private val SENDER_ID_REGEX = Regex("sender=([^\\s,;)\\]]+)")
        private const val BACKGROUND_CUT_MESSAGE = "백그라운드 작업이 끝나기 전에 CLI 가 종료됐습니다."
        private const val ALL_STOPPED_NOTICE = "All your subagents and background tasks have been stopped"

        fun hasMessage(lines: List<String>): Boolean = lines.any { raw ->
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return@any false
            val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return@any false
            when (obj.str("type")) {
                "USER_INPUT", "PLANNER_RESPONSE" -> true
                else -> false
            }
        }

        fun backgroundState(lines: List<String>): Background {
            var state = Background(emptyList(), false)
            parseTranscript(lines.asSequence(), "") { state = it }
            return state
        }

        fun parseTranscriptTurn(lines: List<String>): Turn {
            val log = mutableListOf<String>()
            val texts = mutableListOf<String>()
            val usage = LinkedHashMap<Int, Pair<Int, Int>>()
            var done = false
            var isError = false
            var model = ""
            var seq = 0

            fun reset() {
                log.clear()
                texts.clear()
                usage.clear()
                done = false
                isError = false
            }

            for ((index, raw) in lines.withIndex()) {
                val trimmed = raw.trim()
                if (!trimmed.startsWith("{")) continue
                val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: continue
                when (obj.str("type")) {
                    "USER_INPUT" -> reset()
                    // 작업이 남은 채 전부 중지된 턴은 완료가 아님
                    "SYSTEM_MESSAGE" -> if (obj.str("content").contains(ALL_STOPPED_NOTICE) &&
                        backgroundState(lines.subList(0, index)).taskIds.isNotEmpty()
                    ) {
                        texts.add(BACKGROUND_CUT_MESSAGE)
                        isError = true
                        done = true
                    }
                    "PLANNER_RESPONSE" -> {
                        obj.str("model").takeIf { it.isNotBlank() }?.let { model = it }
                        val stepIdx = obj.int("step_index", default = ++seq)
                        val inTok = obj.int("input_tokens") + obj.int("cache_read_tokens")
                        val outTok = obj.int("output_tokens")
                        if (inTok > 0 || outTok > 0) usage[stepIdx] = inTok to outTok
                        val calls = (obj["tool_calls"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                        val content = obj.str("content").trim()
                        val status = obj.str("status")
                        val err = obj.str("error").trim()
                        if (status.equals("ERROR", ignoreCase = true) || err.isNotEmpty()) {
                            isError = true
                            if (err.isNotEmpty()) texts.add(err)
                            else if (content.isNotEmpty()) texts.add(content)
                            done = true
                        } else if (calls.isNotEmpty()) {
                            if (content.isNotEmpty()) log.add("💬 " + oneLine(content).take(200))
                            for (call in calls) {
                                val name = call.str("name")
                                if (name.isNotBlank()) {
                                    log.add(formatToolLine(name, call["args"] as? JsonObject))
                                }
                            }
                            done = false
                        } else if (content.isNotEmpty()) {
                            texts.add(content)
                            if (status.equals("DONE", ignoreCase = true)) done = true
                        }
                    }
                    "GENERIC" -> done = false
                }
            }
            return Turn(
                text = texts.joinToString("\n\n"),
                log = log,
                done = done,
                isError = isError,
                model = model,
                inputTokens = usage.values.sumOf { it.first },
                outputTokens = usage.values.sumOf { it.second }
            )
        }

        private fun parseTranscript(lines: Sequence<String>, agentName: String, onBackground: (Background) -> Unit) {
            val pendingLog = mutableListOf<String>()
            val runningBgTasks = LinkedHashMap<String, String>()
            // 병렬 도구 호출 시 각 GENERIC 결과가 어떤 도구 호출(도구명·요약·데몬 여부)에 대응하는지 FIFO 로 1:1 매칭
            val pendingToolCalls = ArrayDeque<Triple<String, String, Boolean>>()
            var awaitingBgWakeupReply = false
            var skipOrchTurn = false

            for (raw in lines) {
                val trimmed = raw.trim()
                if (!trimmed.startsWith("{")) continue
                val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: continue
                when (obj.str("type")) {
                    "USER_INPUT" -> {
                        pendingLog.clear()
                        pendingToolCalls.clear()
                        awaitingBgWakeupReply = false
                        val userText = extractUserDisplayText(obj.str("content"))
                        // 오케 v2 내부 플래너 턴은 JSON 원문이므로 일반 채팅 로그 복원에서 제외
                        if (userText.startsWith("너는 폴더 메인(오케 v2 플래너)이다.")) {
                            skipOrchTurn = true
                            continue
                        }
                        skipOrchTurn = false
                        // 앱 내부 위키 자동 조회 결과는 사용자 말풍선으로 노출하지 않음
                        if (userText.isNotBlank() && !userText.startsWith("[위키 조회 결과")) {
                            Unit
                        }
                    }
                    "SYSTEM_MESSAGE" -> {
                        // 백그라운드 태스크·서브에이전트 완료로 깨어난 후속 턴: 사용자 말풍선은 추가하지 않고 진행 로그만 새로 시작
                        pendingLog.clear()
                        val sysContent = obj.str("content")
                        if (sysContent.contains(ALL_STOPPED_NOTICE)) {
                            runningBgTasks.clear()
                            awaitingBgWakeupReply = false
                        } else {
                            var matchedBgEvent = false
                            BG_TASK_FINISHED_REGEX.findAll(sysContent).forEach { m ->
                                runningBgTasks.remove(cleanTaskId(m.groupValues[1]))
                                matchedBgEvent = true
                            }
                            SENDER_ID_REGEX.find(sysContent)?.groupValues?.getOrNull(1)?.let { rawSender ->
                                val sender = cleanTaskId(rawSender)
                                if (!sender.equals("system", ignoreCase = true)) {
                                    runningBgTasks.remove(sender)
                                    matchedBgEvent = true
                                }
                            }
                            // 백그라운드 완료 알림 직후 AI가 후속 답을 쓰기 전 공백 동안 조기 완료 오판을 막음
                            if (matchedBgEvent) awaitingBgWakeupReply = true
                        }
                    }
                    "GENERIC" -> {
                        if (skipOrchTurn) continue
                        val genContent = obj.str("content")
                        val (callName, callSummary, callWasDaemon) = pendingToolCalls.removeFirstOrNull() ?: Triple("", "", false)
                        val canSpawnBg = callName.isEmpty() || callName in BG_TASK_SPAWN_TOOLS
                        if (!callWasDaemon && canSpawnBg && !genContent.contains("Command exited with code")) {
                            BG_TASK_STARTED_REGEX.find(genContent)?.groupValues?.getOrNull(1)?.let { rawTid ->
                                val tid = cleanTaskId(rawTid)
                                if (tid.isNotBlank()) {
                                    runningBgTasks[tid] = callSummary.ifBlank { tid.substringAfterLast('/') }
                                }
                            }
                        }
                        if ((callName.isEmpty() || callName == "invoke_subagent") &&
                            genContent.contains("Created the following subagent")
                        ) {
                            SUBAGENT_STARTED_REGEX.find(genContent)?.groupValues?.getOrNull(1)?.let { rawCid ->
                                val cid = cleanTaskId(rawCid)
                                if (cid.isNotBlank()) {
                                    runningBgTasks[cid] = callSummary.ifBlank { "서브에이전트" }
                                }
                            }
                        }
                        if (callName.isEmpty() || callName == "manage_task" || canSpawnBg) {
                            BG_TASK_FINISHED_REGEX.findAll(genContent).forEach { m ->
                                runningBgTasks.remove(cleanTaskId(m.groupValues[1]))
                            }
                        }
                    }
                    "PLANNER_RESPONSE" -> {
                        if (skipOrchTurn) continue
                        val calls = (obj["tool_calls"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                        val content = obj.str("content").trim()
                        val status = obj.str("status")
                        val err = obj.str("error").trim()
                        if (status.equals("ERROR", ignoreCase = true) || err.isNotEmpty()) {
                            pendingLog.clear()
                            awaitingBgWakeupReply = false
                            val errText = err.ifBlank { content }
                            if (errText.isNotBlank()) {
                                Unit
                            }
                        } else if (calls.isNotEmpty()) {
                            awaitingBgWakeupReply = false
                            if (content.isNotEmpty()) pendingLog.add("💬 " + oneLine(content).take(200))
                            for (call in calls) {
                                val name = call.str("name")
                                val args = call["args"] as? JsonObject
                                if (name.isNotBlank()) {
                                    val line = formatToolLine(name, args)
                                    pendingLog.add(line)
                                    val isDaemon = args?.bool("IsDaemon") == true
                                    pendingToolCalls.addLast(Triple(name, line, isDaemon))
                                    // 사용자가/AI가 직접 종료한 백그라운드 태스크·서브에이전트는 실행 목록에서 제거
                                    if (name == "manage_task" && args?.str("Action").equals("kill", ignoreCase = true)) {
                                        args?.str("TaskId")?.let { runningBgTasks.remove(cleanTaskId(it)) }
                                    } else if (name == "manage_subagents") {
                                        when (args?.str("Action")?.lowercase()) {
                                            "kill_all" -> runningBgTasks.clear()
                                            "kill" -> (args["ConversationIds"] as? JsonArray)
                                                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                                                ?.forEach { runningBgTasks.remove(cleanTaskId(it)) }
                                        }
                                    }
                                }
                            }
                        } else if (content.isNotEmpty()) {
                            pendingLog.clear()
                            awaitingBgWakeupReply = false
                            Unit
                        }
                    }
                }
            }
            onBackground(Background(runningBgTasks.keys.toList(), awaitingBgWakeupReply))
        }

        private val USER_REQUEST_REGEX = Regex("<USER_REQUEST>\\s*([\\s\\S]*?)\\s*</USER_REQUEST>")
        private val WIKI_GUIDE_PREFIX = Regex("^\\[위키 안내\\][\\s\\S]*?\\]\\]\\s*로 적는다\\.\\s*")
        private fun extractUserDisplayText(raw: String): String {
            val inner = USER_REQUEST_REGEX.find(raw)?.groupValues?.getOrNull(1) ?: raw
            return WIKI_GUIDE_PREFIX.replace(inner.trim(), "").trim()
        }

        private fun formatToolLine(name: String, params: JsonObject?): String {
            val rawArg = TOOL_ARG_KEYS.firstNotNullOfOrNull { key ->
                params?.str(key)?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
            }
            return if (rawArg == null) name else "$name(${oneLine(rawArg).take(160)})"
        }

        private fun oneLine(text: String): String = text.replace(whitespace, " ").trim()

        private fun cleanTaskId(raw: String): String =
            raw.trim().trimEnd('.', ',', ';', ')', ']', '"', '\'')

        private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.contentOrNull.equals("true", ignoreCase = true)
        private fun JsonObject.int(key: String, default: Int = 0): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: default
    }
}
