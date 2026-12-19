package com.mbta.app.terminal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 브릿지 서버(127.0.0.1:8765) 없이 MbtA 내장 리눅스 환경에서
 * claude · opencode · agy · bash CLI 를 직접 실행하고 스트리밍 출력을 파싱한다.
 */
object DirectCliClient {

    data class CliResult(
        val text: String = "",
        val error: String? = null,
        val inputTokens: Int = 0,
        val outputTokens: Int = 0,
        val servedModel: String = "",
        val cliSessionId: String = ""
    )

    private const val ARG_PROMPT_LIMIT = 60_000
    internal val NO_SHIP_TOOLS = listOf(
        "Bash(git commit:*)",
        "Bash(git push:*)",
        "Bash(git tag:*)",
        // `git -C 폴더 commit`, `git -c 설정=값 push` 처럼 옵션을 앞에 끼운 형태
        "Bash(git * commit)",
        "Bash(git * commit *)",
        "Bash(git * push)",
        "Bash(git * push *)",
        "Bash(git * tag *)",
        "Bash(gh workflow:*)",
        "Bash(gh release:*)",
        "Bash(gradle:*)",
        "Bash(./gradlew:*)",
        "Bash(gradlew:*)"
    )

    @Volatile
    private var appContext: Context? = null

    private val activeProcs = ConcurrentHashMap<String, Process>()
    private val progressMap = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()

    fun init(context: Context) {
        appContext = context.applicationContext
        CliPtyBridge.init(context)
    }

    internal fun contextOrNull(): Context? = appContext

    /** 내장 리눅스(bootstrap)가 설치되어 직접 CLI 실행이 가능한지 */
    fun isReady(): Boolean {
        val ctx = appContext ?: return false
        return TerminalBootstrap.isInstalled(ctx)
    }

