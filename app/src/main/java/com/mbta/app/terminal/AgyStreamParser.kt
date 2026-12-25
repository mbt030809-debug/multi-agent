package com.mbta.app.terminal

import com.mbta.app.model.ChatMessage
import com.mbta.app.model.FROM_LOG_ID_PREFIX
import com.mbta.app.model.MessageRole
import com.mbta.app.model.extractEffortSuffix
import com.mbta.app.model.progressContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.UUID

/**
 * Antigravity CLI(`agy`)의 인터랙티브 TUI 실행 인자 구성과
 * 대화 기록 파일(`~/.gemini/antigravity-cli/brain/<id>/.system_generated/logs/transcript.jsonl`)을
 * 해석하는 순수 파서. TUI 화면 긁기 대신 기록 파일에서 원문 답변·토큰·도구 로그를 읽는다.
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
    private val USER_REQUEST_REGEX = Regex("<USER_REQUEST>\\s*([\\s\\S]*?)\\s*</USER_REQUEST>")
    private val TRUNCATED_BYTES_REGEX = Regex("<truncated\\s+(\\d+)\\s+bytes>")
    private val WIKI_GUIDE_PREFIX = Regex("^\\[위키 안내\\][\\s\\S]*?\\]\\]\\s*로 적는다\\.\\s*")
    private val BG_TASK_SPAWN_TOOLS = setOf("run_command", "schedule", "run_workflow")
    private val BG_TASK_STARTED_REGEX = Regex("(?m)^Tool is running as a background task with task id:\\s*(\\S+)")
    private val BG_TASK_FINISHED_REGEX = Regex("Task id \"([^\"]+)\"\\s+(?:was\\s+)?(?:finished|killed|stopped|cancelled|canceled|terminated|failed|exited)", RegexOption.IGNORE_CASE)
    private val SUBAGENT_STARTED_REGEX = Regex("\"conversationId\"\\s*:\\s*\"([^\"]+)\"")
    private val SENDER_ID_REGEX = Regex("sender=([^\\s,;)\\]]+)")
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

    /** 인터랙티브 TUI(`CliPtyBridge`)용 `agy` 실행 인자 목록 */
    fun buildInteractiveArgs(
        binPath: String,
        model: String = "",
        effort: String = "",
        conversationId: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = ""
    ): List<String> {
        val args = mutableListOf(binPath)
        val effModel = normalizeModel(model)
        if (effModel.isNotBlank()) {
            args.addAll(listOf("--model", effModel))
        }
        val normEff = effort.trim().lowercase()
        val lowModel = effModel.lowercase()
        if (normEff in VALID_EFFORTS &&
            extractEffortSuffix(effModel).isBlank() &&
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
                args.addAll(listOf("--mode", "accept-edits", "--dangerously-skip-permissions"))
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

    /** 새로 추가된 `transcript.jsonl` 줄들에 사용자 입력이나 모델 응답 기록이 있는지 */
    fun hasMessage(lines: List<String>): Boolean = lines.any { raw ->
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return@any false
        val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return@any false
        isMessage(obj)
    }

    private fun isMessage(obj: JsonObject): Boolean = when (obj.str("type")) {
        "USER_INPUT", "PLANNER_RESPONSE" -> true
        else -> false
    }

    /** 기록의 `USER_INPUT` 이 보낸 글과 맞는 정도. [TRUNCATED] 는 가운데가 잘려 그 부분을 확인하지 못한 것 */
    enum class PromptMatch { NONE, TRUNCATED, EXACT }

    /**
     * 새로 추가된 기록 줄([lines])에 [prompt] 와 같은 `USER_INPUT` 이 있는지 판정한다.
     * 오케 워커끼리는 공통 지시·메모리·보고 형식이 같고 작업 내용만 다르므로, 일부만 비교하지 않고 글 전체를 비교한다.
     */
    fun matchPrompt(lines: List<String>, prompt: String): PromptMatch {
        val target = normalizePrompt(prompt)
        if (target.isEmpty()) return PromptMatch.NONE
        var best = PromptMatch.NONE
        for (raw in lines) {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) continue
            val obj = runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: continue
            if (obj.str("type") != "USER_INPUT") continue
            val content = obj.str("content").replace("\r\n", "\n")
            val body = USER_REQUEST_REGEX.find(content)?.groupValues?.get(1) ?: content
            if (normalizePrompt(body) == target) return PromptMatch.EXACT
            if (matchesTruncated(body, prompt.replace("\r\n", "\n").trim())) best = PromptMatch.TRUNCATED
        }
        return best
    }

    /**
     * compact `transcript.jsonl` 은 긴 글의 가운데를 `<truncated N bytes>` 줄로 바꾼다.
     * 남은 앞·뒤가 [prompt] 의 처음·끝과 같고, 잘린 바이트까지 더한 길이도 같아야 맞는 것으로 본다.
     */
    private fun matchesTruncated(body: String, prompt: String): Boolean = TRUNCATED_BYTES_REGEX.findAll(body).any { mark ->
        val cut = mark.groupValues[1].toLongOrNull() ?: return@any false
        // 표시 앞뒤의 줄바꿈 하나씩은 agy 가 넣은 것
        val pre = body.substring(0, mark.range.first).removeSuffix("\n")
        val suf = body.substring(mark.range.last + 1).removePrefix("\n")
        if (pre.isBlank() || suf.isBlank() || !prompt.startsWith(pre) || !prompt.endsWith(suf)) return@any false
        val recorded = pre.toByteArray(Charsets.UTF_8).size + cut + suf.toByteArray(Charsets.UTF_8).size
        kotlin.math.abs(recorded - prompt.toByteArray(Charsets.UTF_8).size) <= 2
    }

    fun matchesUserPrompt(lines: List<String>, prompt: String): Boolean = matchPrompt(lines, prompt) != PromptMatch.NONE

    /** 기록에서 서로 구별할 수 없는 글인지 */
    fun isSamePrompt(a: String, b: String): Boolean = normalizePrompt(a) == normalizePrompt(b)

    /**
     * [candidates](대화 ID, 새로 추가된 줄) 중 [prompt] 를 받은 대화를 고른다. 똑같은 글이 먼저이고, 잘린 기록은 그런 것이 없을 때만 쓴다.
     * 맞는 후보가 둘 이상이거나, 잘린 기록이 아직 대화를 못 찾은 다른 세션의 글([othersAwaiting])과도 맞으면
     * 정할 수 없으므로 null (다른 작업의 답을 가져오지 않고 더 기다림)
     */
    fun pickConversation(
        candidates: List<Pair<String, List<String>>>,
        prompt: String,
        othersAwaiting: Collection<String>
    ): String? {
        val matched = candidates.map { it to matchPrompt(it.second, prompt) }
        val exact = matched.filter { it.second == PromptMatch.EXACT }
        if (exact.isNotEmpty()) return exact.singleOrNull()?.first?.first
        val (id, lines) = matched.singleOrNull { it.second == PromptMatch.TRUNCATED }?.first ?: return null
        return id.takeIf { othersAwaiting.none { matchesUserPrompt(lines, it) } }
    }

    private fun normalizePrompt(raw: String): String =
        raw.replace("\r\n", "\n").trim().replace(Regex("[ \t]+"), " ")

    /** 턴을 끝낸 뒤에도 남은 백그라운드 작업 */
    data class Background(val taskIds: List<String>, val awaitingReply: Boolean) {
        val pending: Boolean get() = taskIds.isNotEmpty() || awaitingReply
    }

    /** 끝나면 CLI 를 닫는 세션이 백그라운드 작업 하나를 기다리는 최대 시간 */
    const val BACKGROUND_WAIT_MS = 30 * 60_000L

    const val BACKGROUND_CUT_MESSAGE = "백그라운드 작업이 끝나기 전에 CLI 가 종료됐습니다."

    /** 작업이 남은 채 기다리기를 끝낸 이유. 자동 재시도로 분류되는 말을 쓰지 않음 (긴 작업이 다시 돌지 않게) */
    fun backgroundFailure(timedOut: Boolean, processAlive: Boolean, background: Background): String = when {
        timedOut && background.taskIds.isEmpty() ->
            "백그라운드 작업은 끝났지만 CLI 가 30분 안에 마무리 답을 쓰지 않아 기다리기를 멈췄습니다."
        timedOut -> "백그라운드 작업이 30분 안에 끝나지 않아 기다리기를 멈췄습니다."
        processAlive -> "백그라운드 작업이 남아 있는데 CLI 가 더 진행하지 않아 기다리기를 멈췄습니다."
        else -> BACKGROUND_CUT_MESSAGE
    }

    /**
     * 백그라운드 작업을 기다린 시간을 작업마다 따로 셈. 기다리지 않는 동안(답 작성·사용자 질문)은 세지 않고,
     * 끝난 작업의 시간은 버림. 후속 답을 기다리는 시간도 작업 하나처럼 셈
     */
    class BackgroundWait {
        private val waitedMs = HashMap<String, Long>()
        private var previousAt = 0L
        private var currentAt = 0L

        /** 확인을 한 번 시작할 때마다 부름. 지난 확인에서 [waiting] 을 부르지 않았으면 그 사이는 세지 않음 */
        fun nextCheck(background: Background) {
            previousAt = currentAt
            currentAt = 0L
            waitedMs.keys.retainAll(keysOf(background))
        }

        /** 지금 기다리는 중. 남은 작업 가운데 가장 오래 기다린 시간을 돌려줌 */
        fun waiting(background: Background, now: Long): Long {
            val keys = keysOf(background)
            val added = if (previousAt == 0L) 0L else now - previousAt
            currentAt = now
            waitedMs.keys.retainAll(keys)
            keys.forEach { key -> waitedMs[key] = waitedMs[key]?.plus(added) ?: 0L }
            return keys.maxOfOrNull { waitedMs.getValue(it) } ?: 0L
        }

        private fun keysOf(background: Background): Set<String> = when {
            background.taskIds.isNotEmpty() -> background.taskIds.toSet()
            background.awaitingReply -> setOf(FOLLOW_UP_REPLY)
            else -> emptySet()
        }

        private companion object {
            const val FOLLOW_UP_REPLY = ""
        }
    }

    private const val ALL_STOPPED_NOTICE = "All your subagents and background tasks have been stopped"

    enum class TurnOutcome { WAIT, OK, FAIL }

    /** 끝나면 CLI 를 닫는 턴의 판정. [waitedMs] 는 작업 하나를 기다린 시간 ([BackgroundWait]) */
    fun turnOutcome(done: Boolean, backgroundPending: Boolean, processAlive: Boolean, waitedMs: Long): TurnOutcome = when {
        done && !backgroundPending -> TurnOutcome.OK
        !processAlive -> TurnOutcome.FAIL
        backgroundPending && waitedMs >= BACKGROUND_WAIT_MS -> TurnOutcome.FAIL
        else -> TurnOutcome.WAIT
    }

    /** 이번 턴의 줄([lines])만 보고 남은 백그라운드 작업을 읽음. 데몬 작업은 세지 않음 */
    fun backgroundState(lines: List<String>): Background =
        TranscriptState("", null).apply { lines.forEach { line -> parseLine(line)?.let(::add) } }.background()

    private fun parseLine(raw: String): JsonObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { Json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    }

    /**
     * `agy` 의 `transcript.jsonl` 에서 마지막 턴의 답변·도구 로그·토큰·완료 여부를 읽는다.
     * Claude 의 `ClaudeTranscript.parseTurn` 과 같은 반환 타입을 써서 TUI 실행·복구 경로를 공유한다.
     */
    fun parseTranscriptTurn(lines: List<String>): ClaudeTranscript.Turn = Reader().apply { lines.forEach(::add) }.turn()

    /** 줄을 차례로 받아 마지막 턴과 백그라운드 작업을 읽음. 어디까지 받았든 그때까지의 줄을 한꺼번에 읽은 결과와 같음 */
    class Reader : TranscriptReader {
        override var hasMessage = false
            private set
        private val state = TranscriptState("", null)
        override val background: Background get() = state.background()
        override var answers = 0
            private set
        override var lastAnswer = ""
            private set
        private val log = mutableListOf<String>()
        private val texts = mutableListOf<String>()
        private val usage = LinkedHashMap<Int, Pair<Int, Int>>()
        private var done = false
        private var isError = false
        private var model = ""
        private var seq = 0

        private fun reset() {
            log.clear()
            texts.clear()
            usage.clear()
            done = false
            isError = false
        }

        override fun add(line: String) {
            val obj = parseLine(line) ?: return
            if (isMessage(obj)) hasMessage = true
            when (obj.str("type")) {
                "USER_INPUT" -> reset()
                // 작업이 남은 채 전부 중지된 턴은 완료가 아님
                "SYSTEM_MESSAGE" -> if (obj.str("content").contains(ALL_STOPPED_NOTICE) &&
                    state.background().taskIds.isNotEmpty()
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
                        answers++
                        lastAnswer = err.ifEmpty { content }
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
                        if (status.equals("DONE", ignoreCase = true)) {
                            done = true
                            answers++
                            lastAnswer = content
                        }
                    }
                }
                "GENERIC" -> done = false
            }
            // 위의 중지 판정은 이 줄 앞까지의 작업을 봐야 하므로 맨 뒤에 넣음
            state.add(obj)
        }

        override fun turn() = ClaudeTranscript.Turn(
            text = texts.joinToString("\n\n"),
            log = log.toList(),
            done = done,
            isError = isError,
            model = model,
            inputTokens = usage.values.sumOf { it.first },
            outputTokens = usage.values.sumOf { it.second }
        )
    }

    /**
     * `agy` 의 `transcript.jsonl` 전체에서 채팅 말풍선 목록을 복원한다.
     * 백그라운드 작업 완료(`SYSTEM_MESSAGE`)로 AI 가 스스로 깨어나 진행 중인 도구 로그나
     * 후속 완료 답을 쓴 경우에도 채팅에 자동으로 표시되도록 한다.
     */
    fun hasRunningBackgroundTasks(lines: Sequence<String>): Boolean =
        com.mbta.app.model.isBackgroundProgressMessage(parseTranscriptMessages(lines, "").lastOrNull())

    fun parseTranscriptMessages(lines: List<String>, agentName: String): List<ChatMessage> =
        parseTranscriptMessages(lines.asSequence(), agentName)

    fun parseTranscriptMessages(lines: Sequence<String>, agentName: String): List<ChatMessage> =
        mutableListOf<ChatMessage>().also { messages ->
            val state = TranscriptState(agentName, messages)
            lines.forEach { line -> parseLine(line)?.let(state::add) }
            state.addActive()
        }

    /** 기록 전체의 말풍선과 백그라운드 작업. 말풍선이 필요 없으면 [messages] 는 null */
    private class TranscriptState(private val agentName: String, private val messages: MutableList<ChatMessage>?) {
        private val pendingLog = mutableListOf<String>()
        private val runningBgTasks = LinkedHashMap<String, String>()
        // 병렬 도구 호출 시 각 GENERIC 결과가 어떤 도구 호출(도구명·요약·데몬 여부)에 대응하는지 FIFO 로 1:1 매칭
        private val pendingToolCalls = ArrayDeque<Triple<String, String, Boolean>>()
        private var awaitingBgWakeupReply = false
        private var skipOrchTurn = false

        fun add(obj: JsonObject) {
            when (obj.str("type")) {
                "USER_INPUT" -> {
                    pendingLog.clear()
                    pendingToolCalls.clear()
                    awaitingBgWakeupReply = false
                    val userText = extractUserDisplayText(obj.str("content"))
                    // 오케 v2 내부 플래너 턴은 JSON 원문이므로 일반 채팅 로그 복원에서 제외
                    if (userText.startsWith("너는 폴더 메인(오케 v2 플래너)이다.")) {
                        skipOrchTurn = true
                        return
                    }
                    skipOrchTurn = false
                    // 앱 내부 위키 자동 조회 결과는 사용자 말풍선으로 노출하지 않음
                    if (userText.isNotBlank() && !userText.startsWith("[위키 조회 결과")) {
                        messages?.add(
                            ChatMessage(
                                id = "${FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                                role = MessageRole.USER,
                                content = userText
                            )
                        )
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
                    if (skipOrchTurn) return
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
                    if (skipOrchTurn) return
                    val calls = (obj["tool_calls"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
                    val content = obj.str("content").trim()
                    val status = obj.str("status")
                    val err = obj.str("error").trim()
                    if (status.equals("ERROR", ignoreCase = true) || err.isNotEmpty()) {
                        pendingLog.clear()
                        awaitingBgWakeupReply = false
                        val errText = err.ifBlank { content }
                        if (errText.isNotBlank()) {
                            messages?.add(
                                ChatMessage(
                                    id = "${FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                                    role = MessageRole.ASSISTANT,
                                    content = errText,
                                    agentName = agentName,
                                    isError = true
                                )
                            )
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
                        messages?.add(
                            ChatMessage(
                                id = "${FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                                role = MessageRole.ASSISTANT,
                                content = content,
                                agentName = agentName
                            )
                        )
                    }
                }
            }
        }

        fun background() = Background(runningBgTasks.keys.toList(), awaitingBgWakeupReply)

        /** 파일 끝 시점에 진행 중인 도구 로그·실행 중인 백그라운드 태스크·종료 알림 후 응답 대기 중이면 채팅에 표시 */
        fun addActive() {
            val activeLines = buildList {
                runningBgTasks.values.forEach { add("🔄 백그라운드 실행 중: $it") }
                addAll(pendingLog)
                if (isEmpty() && awaitingBgWakeupReply) {
                    add("🔄 백그라운드 결과 확인 중...")
                }
            }
            if (activeLines.isNotEmpty()) {
                messages?.add(
                    ChatMessage(
                        id = "${FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                        role = MessageRole.ASSISTANT,
                        content = progressContent(activeLines),
                        agentName = agentName
                    )
                )
            }
        }
    }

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
