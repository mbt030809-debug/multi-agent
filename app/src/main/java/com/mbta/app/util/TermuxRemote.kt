package com.mbta.app.util

import android.app.Activity
import android.content.Context
import com.mbta.app.terminal.TerminalBootstrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * MbtA 내장 리눅스 환경(/data/data/com.termux/files/usr/bin/bash)에서
 * Claude Code / Antigravity 리모트 컨트롤 및 로컬 브릿지 스크립트를 직접 실행한다.
 * 외부 Termux 앱이나 allow-external-apps 설정이 필요 없다.
 */
object TermuxRemote {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val SETUP_HINT = "상단 터미널(>_ ) 버튼을 눌러 내장 리눅스 환경을 먼저 설치해 주세요"
    const val PERMISSION_DENIED = "내장 터미널 설치 필요"

    const val SETUP_COMMAND = """mkdir -p ~/.termux && { grep -qE '^[[:space:]]*allow-external-apps[[:space:]]*=[[:space:]]*true' ~/.termux/termux.properties 2>/dev/null || printf '\nallow-external-apps = true\n' >> ~/.termux/termux.properties; } && termux-reload-settings && echo 'MbtA 설정 완료'"""

    /** 환경 설치/설정이 원인일 수 있는 실패인지 */
    fun needsSetup(message: String): Boolean =
        "allow-external-apps" in message || "내장 리눅스 환경" in message

    /** 외부 Termux 앱 대신 내장 터미널을 쓰므로 항상 false (호출부 호환 유지) */
    fun openTermux(context: Context): Boolean = false

    private const val TIMEOUT_MS = 120_000L
    private val serverUrl = Regex(
        "^(https://claude\\.ai/code(\\?environment=env_|/session_)[A-Za-z0-9]+|https://antigravity\\.google\\.com/r/[0-9a-f-]+-v2|http://127\\.0\\.0\\.1:\\d+)$"
    )
    private val sessionInUrl = Regex("^https://claude\\.ai/code/(session_[A-Za-z0-9]+)")
    private val antigravityUrl = Regex("^https://antigravity\\.google\\.com/r/[0-9a-f-]+-v2")

    /** 이 폰에서 리모트 모드로 켤 수 있는 CLI. Claude Code 는 `claude remote-control`, Antigravity 는 `agy --remote-control` */
    enum class RemoteTool { CLAUDE, AGY }

    /** 연결 주소로 어느 CLI 인지 (Antigravity Remote 연결이면 agy) */
    fun toolOf(endpointUrl: String): RemoteTool =
        if (endpointUrl.contains("antigravity", ignoreCase = true)) RemoteTool.AGY else RemoteTool.CLAUDE

    /** 다시 켤 때 스크립트에 넘기는 값: Claude Code 는 세션 ID, Antigravity 는 원격 주소. 이 폰에서 켠 것으로 보이지 않으면 null */
    fun remoteKeyOf(conversationUrl: String): String? =
        sessionIdOf(conversationUrl) ?: antigravityUrl.find(conversationUrl)?.value

    /** Claude Code 웹의 대화 주소에서 세션 ID. 대화 주소가 아니면 null */
    fun sessionIdOf(url: String): String? = sessionInUrl.find(url)?.groupValues?.get(1)

    /** 내장 터미널을 직접 실행하므로 외부 권한이 필요 없음 */
    fun hasPermission(context: Context): Boolean = true

    /** 스크립트 실행 결과에서 서버 주소를 꺼냄. 실패하면 사용자에게 보여줄 이유를 담은 예외 */
    internal fun parseResult(
        stdout: String,
        stderr: String,
        exitCode: Int?,
        err: Int,
        errmsg: String,
        pick: ((String) -> String?)? = null
    ): Result<String> {
        if (err != Activity.RESULT_OK && errmsg.isNotBlank()) {
            return Result.failure(IllegalStateException("내장 터미널이 실행하지 않았습니다: ${errmsg.trim()}\n$SETUP_HINT"))
        }
        val url = if (pick != null) pick(stdout) else stdout.lines().map { it.trim() }.lastOrNull { serverUrl.matches(it) }
        if (exitCode == 0 && url != null) return Result.success(url)
        val reason = stderr.trim().ifBlank { "서버 주소를 받지 못했습니다 (종료 코드 $exitCode)" }
        return Result.failure(IllegalStateException(reason.takeLast(600)))
    }

    /** 서버가 꺼져 있으면 켜고 주소를 돌려줌. 이미 켜져 있으면 그 주소 */
    suspend fun ensureServer(context: Context, dir: String, permissionMode: String, tool: RemoteTool = RemoteTool.CLAUDE): Result<String> =
        when (tool) {
            RemoteTool.CLAUDE -> runScript(context, "mbta-rc.sh", dir, permissionMode)
            RemoteTool.AGY -> runScript(context, "mbta-agy.sh", "start", dir, permissionMode)
        }