    /** 실행 가능한 CLI 바이너리 탐색 ($PREFIX/bin 및 사용자 npm/local bin 경로 포함) */
    fun findBinary(name: String): File? {
        val ctx = appContext ?: return null
        val prefix = TerminalBootstrap.prefixDir(ctx)
        val home = TerminalBootstrap.homeDir(ctx)
        val candidates = listOf(
            File(home, ".local/bin/$name"),
            File(prefix, "bin/$name"),
            File(home, ".opencode/bin/$name"),
            File(home, ".antigravity/bin/$name"),
            File(home, ".npm-global/bin/$name"),
            File(home, "bin/$name")
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    fun isCliInstalled(kind: String): Boolean = when (kind.lowercase()) {
        "claude" -> findBinary("claude") != null
        "opencode" -> findBinary("opencode") != null
        "agy" -> findBinary("agy") != null
        else -> false
    }

    /** 내장 터미널에서 원클릭으로 실행할 최신 CLI 설치 명령 */
    fun installCommandFor(kind: String): String = when (kind.lowercase()) {
        "claude" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && pkg install -y curl git nodejs-lts glibc-repo && pkg install -y glibc-runner gcc-glibc && (rm -f ~/.claude/settings.json.bak 2>/dev/null || true) && npm install -g @anthropic-ai/claude-code@latest && curl -fsSL https://raw.githubusercontent.com/bd-loser/claude-code-termux/main/install.sh | bash && ~/.local/bin/claude --version && echo '=== Claude Code 최신 버전 설치 완료! claude 를 입력해 로그인하세요 ==='\n"
        "opencode" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && pkg install -y curl git && curl -fsSL https://raw.githubusercontent.com/bd-loser/opencode-bionic/main/repo-setup.sh | bash && opencode --version && echo '=== OpenCode 최신 버전 설치 완료! opencode 를 입력해 설정하세요 ==='\n"
        "agy" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && pkg install -y curl git glibc-repo && pkg install -y glibc && (npm uninstall -g agy 2>/dev/null || true) && curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash && agy --version && echo '=== Antigravity(agy) 최신 버전 설치 완료! agy 를 입력해 로그인하세요 ==='\n"
        else -> "echo '알 수 없는 CLI 종류입니다'\n"
    }

    /** 내장 터미널에서 원클릭으로 실행할 CLI 최신 자동 업데이트 명령 */
    fun updateCommandFor(kind: String): String = when (kind.lowercase()) {
        "claude" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && pkg install -y curl git nodejs-lts glibc-repo && pkg install -y glibc-runner gcc-glibc && npm install -g @anthropic-ai/claude-code@latest && (claude-code-termux update || curl -fsSL https://raw.githubusercontent.com/bd-loser/claude-code-termux/main/install.sh | bash) && ~/.local/bin/claude --version && echo '=== Claude Code 최신 업데이트 완료 ==='\n"
        "opencode" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && (pkg upgrade -y opencode || curl -fsSL https://raw.githubusercontent.com/bd-loser/opencode-bionic/main/repo-setup.sh | bash) && opencode --version && echo '=== OpenCode 최신 업데이트 완료 ==='\n"
        "agy" -> "pkg update -y && pkg upgrade -y -o Dpkg::Options::=\"--force-confold\" && (agy update || curl -fsSL https://raw.githubusercontent.com/wallentx/antigravity-cli-termux/dev/install.sh | bash) && agy --version && echo '=== Antigravity(agy) 최신 업데이트 완료 ==='\n"
        else -> "echo '알 수 없는 CLI 종류입니다'\n"
    }

    private const val NO_SHIP_RULE = "커밋·푸시·태그·릴리즈·배포 빌드는 하지 마세요. 메인이 합니다."

    /** 앱이 다시 시작된 뒤 이어받기: 같은 글을 다시 보내지 않고 대화 기록에 남은 답만 가져옴 */
    fun reattach(sessionId: String): CliResult =
        CliPtyBridge.recoverTurn(sessionId)
            ?: CliResult(error = com.mbta.app.model.InterruptedMessages.RESTARTED)

    fun isRunning(sessionId: String): Boolean =
        sessionId.isNotBlank() && (CliPtyBridge.isRunningTurn(sessionId) || activeProcs.containsKey(sessionId))

    fun getProgress(sessionId: String): List<String> {
        if (sessionId.isBlank()) return emptyList()
        val ptyProg = CliPtyBridge.getProgress(sessionId)
        return if (ptyProg.isNotEmpty()) ptyProg else progressMap[sessionId]?.toList().orEmpty()
    }

    fun cancelSession(sessionId: String): Boolean {
        if (sessionId.isBlank()) return false
        val cancelledPty = CliPtyBridge.cancelTurn(sessionId)
        val proc = activeProcs.remove(sessionId)
        if (proc != null) {
            runCatching { proc.destroyForcibly() }
            progressMap.remove(sessionId)
            return true
        }
        return cancelledPty
    }

    /** 첨부 파일을 내장 홈의 .mbta-uploads 에 직접 저장 */
    fun saveUpload(filename: String, bytes: ByteArray): String? {
        val ctx = appContext ?: return null
        return runCatching {
            val dir = File(TerminalBootstrap.homeDir(ctx), ".mbta-uploads").apply { mkdirs() }
            val safe = filename.replace(Regex("[^A-Za-z0-9._가-힣-]"), "_").ifBlank { "file.bin" }
            val dest = File(dir, "${System.currentTimeMillis()}_$safe")
            dest.writeBytes(bytes)
            dest.absolutePath
        }.getOrNull()
    }

    /** 내장 bash 로 일반 셸 명령 직접 실행 (TERMUX_CLI 연결용) */
    suspend fun runShell(command: String, cwd: String = ""): CliResult = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext CliResult(error = "앱 컨텍스트가 초기화되지 않았습니다.")
        if (!TerminalBootstrap.isInstalled(ctx)) {
            return@withContext CliResult(error = "내장 리눅스 환경이 아직 설치되지 않았습니다. 상단 터미널(>_ ) 버튼에서 먼저 설치해 주세요.")
        }
        val bash = TerminalBootstrap.bashFile(ctx).absolutePath
        val workDir = resolveWorkDir(ctx, cwd)
        val env = buildCliEnv(ctx)
        val pb = ProcessBuilder(bash, "-c", command).directory(workDir)
        pb.environment().putAll(env)
        val proc = runCatching { pb.start() }.getOrElse {
            return@withContext CliResult(error = "셸 실행 실패: ${it.message}")
        }
        val outDeferred = async { proc.inputStream.bufferedReader().use { it.readText() } }
        val errDeferred = async { proc.errorStream.bufferedReader().use { it.readText() } }
        val finished = proc.waitFor(180, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return@withContext CliResult(error = "명령 실행 시간이 초과되었습니다 (180초).")
        }
        val out = outDeferred.await().trim()
        val err = errDeferred.await().trim()
        val code = proc.exitValue()
        val combined = listOf(out, err).filter { it.isNotBlank() }.joinToString("\n")
        if (code != 0) {
            CliResult(text = combined, error = combined.ifBlank { "종료 코드 $code" })
        } else {
            CliResult(text = combined.ifBlank { "(출력 없음)" })
        }
    }

    /** OpenCode · Antigravity(agy) 설치 모델 목록을 직접 조회 (`opencode models` / `agy models`) */
    suspend fun fetchModels(kind: String): List<String> = withContext(Dispatchers.IO) {
        val norm = kind.lowercase()
        if (norm != "opencode" && norm != "agy") return@withContext emptyList()
        val ctx = appContext ?: return@withContext emptyList()
        val bin = findBinary(norm) ?: return@withContext emptyList()
        runCatching {
            val pb = ProcessBuilder(wrapForTermuxExec(ctx, listOf(bin.absolutePath, "models")))
                .directory(TerminalBootstrap.homeDir(ctx).apply { mkdirs() })
            pb.environment().putAll(buildCliEnv(ctx))
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(10, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return@runCatching emptyList()
            }
            if (norm == "opencode") {
                out.lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.startsWith("INFO") && !it.startsWith("WARN") && it.contains("/") }
                    .distinct()
            } else {
                out.lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.startsWith("ERROR") && !it.startsWith("WARN") && !it.startsWith("INFO") }
                    .map { it.split('\t', ' ').firstOrNull().orEmpty().trim() }
                    .filter { it.isNotBlank() && it.matches(Regex("[a-z0-9][a-z0-9._-]+")) }
                    .distinct()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * claude / opencode / agy CLI 를 내장 리눅스 환경에서 직접 실행한다.
     * 브릿지 서버 없이 실시간 진행 줄·최종 답변·토큰·세션 ID 를 반환.
     */
    suspend fun runAgent(
        kind: String,
        prompt: String,
        model: String = "",
        effort: String = "",
        cwd: String = "",
        sessionId: String = "",
        cliSessionId: String = "",
        systemPrompt: String = "",
        skipPermissions: Boolean = false,
        permissionMode: String = "",
        noShip: Boolean = false,
        newConversation: Boolean = false
    ): CliResult = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext CliResult(error = "앱 컨텍스트가 초기화되지 않았습니다.")
        if (!TerminalBootstrap.isInstalled(ctx)) {
            return@withContext CliResult(error = "내장 리눅스 환경이 아직 설치되지 않았습니다. 상단 터미널(>_ ) 버튼을 눌러 먼저 설치해 주세요.")
        }

        val normalizedKind = kind.lowercase()
        val bin = findBinary(normalizedKind)
            ?: return@withContext CliResult(
                error = "${displayNameOf(normalizedKind)} CLI(`$normalizedKind`)가 설치되지 않았습니다. 상단 터미널(>_ )에서 설치 버튼을 눌러 주세요."
            )

        if (newConversation && sessionId.isNotBlank()) {
            CliPtyBridge.forgetSession(sessionId)
        }
        val effectiveSessionId = sessionId.ifBlank { "cli_${normalizedKind}" }
        val combinedPrompt = if (systemPrompt.isNotBlank() && !prompt.trimStart().startsWith("/")) {
            "${systemPrompt.trim()}\n\n$prompt"
        } else {
            prompt
        }
        when (normalizedKind) {
            "claude", "opencode", "agy" -> try {
                CliPtyBridge.sendChatTurn(
                    sessionId = effectiveSessionId,
                    kind = normalizedKind,
                    // 도구 차단 옵션이 없는 CLI 는 글로 알림
                    prompt = if (noShip && normalizedKind != "claude") "$combinedPrompt\n\n$NO_SHIP_RULE" else combinedPrompt,
                    model = model,
                    effort = effort,
                    cwd = cwd,
                    skipPermissions = skipPermissions,
                    permissionMode = permissionMode,
                    noShip = noShip,
                    // 지시문이 붙는 내부 호출(오케)은 답을 그대로 해석하므로 진행 로그를 덧붙이지 않음
                    toolLog = systemPrompt.isBlank() && !noShip && !CliPtyBridge.isOneOff(effectiveSessionId)
                )
            } finally {
                // 워커는 다음 호출에서 --resume 으로 이어지므로 끝나면 프로세스를 닫음
                if (noShip || CliPtyBridge.isOneOff(effectiveSessionId)) CliPtyBridge.stopSession(effectiveSessionId)
            }
            else -> CliResult(error = "지원하지 않는 CLI 종류입니다: $kind")
        }
    }

    private suspend fun runClaude(
        binPath: String,
        prompt: String,
        model: String,
        effort: String,
        workDir: File,
        env: Map<String, String>,
        sessionId: String,
        resumeId: String,
        systemPrompt: String,
        skipPermissions: Boolean,
        permissionMode: String,
        noShip: Boolean
    ): CliResult {
        val viaStdin = prompt.toByteArray(Charsets.UTF_8).size > ARG_PROMPT_LIMIT
        val cmd = mutableListOf(binPath, "-p")
        if (!viaStdin) cmd.add(prompt)
        cmd.addAll(listOf("--output-format", "stream-json", "--verbose"))
        if (systemPrompt.isNotBlank()) {
            cmd.addAll(listOf("--append-system-prompt", systemPrompt.trim()))
        }
        if (model.isNotBlank()) {
            cmd.addAll(listOf("--model", model.trim()))
        }
        val eff = effort.trim().lowercase()
        if (eff in setOf("low", "medium", "high", "max")) {
            cmd.addAll(listOf("--effort", eff))
        }
        if (noShip) {
            cmd.add("--disallowedTools")
            cmd.addAll(NO_SHIP_TOOLS)
        }
        if (skipPermissions) {
            cmd.add("--dangerously-skip-permissions")
        } else if (permissionMode in setOf("plan", "acceptEdits", "auto", "default", "bypassPermissions", "dontAsk")) {
            cmd.addAll(listOf("--permission-mode", permissionMode))
        }
        if (resumeId.isNotBlank()) {
            cmd.addAll(listOf("--resume", resumeId))
        }

        val claudeEnv = buildClaudePinnedModelEnv(env, model)
        var exec = executeStreaming(cmd, workDir, claudeEnv, sessionId, if (viaStdin) prompt else null, "claude")
        if (exec.exitCode != 0 && resumeId.isNotBlank() &&
            "No conversation found" in (exec.stderr + exec.stdout)
        ) {
            val retryCmd = cmd.toMutableList()
            val idx = retryCmd.indexOf("--resume")
            if (idx >= 0 && idx + 1 < retryCmd.size) {
                retryCmd.removeAt(idx + 1)
                retryCmd.removeAt(idx)
            }
            exec = executeStreaming(retryCmd, workDir, claudeEnv, sessionId, if (viaStdin) prompt else null, "claude")
        }
        if (exec.cancelled) return CliResult(error = "작업이 취소되었습니다.")
        if (exec.exitCode != 0) {
            return CliResult(error = exec.stderr.ifBlank { exec.stdout }.ifBlank { "claude 실행 실패 (종료 코드 ${exec.exitCode})" }.takeLast(1200))
        }
        return parseClaudeStream(exec.stdout)
    }

    private suspend fun runOpenCode(
        binPath: String,
        prompt: String,
        model: String,
        workDir: File,
        env: Map<String, String>,
        sessionId: String,
        resumeId: String,
        systemPrompt: String,
        skipPermissions: Boolean,
        permissionMode: String
    ): CliResult {
        val fullPrompt = if (systemPrompt.isNotBlank()) "${systemPrompt.trim()}\n\n$prompt" else prompt
        val viaStdin = fullPrompt.toByteArray(Charsets.UTF_8).size > ARG_PROMPT_LIMIT
        val cmd = mutableListOf(binPath, "run", "--format", "json")
        if (!viaStdin) cmd.add(fullPrompt)
        if (model.isNotBlank()) {
            cmd.addAll(listOf("--model", model.trim()))
        }
        if (skipPermissions || permissionMode == "auto") {
            cmd.add("--auto")
        }
        if (resumeId.isNotBlank()) {
            cmd.addAll(listOf("--session", resumeId))
        } else {
            val title = prompt.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60).orEmpty()
            if (title.isNotBlank()) cmd.addAll(listOf("--title", title))
        }

        val exec = executeStreaming(cmd, workDir, env, sessionId, if (viaStdin) fullPrompt else null, "opencode")
        if (exec.cancelled) return CliResult(error = "작업이 취소되었습니다.")
        if (exec.exitCode != 0) {
            return CliResult(error = exec.stderr.ifBlank { exec.stdout }.ifBlank { "opencode 실행 실패 (종료 코드 ${exec.exitCode})" }.takeLast(1200))
        }
        return parseOpenCodeStream(exec.stdout)
    }

    private suspend fun runAgy(
        ctx: Context,
        binPath: String,
        prompt: String,
        model: String,
        workDir: File,
        env: Map<String, String>,
        sessionId: String,
        resumeId: String,
        systemPrompt: String,
        skipPermissions: Boolean,
        permissionMode: String
    ): CliResult {
        var effectivePrompt = if (systemPrompt.isNotBlank()) "${systemPrompt.trim()}\n\n$prompt" else prompt
        if (effectivePrompt.toByteArray(Charsets.UTF_8).size > ARG_PROMPT_LIMIT) {
            val spillFile = File(TerminalBootstrap.tmpDir(ctx).apply { mkdirs() }, "agy_prompt_${System.currentTimeMillis()}.txt")
            spillFile.writeText(effectivePrompt)
            effectivePrompt = "다음 파일에 적힌 전체 지시를 읽고 그대로 수행하세요: ${spillFile.absolutePath}"
        }
        val cmd = mutableListOf(binPath, "-p", effectivePrompt, "--output-format", "stream-json")
        if (skipPermissions || permissionMode == "auto") {
            cmd.addAll(listOf("--mode", "auto", "--dangerously-skip-permissions"))
        } else if (permissionMode == "plan") {
            cmd.addAll(listOf("--mode", "plan"))
        } else {
            cmd.addAll(listOf("--mode", "accept-edits"))
        }
        if (model.isNotBlank()) {
            cmd.addAll(listOf("--model", model.trim()))
        }
        if (resumeId.isNotBlank()) {
            cmd.addAll(listOf("--resume", resumeId))
        }

        val exec = executeStreaming(cmd, workDir, env, sessionId, null, "agy")
        if (exec.cancelled) return CliResult(error = "작업이 취소되었습니다.")
        if (exec.exitCode != 0) {
            if (model.isNotBlank() && "invalid model selection" in (exec.stderr + exec.stdout).lowercase()) {
                return CliResult(error = "지정한 모델('$model')을 agy에서 사용할 수 없습니다. 다른 모델로 변경해 주세요.")
            }
            return CliResult(error = exec.stderr.ifBlank { exec.stdout }.ifBlank { "agy 실행 실패 (종료 코드 ${exec.exitCode})" }.takeLast(1200))
        }
        return parseAgyStream(exec.stdout)
    }

    private data class ExecOutput(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val cancelled: Boolean
    )

    private suspend fun executeStreaming(
        cmd: List<String>,
        workDir: File,
        env: Map<String, String>,
        sessionId: String,
        stdinText: String?,
        kind: String
    ): ExecOutput = withContext(Dispatchers.IO) {
        val ctx = appContext
        val launchCmd = if (ctx != null) wrapForTermuxExec(ctx, cmd) else cmd
        val safeWorkDir = if (workDir.isDirectory) workDir else (ctx?.let { TerminalBootstrap.homeDir(it).apply { mkdirs() } } ?: workDir)
        val pb = ProcessBuilder(launchCmd).directory(safeWorkDir)
        pb.environment().putAll(env)
        val proc = pb.start()

        val progress = CopyOnWriteArrayList<String>()
        if (sessionId.isNotBlank()) {
            activeProcs[sessionId] = proc
            progressMap[sessionId] = progress
            progress.add("${displayNameOf(kind)} 실행 중...")
        }

        try {
            if (stdinText != null) {
                runCatching {
                    proc.outputStream.bufferedWriter().use { it.write(stdinText) }
                }
            } else {
                runCatching { proc.outputStream.close() }
            }

            val errJob = async { proc.errorStream.bufferedReader().use { it.readText() } }
            val outBuf = StringBuilder()
            proc.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    outBuf.append(line).append('\n')
                    extractProgressLine(kind, line)?.let { pLine ->
                        if (progress.lastOrNull() != pLine) {
                            progress.add(pLine)
                            while (progress.size > 14) progress.removeAt(0)
                        }
                    }
                }
            }

            val code = proc.waitFor()
            val err = errJob.await()
            val wasCancelled = sessionId.isNotBlank() && activeProcs[sessionId] !== proc
            ExecOutput(outBuf.toString(), err, code, wasCancelled)
        } finally {
            if (sessionId.isNotBlank()) {
                activeProcs.remove(sessionId, proc)
                progressMap.remove(sessionId)
            }
        }
    }

