package com.mbta.app.terminal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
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
        val cliSessionId: String = "",
        /** 앱이 다시 시작되기 전에 끝난 답을 기록에서 가져옴 */
        val recovered: Boolean = false
    )

    private const val ARG_PROMPT_LIMIT = 60_000
    internal val NO_SHIP_TOOLS = listOf(
        "Bash(git commit:*)",
        "Bash(git push:*)",
        "Bash(git merge:*)",
        "Bash(git rebase:*)",
        "Bash(git tag:*)",
        // `git -C 폴더 commit`, `git -c 설정=값 push` 처럼 옵션을 앞에 끼운 형태 (커밋·푸시·머지는 메인이 전담)
        "Bash(git * commit)",
        "Bash(git * commit *)",
        "Bash(git * push)",
        "Bash(git * push *)",
        "Bash(git * merge)",
        "Bash(git * merge *)",
        "Bash(git * rebase)",
        "Bash(git * rebase *)",
        "Bash(git * tag *)",
        "Bash(gh workflow:*)",
        "Bash(gh release:*)",
        "Bash(gradle:*)",
        "Bash(./gradlew:*)",
        "Bash(gradlew:*)"
    )

    @Volatile
    private var appContext: Context? = null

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

    private const val NO_SHIP_RULE = "git commit·push·merge·rebase·태그·릴리즈·배포 빌드는 하지 마세요. 메인이 직접 처리합니다."

    /** 앱이 다시 시작된 뒤 이어받기: 같은 글을 다시 보내지 않고 실행 중인 TUI나 대화 기록의 답만 가져옴 */
    suspend fun reattach(sessionId: String): CliResult =
        CliPtyBridge.resumeTurn(sessionId)
            ?: CliPtyBridge.recoverTurn(sessionId)
            ?: CliResult(error = com.mbta.app.model.InterruptedMessages.RESTARTED)

    fun isRunning(sessionId: String): Boolean =
        sessionId.isNotBlank() && CliPtyBridge.isRunningTurn(sessionId)

    fun getProgress(sessionId: String): List<String> {
        if (sessionId.isBlank()) return emptyList()
        return CliPtyBridge.getProgress(sessionId)
    }

    fun cancelSession(sessionId: String): Boolean {
        if (sessionId.isBlank()) return false
        return CliPtyBridge.cancelTurn(sessionId)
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

    private val catalogJson = Json { ignoreUnknownKeys = true }
    @Volatile
    private var cachedAgyModels: List<String> = emptyList()

    /**
     * Antigravity(`agy`) 베이스 모델 + 별도 effort 조합을 `agy models`가 요구하는 실제 모델 ID
     * (예: `gemini-4-neon` + `high` → `gemini-4-neon-high`)로 해석한다.
     * 동적 조회 캐시가 있으면 우선 쓰고, 없으면 정적 목록으로 폴백한다.
     */
    internal fun resolveAgyModel(model: String, effort: String, knownModels: List<String> = cachedAgyModels): String {
        val trimmed = model.trim()
        if (trimmed.isBlank()) return model
        val pool = knownModels.ifEmpty {
            com.mbta.app.model.availableModelsFor(com.mbta.app.model.ConnectionKind.REMOTE_CONTROL)
        }
        return com.mbta.app.model.modelWithEffort(trimmed, effort, pool)
    }

    /** Claude Code 로컬 캐시(`~/.claude/cache/model-catalog` 의 `*-cc.json`)에서 사용 가능한 최신 모델 ID 목록을 파싱 */
    internal fun parseClaudeCatalogJson(raw: String): List<String> = runCatching {
        val root = catalogJson.parseToJsonElement(raw).jsonObject
        val models = root["catalog"]?.jsonObject
            ?.get("config")?.jsonObject
            ?.get("models")?.jsonArray
            ?: return@runCatching emptyList()
        val mainIds = mutableListOf<String>()
        val overflowIds = mutableListOf<String>()
        for (el in models) {
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isBlank()) continue
            val disabled = obj["disabled"]?.jsonPrimitive?.booleanOrNull == true
            val section = obj["section"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (disabled || section == "deprecated") continue
            if (section == "main" || section.isBlank()) mainIds += id else overflowIds += id
        }
        (mainIds + overflowIds).distinct()
    }.getOrDefault(emptyList())

    internal fun buildClaudeModelListFromCatalog(catalogIds: List<String>): List<String> =
        catalogIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()

    internal fun readClaudeModelCatalog(homeDir: File): List<String> {
        val dir = File(homeDir, ".claude/cache/model-catalog")
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith("-cc.json") || it.name.endsWith("-cc.badges.json")) }
            ?.sortedWith(compareBy<File> { if (it.name.endsWith("-cc.json")) 0 else 1 }.thenByDescending { it.lastModified() })
            .orEmpty()
        for (f in files) {
            val parsed = runCatching { parseClaudeCatalogJson(f.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun currentClaudeCatalogIds(): List<String> {
        val ctx = appContext ?: return emptyList()
        return readClaudeModelCatalog(TerminalBootstrap.homeDir(ctx))
    }

    /** Claude Code(`model-catalog` 캐시) · OpenCode · Antigravity(agy) 설치 모델 목록을 직접 조회 */
    suspend fun fetchModels(kind: String): List<String> = withContext(Dispatchers.IO) {
        val norm = kind.lowercase()
        val ctx = appContext ?: return@withContext emptyList()
        if (norm == "claude") {
            return@withContext buildClaudeModelListFromCatalog(readClaudeModelCatalog(TerminalBootstrap.homeDir(ctx)))
        }
        if (norm != "opencode" && norm != "agy") return@withContext emptyList()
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
                val agyModels = out.lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.startsWith("ERROR") && !it.startsWith("WARN") && !it.startsWith("INFO") }
                    .map { it.split('\t', ' ').firstOrNull().orEmpty().trim() }
                    .filter { it.isNotBlank() && it.matches(Regex("[a-z0-9][a-z0-9._-]+")) }
                    .distinct()
                if (agyModels.isNotEmpty()) cachedAgyModels = agyModels
                agyModels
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
        val finalPrompt = if (noShip && normalizedKind != "claude") "$combinedPrompt\n\n$NO_SHIP_RULE" else combinedPrompt
        val toolLog = systemPrompt.isBlank() && !noShip && !CliPtyBridge.isOneOff(effectiveSessionId)
        when (normalizedKind) {
            "claude", "opencode", "agy" -> try {
                CliPtyBridge.sendChatTurn(
                    sessionId = effectiveSessionId,
                    kind = normalizedKind,
                    // 도구 차단 옵션이 없는 CLI 는 글로 알림
                    prompt = finalPrompt,
                    model = model,
                    effort = effort,
                    cwd = cwd,
                    cliSessionId = cliSessionId,
                    skipPermissions = skipPermissions,
                    permissionMode = permissionMode,
                    noShip = noShip,
                    // 지시문이 붙는 내부 호출(오케)은 답을 그대로 해석하므로 진행 로그를 덧붙이지 않음
                    toolLog = toolLog
                )
            } finally {
                // 워커는 다음 호출에서 --resume / --conversation 으로 이어지므로 끝나면 프로세스를 닫음
                if (noShip || CliPtyBridge.isOneOff(effectiveSessionId)) CliPtyBridge.stopSession(effectiveSessionId)
            }
            else -> CliResult(error = "지원하지 않는 CLI 종류입니다: $kind")
        }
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
     * (`ANTHROPIC_DEFAULT_HAIKU_MODEL` / `ANTHROPIC_SMALL_FAST_MODEL`은 실제 모델 ID가 필요하므로
     * 최신 `model-catalog` 캐시에서 해당 패밀리의 최상위 ID 를 우선 조회하고, 없을 때만 기본값으로 폴백)
     */
    internal fun resolveConcreteClaudeModelId(
        model: String,
        catalogIds: List<String> = emptyList()
    ): String {
        val lower = model.trim().lowercase()
        if (lower in setOf("sonnet", "opus", "haiku", "fable")) {
            val dynamic = catalogIds.firstOrNull { it.startsWith("claude-$lower-", ignoreCase = true) }
            if (!dynamic.isNullOrBlank()) return dynamic
        }
        return when (lower) {
            "sonnet" -> "claude-sonnet-5-6"
            "opus" -> "claude-opus-5-6"
            "haiku" -> "claude-haiku-5-5"
            "fable" -> "claude-fable-5-2"
            else -> model.trim()
        }
    }

    internal fun buildClaudePinnedModelEnv(
        baseEnv: Map<String, String>,
        model: String,
        catalogIds: List<String> = currentClaudeCatalogIds()
    ): Map<String, String> {
        val m = model.trim()
        if (m.isBlank()) return baseEnv
        val concrete = resolveConcreteClaudeModelId(m, catalogIds)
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