    /** 서버가 꺼진 세션을 같은 작업 폴더·대화로 다시 연결 */
    suspend fun resumeSession(context: Context, key: String, permissionMode: String = "default"): Result<String> =
        if (key.startsWith("https://antigravity.google.com/")) runScript(context, "mbta-agy.sh", "resume", key, permissionMode)
        else runScript(context, "mbta-rc.sh", "--resume", key)

    /** Antigravity 원격 연결이 아직 켜져 있는지 */
    suspend fun isAgyAlive(context: Context, url: String): Boolean? {
        val result = runScript(context, "mbta-agy.sh", "alive", url)
        if (result.isSuccess) return true
        return if (result.exceptionOrNull()?.message.orEmpty().contains(NOT_RUNNING)) false else null
    }

    /** 로컬 브릿지가 꺼져 있거나 디스크 스크립트보다 낮은 버전이면 (다시) 켬 */
    suspend fun ensureBridge(context: Context): Result<String> = runScript(context, "mbta-bridge.sh")

    /** 최신이어도 브릿지를 끄고 다시 켬 */
    suspend fun restartBridge(context: Context): Result<String> = runScript(context, "mbta-bridge.sh", "restart")

    /** 브릿지 저장소 업데이트 후 재시작 */
    suspend fun updateBridge(context: Context): Result<String> =
        runScriptWith(context, "mbta-bridge.sh", arrayOf("update")) { out ->
            out.lines().lastOrNull { it.startsWith(UPDATE_PREFIX) }?.removePrefix(UPDATE_PREFIX)?.trim()
        }

    private const val UPDATE_PREFIX = "update: "

    /** 떠 있는 브릿지 버전과 디스크의 브릿지 스크립트 버전 (0 이면 없음) */
    data class BridgeVersions(val running: Int, val disk: Int) {
        val updatable: Boolean get() = disk > running && disk > 0
    }

    /** 브릿지를 바꾸지 않고 두 버전만 확인 */
    suspend fun bridgeVersions(context: Context): Result<BridgeVersions> =
        runScriptWith(context, "mbta-bridge.sh", arrayOf("status")) { out -> BRIDGE_STATUS.findAll(out).lastOrNull()?.value }
            .mapCatching { checkNotNull(parseBridgeVersions(it)) { "브릿지 버전을 읽지 못했습니다" } }

    private val BRIDGE_STATUS = Regex("running=\\d+\\s+disk=\\d+")

    internal fun parseBridgeVersions(output: String): BridgeVersions? {
        val m = Regex("running=(\\d+)\\s+disk=(\\d+)").findAll(output).lastOrNull() ?: return null
        return BridgeVersions(m.groupValues[1].toInt(), m.groupValues[2].toInt())
    }

    const val NOT_RUNNING = "실행 중이 아님"

    private suspend fun runScript(context: Context, asset: String, vararg args: String): Result<String> =
        runScriptWith(context, asset, args, null)

    private suspend fun runScriptWith(
        context: Context,
        asset: String,
        args: Array<out String>,
        pick: ((String) -> String?)?
    ): Result<String> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!TerminalBootstrap.isInstalled(app)) {
            return@withContext Result.failure(IllegalStateException(SETUP_HINT))
        }
        val script = runCatching { app.assets.open(asset).bufferedReader().use { it.readText() } }
            .getOrElse { return@withContext Result.failure(IllegalStateException("스크립트를 읽지 못했습니다: ${it.message}")) }

        val bash = TerminalBootstrap.bashFile(app).absolutePath
        val home = TerminalBootstrap.homeDir(app).apply { mkdirs() }
        val cmd = buildList {
            add(bash)
            add("-c")
            add(script)
            add(asset.removeSuffix(".sh"))
            addAll(args)
        }
        val pb = ProcessBuilder(cmd).directory(home)
        pb.environment().putAll(TerminalBootstrap.buildEnvironmentMap(app))

        val proc = runCatching { pb.start() }.getOrElse {
            return@withContext Result.failure(IllegalStateException("내장 셸 실행 실패: ${it.message}"))
        }

        val outcome = withTimeoutOrNull(TIMEOUT_MS) {
            val outJob = async { proc.inputStream.bufferedReader().use { it.readText() } }
            val errJob = async { proc.errorStream.bufferedReader().use { it.readText() } }
            val finished = proc.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val exitCode = if (finished) proc.exitValue() else null
            Triple(outJob.await(), errJob.await(), exitCode)
        }
        if (outcome == null) {
            proc.destroyForcibly()
            return@withContext Result.failure(IllegalStateException("내장 터미널 응답 시간이 초과되었습니다."))
        }
        val (stdout, stderr, exitCode) = outcome
        parseResult(
            stdout = stdout,
            stderr = stderr,
            exitCode = exitCode,
            err = Activity.RESULT_OK,
            errmsg = "",
            pick = pick
        )
    }
}