    private fun extractProgressLine(kind: String, rawLine: String): String? {
        val s = rawLine.trim()
        if (!s.startsWith("{")) return null
        val obj = runCatching { JSONObject(s) }.getOrNull() ?: return null
        return when (kind) {
            "opencode" -> {
                val tp = obj.optString("type")
                val part = obj.optJSONObject("part")
                when (tp) {
                    "tool_use" -> {
                        val tool = part?.optString("tool").orEmpty().ifBlank { "도구" }
                        "🔧 $tool 실행 중..."
                    }
                    "text" -> part?.optString("text")?.trim()?.lineSequence()?.firstOrNull()?.take(70)
                    else -> null
                }
            }
            else -> {
                val tp = obj.optString("type")
                if (tp == "assistant") {
                    val content = obj.optJSONObject("message")?.optJSONArray("content") ?: return null
                    for (i in 0 until content.length()) {
                        val item = content.optJSONObject(i) ?: continue
                        when (item.optString("type")) {
                            "tool_use" -> {
                                val name = item.optString("name").ifBlank { "도구" }
                                val input = item.optJSONObject("input")
                                val hint = input?.optString("command")?.take(50)
                                    ?: input?.optString("file_path")?.substringAfterLast('/')
                                    ?: input?.optString("pattern")?.take(40)
                                    ?: ""
                                return if (hint.isNotBlank()) "🔧 $name: $hint" else "🔧 $name 실행 중..."
                            }
                            "text" -> {
                                val t = item.optString("text").trim().lineSequence().firstOrNull()?.take(70)
                                if (!t.isNullOrBlank()) return t
                            }
                        }
                    }
                }
                null
            }
        }
    }

