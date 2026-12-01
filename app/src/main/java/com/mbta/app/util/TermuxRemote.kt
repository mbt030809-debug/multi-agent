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
 * 실행하는 내용은 assets/mbta-rc.sh.
 */
object TermuxRemote {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val SETUP_HINT = "Termux 의 allow-external-apps 설정이 켜져 있는지 확인해 주세요. 아래 버튼으로 설정 명령을 복사할 수 있습니다."
    const val PERMISSION_DENIED = "Termux 실행 권한이 없습니다. 앱 설정의 권한에서 허용한 뒤 '생성'을 다시 눌러 주세요."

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
    private val serverUrl = Regex("^https://claude\\.ai/code\\?environment=env_[A-Za-z0-9]+$")

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Termux 가 돌려준 값에서 서버 주소를 꺼냄. 실패하면 사용자에게 보여줄 이유를 담은 예외 */
    internal fun parseResult(stdout: String, stderr: String, exitCode: Int?, err: Int, errmsg: String): Result<String> {
        // err 는 Termux 자체 실행 오류 (정상은 Activity.RESULT_OK)
        if (err != Activity.RESULT_OK && errmsg.isNotBlank()) {
            return Result.failure(IllegalStateException("Termux 가 실행하지 않았습니다: ${errmsg.trim()}\n$SETUP_HINT"))
        }
        val url = stdout.lines().map { it.trim() }.lastOrNull { serverUrl.matches(it) }
        if (exitCode == 0 && url != null) return Result.success(url)
        val reason = stderr.trim().ifBlank { "서버 주소를 받지 못했습니다 (종료 코드 $exitCode)" }
        return Result.failure(IllegalStateException(reason.takeLast(600)))
    }

    /** 서버가 꺼져 있으면 켜고 주소를 돌려줌. 이미 켜져 있으면 그 주소 */
    suspend fun ensureServer(context: Context, dir: String, permissionMode: String): Result<String> {
        val app = context.applicationContext
        val script = app.assets.open("mbta-rc.sh").bufferedReader().use { it.readText() }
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
                        errmsg = data?.getString("errmsg").orEmpty()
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
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", script, "mbta-rc", dir, permissionMode))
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
