package com.mbta.app.util

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * 이 폰의 Termux 에서 Claude Code 리모트 컨트롤 서버를 켬 (Termux 의 RUN_COMMAND 사용).
 * 필요: Termux 의 ~/.termux/termux.properties 에 allow-external-apps=true, MbtA 에 실행 권한 허용.
 * 서버가 꺼진 세션을 다시 연결하는 것도 같은 길. 실행하는 내용은 assets/mbta-rc.sh.
 */
object TermuxRemote {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val SETUP_HINT = "Termux allow-external-apps 설정 필요"
    const val PERMISSION_DENIED = "Termux 실행 권한 필요"

    /**
     * 사용자가 Termux 에 붙여넣는 설정 명령. 앱은 Termux 의 파일을 고칠 수 없어 한 번은 직접 실행해야 함.
     * 여러 번 실행해도 줄이 늘지 않음.
     */
    const val SETUP_COMMAND = """mkdir -p ~/.termux && { grep -qE '^[[:space:]]*allow-external-apps[[:space:]]*=[[:space:]]*true' ~/.termux/termux.properties 2>/dev/null || printf '\nallow-external-apps = true\n' >> ~/.termux/termux.properties; } && termux-reload-settings && echo 'MbtA 설정 완료'"""

    /** Termux 설정이 원인일 수 있는 실패인지 */
    fun needsSetup(message: String): Boolean = "allow-external-apps" in message

    /** Termux 화면을 엶. 설치돼 있지 않으면 false */
    fun openTermux(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(TERMUX) ?: return false
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    private const val TERMUX = "com.termux"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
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

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Termux 가 돌려준 값에서 서버 주소를 꺼냄. 실패하면 사용자에게 보여줄 이유를 담은 예외 */
    internal fun parseResult(
        stdout: String,
        stderr: String,
        exitCode: Int?,
        err: Int,
        errmsg: String,
        pick: ((String) -> String?)? = null
    ): Result<String> {
        // err 는 Termux 자체 실행 오류 (정상은 Activity.RESULT_OK)
        if (err != Activity.RESULT_OK && errmsg.isNotBlank()) {
            return Result.failure(IllegalStateException("Termux 가 실행하지 않았습니다: ${errmsg.trim()}\n$SETUP_HINT"))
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

    /**
     * 서버가 꺼진 세션을 같은 작업 폴더·대화로 다시 연결. 폴더는 스크립트가 Termux 의 기록에서 찾음.
     * Claude Code 는 같은 주소, Antigravity 는 새 원격 주소를 돌려주므로 세션의 주소를 이것으로 바꿔야 함
     */
    suspend fun resumeSession(context: Context, key: String, permissionMode: String = "default"): Result<String> =
        if (key.startsWith("https://antigravity.google.com/")) runScript(context, "mbta-agy.sh", "resume", key, permissionMode)
        else runScript(context, "mbta-rc.sh", "--resume", key)

    /** Antigravity 원격 연결이 아직 켜져 있는지. Termux 에 물어 확인하지 못하면 null */
    suspend fun isAgyAlive(context: Context, url: String): Boolean? {
        val result = runScript(context, "mbta-agy.sh", "alive", url)
        if (result.isSuccess) return true
        return if (result.exceptionOrNull()?.message.orEmpty().contains(NOT_RUNNING)) false else null
    }

    /** 로컬 브릿지가 꺼져 있거나 디스크 스크립트보다 낮은 버전이면 (다시) 켬. 진행 중인 작업은 끊김 */
    suspend fun ensureBridge(context: Context): Result<String> = runScript(context, "mbta-bridge.sh")

    /** 최신이어도 브릿지를 끄고 다시 켬 (설정의 재실행 버튼). 진행 중인 작업은 끊김 */
    suspend fun restartBridge(context: Context): Result<String> = runScript(context, "mbta-bridge.sh", "restart")

    /**
     * 브릿지가 든 저장소(~/MbtA 등)를 원격 main 으로 받고, 브릿지 스크립트가 바뀌었으면 다시 켬.
     * main 이 아니면 main 으로 바꾸고(원래 브랜치는 남음), 로컬 변경이 있으면 받지 않음. 새 브릿지가 안 켜지면 스크립트가 되돌림.
     * 성공하면 결과 한 줄 (예: "브릿지 v38 → v39")
     */
    suspend fun updateBridge(context: Context): Result<String> =
        runScriptWith(context, "mbta-bridge.sh", arrayOf("update")) { out ->
            out.lines().lastOrNull { it.startsWith(UPDATE_PREFIX) }?.removePrefix(UPDATE_PREFIX)?.trim()
        }

    private const val UPDATE_PREFIX = "update: "

    /** 떠 있는 브릿지 버전과 디스크의 브릿지 스크립트 버전 (0 이면 없음) */
    data class BridgeVersions(val running: Int, val disk: Int) {
        /** 디스크 스크립트가 더 새로워 업데이트(재시작)할 수 있음 */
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

    private suspend fun runScriptWith(context: Context, asset: String, args: Array<out String>, pick: ((String) -> String?)?): Result<String> {
        val app = context.applicationContext
        val script = app.assets.open(asset).bufferedReader().use { it.readText() }
        val action = "${app.packageName}.TERMUX_RESULT.${UUID.randomUUID()}"
        val result = CompletableDeferred<Result<String>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val data = intent?.getBundleExtra("result")
                result.complete(
                    parseResult(
                        stdout = data?.getString("stdout").orEmpty(),
                        stderr = data?.getString("stderr").orEmpty(),
                        exitCode = if (data?.containsKey("exitCode") == true) data.getInt("exitCode") else null,
                        err = data?.getInt("err", Activity.RESULT_OK) ?: Activity.RESULT_OK,
                        errmsg = data?.getString("errmsg").orEmpty(),
                        pick = pick
                    )
                )
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            // Termux 가 결과를 채워 넣어야 해서 변경 가능한 PendingIntent. 받는 곳은 이 앱으로 한정
            val flags = PendingIntent.FLAG_ONE_SHOT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getBroadcast(app, action.hashCode(), Intent(action).setPackage(app.packageName), flags)
            val command = Intent("com.termux.RUN_COMMAND")
                .setClassName(TERMUX, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", script, asset.removeSuffix(".sh"), *args))
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback)
            val started = runCatching { app.startForegroundService(command) }
            started.exceptionOrNull()?.let {
                return Result.failure(IllegalStateException("Termux 에 명령을 보내지 못했습니다: ${it.message}\n$SETUP_HINT"))
            }
            if (started.getOrNull() == null) return Result.failure(IllegalStateException("Termux 를 찾지 못했습니다."))
            return withTimeoutOrNull(TIMEOUT_MS) { result.await() }
                ?: Result.failure(IllegalStateException("Termux 의 응답이 없습니다. $SETUP_HINT"))
        } finally {
            app.unregisterReceiver(receiver)
        }
    }
}