    internal fun parseClaudeStream(stdout: String): CliResult {
        var resultObj: JSONObject? = null
        var lastSessionId = ""
        var assistantModel = ""
        var initModel = ""
        val fallbackTexts = mutableListOf<String>()
        for (line in stdout.lines()) {
            val s = line.trim()
            if (!s.startsWith("{")) continue
            val obj = runCatching { JSONObject(s) }.getOrNull() ?: continue
            val sid = obj.optString("session_id")
            if (sid.isNotBlank()) lastSessionId = sid
            when (obj.optString("type")) {
                "system" -> {
                    val m = obj.optString("model")
                    if (m.isNotBlank()) initModel = m
                }
                "result" -> resultObj = obj
                "assistant" -> {
                    val msg = obj.optJSONObject("message")
                    val m = msg?.optString("model").orEmpty()
                    if (m.isNotBlank()) assistantModel = m
                    val content = msg?.optJSONArray("content") ?: continue
                    for (i in 0 until content.length()) {
                        val item = content.optJSONObject(i) ?: continue
                        if (item.optString("type") == "text") {
                            val t = item.optString("text").trim()
                            if (t.isNotBlank()) fallbackTexts.add(t)
                        }
                    }
                }
            }
        }
        val r = resultObj
        if (r != null) {
            val text = r.optString("result").ifBlank { fallbackTexts.joinToString("\n\n") }
            val usage = r.optJSONObject("usage")
            val inputTok = (usage?.optInt("input_tokens", 0) ?: 0) +
                (usage?.optInt("cache_creation_input_tokens", 0) ?: 0) +
                (usage?.optInt("cache_read_input_tokens", 0) ?: 0)
            val outputTok = usage?.optInt("output_tokens", 0) ?: 0
            val sid = r.optString("session_id").ifBlank { lastSessionId }
            val mu = r.optJSONObject("modelUsage")
            val muBest = mu?.let { map ->
                val keys = map.keys().asSequence().toList()
                keys.maxByOrNull { k ->
                    val entry = map.optJSONObject(k)
                    (entry?.optInt("outputTokens", 0) ?: 0) + (entry?.optInt("output_tokens", 0) ?: 0)
                }.orEmpty()
            }.orEmpty()
            val served = assistantModel.ifBlank { initModel }.ifBlank { muBest }
            val isError = r.optBoolean("is_error", false)
            return if (isError) {
                CliResult(error = text.ifBlank { "Claude CLI 오류가 발생했습니다." }, cliSessionId = sid)
            } else {
                CliResult(
                    text = text,
                    inputTokens = inputTok,
                    outputTokens = outputTok,
                    servedModel = served,
                    cliSessionId = sid
                )
            }
        }
        return CliResult(
            text = fallbackTexts.joinToString("\n\n").ifBlank { stdout.trim() },
            cliSessionId = lastSessionId
        )
    }

