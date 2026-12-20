package com.mbta.app.terminal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Antigravity CLI(`agy --output-format stream-json`)의 구조화된 NDJSON 출력과
 * 대화 기록 파일(`~/.gemini/antigravity-cli/brain/<id>/.system_generated/logs/transcript.jsonl`)을
 * 해석하는 순수 파서. VT100 화면을 긁지 않으므로 스크롤백 밀림·배너 오염·조기 종료가 생기지 않는다.
 */
internal object AgyStreamParser {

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
    private val VALID_EFFORTS = setOf("none", "low", "medium", "high", "xhigh", "max")
    private val whitespace = Regex("\\s+")
    private val DISPLAY_MODEL_REGEX = Regex(
        "^(gemini(?:\\s+4)?|claude)\\s+(.+?)\\s*\\((low|medium|high|xhigh|max)\\)$",
        RegexOption.IGNORE_CASE
    )

    /**
     * 예전 프리셋·표시명(`Gemini 4 Neon (Medium)`, `Gemini Helium (High)` 등)을
     * `agy --model` 이 인식하는 실제 모델 ID로 정규화한다. 알 수 없는 이름은 그대로 둔다.
     */
    fun normalizeModel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || (!trimmed.contains(' ') && !trimmed.contains('('))) return trimmed
        val compact = trimmed.replace(whitespace, " ")
        when (compact.lowercase()) {
            "orchestrator (neon)" -> return "gemini-pro-orchestrator-neon"
            "orchestrator (carbon)" -> return "gemini-pro-orchestrator"
        }
        val m = DISPLAY_MODEL_REGEX.matchEntire(compact) ?: return trimmed
        val family = m.groupValues[1].lowercase().replace(whitespace, " ")
        val name = m.groupValues[2].lowercase().replace(whitespace, " ")
        val effort = m.groupValues[3].lowercase()
        return when {
            family.startsWith("gemini") -> when (name) {
                "neon", "carbon", "hydrogen" -> "gemini-4-$name-$effort"
                "helium" -> "gemini-helium-$effort"
                else -> trimmed
            }
            family == "claude" -> when (name) {
                "opus 5.5" -> "claude-opus-5-5-$effort"
                "sonnet 5.5" -> "claude-sonnet-5-5-$effort"
                else -> trimmed
            }
            else -> trimmed
        }
    }

    /**
     * `agy --conversation` 으로 이어갈 대화 ID를 결정한다.
     * Claude→Antigravity 전환 등으로 다른 CLI의 세션 ID가 남아 있으면(`hasBrainDir == false`)
     * 무시하고 저장된 agy 대화 또는 새 대화("")로 폴백해 `conversation not found` 오류를 막는다.
     */
    fun resolveResumeId(
        newConversation: Boolean,
        explicitCliSessionId: String,
        savedAgy: Pair<String, String>?,
        workDirPath: String,
        hasBrainDir: (String) -> Boolean
    ): String {
        if (newConversation) return ""
        val explicit = explicitCliSessionId.trim()
        if (explicit.isNotBlank() && hasBrainDir(explicit)) return explicit
        if (savedAgy != null && savedAgy.second == workDirPath && hasBrainDir(savedAgy.first)) {
            return savedAgy.first
        }
        return ""
    }

    /** `agy --output-format stream-json` 실행 인자 목록 (프롬프트는 stdin 으로 전달) */
    fun buildArgs(
        binPath: String,
        model: String = "",
        effort: String = "",
        conversationId: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = ""
    ): List<String> {
        val args = mutableListOf(binPath, "--output-format", "stream-json")
        val effModel = normalizeModel(model)
        if (effModel.isNotBlank()) {
            args.addAll(listOf("--model", effModel))
        }
        val normEff = effort.trim().lowercase()
        val lowModel = effModel.lowercase()
        if (normEff in VALID_EFFORTS &&
            !lowModel.endsWith("-$normEff") &&
            !lowModel.contains("($normEff)")
        ) {
            args.addAll(listOf("--effort", normEff))
        }
        val conv = conversationId.trim()
        if (conv.isNotBlank()) {
            args.addAll(listOf("--conversation", conv))
        }
        when {
            skipPermissions || permissionMode == "bypassPermissions" -> {
                args.add("--dangerously-skip-permissions")
            }
            permissionMode == "plan" -> {
                args.addAll(listOf("--mode", "plan"))
            }
            permissionMode == "auto" || permissionMode == "acceptEdits" || permissionMode == "accept-edits" -> {
                // 안드로이드(Termux)에서는 --mode auto 샌드박스가 불가하므로 --mode accept-edits (+ 사용자 PreToolUse 가드)로 동작
                args.addAll(listOf("--mode", "accept-edits"))
            }
        }
        return args
    }

    /** 한 번의 `agy --output-format stream-json` 실행 동안 줄 단위로 상태를 누적한다. */
    class Session {
        var conversationId: String = ""
            private set
        var servedModel: String = ""
            private set
        var done: Boolean = false
            private set
        var status: String = ""
            private set
        var errorText: String = ""
            private set
        var finalResponse: String = ""
            private set

        private val logItems = mutableListOf<String>()
        private val seenToolSteps = HashSet<Int>()
        private val stepTexts = LinkedHashMap<Int, StringBuilder>()
        private val stepUsage = LinkedHashMap<Int, Pair<Int, Int>>()
        private var resultInputTokens: Int = 0
        private var resultOutputTokens: Int = 0
        private var activeTextStep: Int? = null
        private var anonStepSeq: Int = -1

        /** stdout 한 줄을 반영한다. JSON 이 아닌 경고 줄은 무시한다. */
        fun feed(line: String) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("{")) return
            val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return
            when (obj.str("event")) {
                "init" -> {
                    obj.str("conversation_id").takeIf { it.isNotBlank() }?.let { conversationId = it }
                    (obj["init"] as? JsonObject)?.str("model")?.takeIf { it.isNotBlank() }?.let { servedModel = it }
                }
                "step_update" -> {
                    val su = obj["step_update"] as? JsonObject ?: return
                    su.str("conversation_id").takeIf { it.isNotBlank() }?.let { conversationId = it }
                    val stepIdx = su.int("step_index", default = -1)
                    when (su.str("step_type")) {
                        "agent_response" -> {
                            val delta = su.str("text_delta")
                            if (delta.isNotEmpty()) {
                                val key = if (stepIdx >= 0) stepIdx else (activeTextStep ?: (--anonStepSeq))
                                activeTextStep = key
                                stepTexts.getOrPut(key) { StringBuilder() }.append(delta)
                            }
                            (su["usage"] as? JsonObject)?.let { u ->
                                val key = if (stepIdx >= 0) stepIdx else (--anonStepSeq)
                                stepUsage[key] = (u.int("input_tokens") + u.int("cache_read_tokens")) to u.int("output_tokens")
                            }
                        }
                        "tool" -> {
                            if (stepIdx < 0 || seenToolSteps.add(stepIdx)) {
                                flushTextsToLog()
                                val toolInfo = su["tool_info"] as? JsonObject
                                val name = su.str("tool_name").ifBlank { toolInfo?.str("name").orEmpty() }
                                val params = toolInfo?.get("parameters") as? JsonObject
                                if (name.isNotBlank()) {
                                    logItems.add(formatToolLine(name, params))
                                }
                            }
                        }
                    }
                }
                "result" -> {
                    val res = obj["result"] as? JsonObject ?: return
                    res.str("conversation_id").takeIf { it.isNotBlank() }?.let { conversationId = it }
                    status = res.str("status")
                    finalResponse = res.str("response")
                    errorText = res.str("error")
                    (res["usage"] as? JsonObject)?.let { u ->
                        resultInputTokens = u.int("input_tokens") + u.int("cache_read_tokens")
                        resultOutputTokens = u.int("output_tokens")
                    }
                    done = true
                }
            }
        }

        private fun flushTextsToLog() {
            if (stepTexts.isEmpty()) return
            val pending = stepTexts.values.joinToString("") { it.toString() }.trim()
            stepTexts.clear()
            activeTextStep = null
            if (pending.isNotBlank()) {
                logItems.add("💬 " + oneLine(pending).take(200))
            }
        }

        fun currentText(): String =
            finalResponse.trim().ifBlank { stepTexts.values.joinToString("") { it.toString() }.trim() }

        fun log(): List<String> = logItems.toList()

        fun inputTokens(): Int =
            if (stepUsage.isNotEmpty()) stepUsage.values.sumOf { it.first } else resultInputTokens

        fun outputTokens(): Int =
            if (stepUsage.isNotEmpty()) stepUsage.values.sumOf { it.second } else resultOutputTokens

        fun isError(): Boolean =
            done && (errorText.isNotBlank() || (status.isNotBlank() && !status.equals("SUCCESS", ignoreCase = true)))

        /** 실행 중 UI 에 보여줄 실시간 진행 줄 */
        fun liveProgress(): List<String> {
            val streamed = stepTexts.values.joinToString("") { it.toString() }.trim()
            val tail = if (streamed.isBlank()) emptyList()
            else streamed.lines().filter { it.isNotBlank() }.takeLast(4).map { "💬 ${it.trim()}" }
            return logItems.toList() + tail
        }

        fun buildResult(
            toolLog: Boolean,
            reportedCliId: String,
            exitCode: Int,
            stderr: String,
            cancelled: Boolean
        ): DirectCliClient.CliResult {
            if (cancelled) {
                return DirectCliClient.CliResult(error = com.mbta.app.model.InterruptedMessages.CANCELLED)
            }
            val inTok = inputTokens()
            val outTok = outputTokens()
            if (done) {
                if (isError()) {
                    val msg = errorText.trim()
                        .ifBlank { stderr.trim().takeLast(600) }
                        .ifBlank { "Antigravity CLI 오류 ($status)" }
                    return DirectCliClient.CliResult(
                        error = msg,
                        inputTokens = inTok,
                        outputTokens = outTok,
                        servedModel = servedModel,
                        cliSessionId = reportedCliId
                    )
                }
                val text = currentText()
                if (text.isBlank()) {
                    val msg = stderr.trim().takeLast(600).ifBlank { "Antigravity CLI 가 빈 응답을 반환했습니다." }
                    return DirectCliClient.CliResult(
                        error = msg,
                        inputTokens = inTok,
                        outputTokens = outTok,
                        servedModel = servedModel,
                        cliSessionId = reportedCliId
                    )
                }
                val body = if (toolLog && logItems.isNotEmpty()) {
                    "$text\n\n⏳ 작업 진행 로그:\n${logItems.joinToString("\n")}"
                } else {
                    text
                }
                return DirectCliClient.CliResult(
                    text = body,
                    inputTokens = inTok,
                    outputTokens = outTok,
                    servedModel = servedModel,
                    cliSessionId = reportedCliId
                )
            }
            // result 이벤트 없이 프로세스가 종료됨 (signal 9 등 비정상 종료)
            val exitStatus = if (exitCode > 128) -(exitCode - 128) else exitCode
            val partial = currentText().ifBlank { stderr.trim().takeLast(600) }
            return DirectCliClient.CliResult(
                error = CliPtyBridge.diedNotice(exitStatus, partial, logItems),
                inputTokens = inTok,
                outputTokens = outTok,
                servedModel = servedModel,
                cliSessionId = reportedCliId
            )
        }
    }

    /**
     * 앱이 다시 시작된 뒤 `agy` 의 `transcript.jsonl` 에서 마지막 턴이 끝났는지 읽는다.
     * Claude 의 `ClaudeTranscript.parseTurn` 과 같은 반환 타입을 써서 복구 경로를 공유한다.
     */
    fun parseTranscriptTurn(lines: List<String>): ClaudeTranscript.Turn {
        val log = mutableListOf<String>()
        val texts = mutableListOf<String>()
        val usage = LinkedHashMap<Int, Pair<Int, Int>>()
        var done = false
        var model = ""
        var seq = 0

        fun reset() {
            log.clear()
            texts.clear()
            usage.clear()
            done = false
        }

        for (raw in lines) {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) continue
            val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: continue
            when (obj.str("type")) {
                "USER_INPUT" -> reset()
                "PLANNER_RESPONSE" -> {
                    obj.str("model").takeIf { it.isNotBlank() }?.let { model = it }
                    val stepIdx = obj.int("step_index", default = ++seq)
                    val inTok = obj.int("input_tokens") + obj.int("cache_read_tokens")
                    val outTok = obj.int("output_tokens")
                    if (inTok > 0 || outTok > 0) usage[stepIdx] = inTok to outTok
                    val calls = (obj["tool_calls"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    val content = obj.str("content").trim()
                    if (calls.isNotEmpty()) {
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
                        if (obj.str("status").equals("DONE", ignoreCase = true)) done = true
                    }
                }
                "GENERIC" -> done = false
            }
        }
        return ClaudeTranscript.Turn(
            text = texts.joinToString("\n\n"),
            log = log,
            done = done,
            isError = false,
            model = model,
            inputTokens = usage.values.sumOf { it.first },
            outputTokens = usage.values.sumOf { it.second }
        )
    }

    private fun formatToolLine(name: String, params: JsonObject?): String {
        val rawArg = TOOL_ARG_KEYS.firstNotNullOfOrNull { key ->
            params?.str(key)?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
        }
        return if (rawArg == null) name else "$name(${oneLine(rawArg).take(160)})"
    }

    private fun oneLine(text: String): String = text.replace(whitespace, " ").trim()

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.int(key: String, default: Int = 0): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: default
}