    internal fun parseOpenCodeStream(stdout: String): CliResult {
        val texts = mutableListOf<String>()
        var sessionId = ""
        var lastInput = 0
        var outputTokens = 0
        var error = ""
        for (line in stdout.lines()) {
            val s = line.trim()
            if (!s.startsWith("{")) continue
            val obj = runCatching { JSONObject(s) }.getOrNull() ?: continue
            val sid = obj.optString("sessionID").ifBlank { obj.optString("session_id") }
            if (sid.isNotBlank()) sessionId = sid
            val tp = obj.optString("type")
            val part = obj.optJSONObject("part")
            when (tp) {
                "text" -> {
                    if (part?.optString("type") == "text") {
                        val txt = part.optString("text").trim()
                        if (txt.isNotBlank()) texts.add(txt)
                    }
                }
                "step_finish" -> {
                    val tokens = part?.optJSONObject("tokens")
                    if (tokens != null) {
                        lastInput = tokens.optInt("input", 0)
                        outputTokens += tokens.optInt("output", 0)
                    }
                }
                "error" -> {
                    error = part?.optString("error").orEmpty()
                        .ifBlank { part?.optString("message").orEmpty() }
                        .ifBlank { obj.optString("error") }
                        .ifBlank { "OpenCode 오류" }
                }
            }
        }
        val resp = texts.joinToString("\n").trim()
        if (error.isNotBlank() && resp.isBlank()) {
            return CliResult(error = error, cliSessionId = sessionId)
        }
        if (resp.isBlank()) {
            return CliResult(error = "OpenCode 응답을 읽지 못했습니다.", cliSessionId = sessionId)
        }
        return CliResult(
            text = resp,
            inputTokens = lastInput,
            outputTokens = outputTokens,
            cliSessionId = sessionId
        )
    }

    internal fun parseAgyStream(stdout: String): CliResult {
        var lastObj: JSONObject? = null
        var sid = ""
        for (line in stdout.lines()) {
            val s = line.trim()
            if (!s.startsWith("{")) continue
            val obj = runCatching { JSONObject(s) }.getOrNull() ?: continue
            val foundSid = obj.optString("conversation_id").ifBlank { obj.optString("session_id") }
            if (foundSid.isNotBlank()) sid = foundSid
            if (obj.has("result") || obj.has("response") || obj.has("text")) {
                lastObj = obj
            }
        }
        val r = lastObj
        if (r != null) {
            val text = r.optString("result")
                .ifBlank { r.optString("response") }
                .ifBlank { r.optString("text") }
            val usage = r.optJSONObject("usage")
            val inputTok = (usage?.optInt("input_tokens", 0) ?: 0) +
                (usage?.optInt("cache_read_input_tokens", 0) ?: 0)
            val outputTok = usage?.optInt("output_tokens", 0) ?: 0
            return CliResult(
                text = text,
                inputTokens = inputTok,
                outputTokens = outputTok,
                cliSessionId = sid
            )
        }
        val clean = stdout.lines()
            .filterNot { it.startsWith("ERROR: logging before google.Init") }
            .joinToString("\n")
            .trim()
        return CliResult(text = clean, cliSessionId = sid)
    }

    private fun resolveWorkDir(ctx: Context, cwd: String): File {
        val home = TerminalBootstrap.homeDir(ctx).apply { mkdirs() }
        val trimmed = cwd.trim()
        if (trimmed.isBlank()) return home
        val expanded = if (trimmed.startsWith("~/")) {
            File(home, trimmed.removePrefix("~/"))
        } else if (trimmed == "~") {
            home
        } else {
            File(trimmed)
        }
        return if (expanded.isDirectory) expanded else home
    }

    /**
     * Android JVM의 ProcessBuilder는 libtermux-exec LD_PRELOAD가 적용되지 않은 상태에서
     * 직접 execve()를 호출하므로 `#!/usr/bin/env node` 같은 스크립트 실행 시 ENOENT(error=2)가 발생한다.
     * 1) 첫 줄 셰뱅(#!)을 `$PREFIX/bin` 기준으로 해석하고,
     * 2) 내장 bash(네이티브 ELF)의 `exec "$@"`를 통해 실행해 자식 프로세스까지 LD_PRELOAD가 유지되도록 한다.
     */
    internal fun resolveShebangCommand(cmd: List<String>, prefixDir: File): List<String> {
        if (cmd.isEmpty()) return cmd
        val target = File(cmd[0])
        if (!target.isFile) return cmd
        val firstLine = runCatching {
            target.inputStream().use { ins ->
                val buf = ByteArray(256)
                val n = ins.read(buf)
                if (n <= 2 || buf[0] != '#'.code.toByte() || buf[1] != '!'.code.toByte()) return@use null
                String(buf, 2, n - 2, Charsets.UTF_8).lineSequence().firstOrNull()?.trim()
            }
        }.getOrNull() ?: return cmd
        if (firstLine.isBlank()) return cmd

        val parts = firstLine.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return cmd
        val interp = parts[0]
        val arg = parts.getOrNull(1)
        val prefixBin = File(prefixDir, "bin")

        val resolvedPrefix: List<String> = when {
            interp == "/usr/bin/env" || interp == "/bin/env" -> {
                if (!arg.isNullOrBlank()) {
                    val direct = File(prefixBin, arg)
                    if (direct.isFile) listOf(direct.absolutePath)
                    else listOf(File(prefixBin, "env").absolutePath, arg)
                } else {
                    listOf(File(prefixBin, "env").absolutePath)
                }
            }
            interp.startsWith("/usr/bin/") || interp.startsWith("/bin/") -> {
                val base = interp.substringAfterLast('/')
                val mapped = File(prefixBin, base)
                val resolvedInterp = if (mapped.isFile) mapped.absolutePath else interp
                if (!arg.isNullOrBlank()) listOf(resolvedInterp, arg) else listOf(resolvedInterp)
            }
            else -> {
                if (!arg.isNullOrBlank()) listOf(interp, arg) else listOf(interp)
            }
        }
        return resolvedPrefix + cmd
    }

    internal fun wrapForTermuxExec(ctx: Context, cmd: List<String>): List<String> {
        val resolved = resolveShebangCommand(cmd, TerminalBootstrap.prefixDir(ctx))
        val bash = TerminalBootstrap.bashFile(ctx)
        return if (bash.isFile && bash.canExecute()) {
            listOf(bash.absolutePath, "-c", "exec \"\$@\"", "--") + resolved
        } else {
            resolved
        }
    }

    /**
     * 사용자가 지정한 모델만 사용하도록 Claude Code의 메인·보조(Haiku)·서브에이전트 슬롯을 모두 고정한다.
     * (`ANTHROPIC_DEFAULT_HAIKU_MODEL` / `ANTHROPIC_SMALL_FAST_MODEL`은 실제 모델 ID가 필요하므로 별칭을 구체 ID로 변환)
     */
    internal fun resolveConcreteClaudeModelId(model: String): String = when (model.trim().lowercase()) {
        "sonnet" -> "claude-sonnet-5-5"
        "opus" -> "claude-opus-5-5"
        "haiku" -> "claude-haiku-5-5"
        "fable" -> "claude-fable-5-2"
        else -> model.trim()
    }

    internal fun buildClaudePinnedModelEnv(baseEnv: Map<String, String>, model: String): Map<String, String> {
        val m = model.trim()
        if (m.isBlank()) return baseEnv
        val concrete = resolveConcreteClaudeModelId(m)
        val out = baseEnv.toMutableMap()
        out["ANTHROPIC_MODEL"] = m
        out["ANTHROPIC_DEFAULT_HAIKU_MODEL"] = concrete
        out["ANTHROPIC_SMALL_FAST_MODEL"] = concrete
        out["CLAUDE_CODE_SUBAGENT_MODEL"] = m
        return out
    }

    internal fun buildCliEnvPublic(ctx: Context): Map<String, String> = buildCliEnv(ctx)

    private fun buildCliEnv(ctx: Context): Map<String, String> {
        val env = TerminalBootstrap.buildEnvironmentMap(ctx).toMutableMap()
        val home = TerminalBootstrap.homeDir(ctx).absolutePath
        val basePath = env["PATH"].orEmpty()
        env["PATH"] = "$home/.local/bin:$home/.opencode/bin:$home/.antigravity/bin:$home/.npm-global/bin:$home/bin:$basePath"
        return env
    }

    private fun displayNameOf(kind: String): String = when (kind) {
        "claude" -> "Claude Code"
        "opencode" -> "OpenCode"
        "agy" -> "Antigravity"
        else -> kind
    }
}
