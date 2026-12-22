package com.mbta.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import com.mbta.app.data.AppPrefs
import com.mbta.app.ui.AppProbe
import com.mbta.app.util.AppClock
import com.mbta.app.util.AppEvents
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 개발자 · 세션 진단 진입점. 앱 시작 지점이 [install] 을 한 번 부른다(다른 파일은 이 패키지를 import 하지 않음).
 *
 * 1) 무-adb 로컬 IPC([LocalIpcServer]): 앱 시작 시 자동 가동되어 앱 안의 CLI 세션들이
 *    adb 없이도 세션 조회·보고·디버깅(`mbta-ctl`)을 수행할 수 있다.
 * 2) adb 방송 수신기: 설정 토글(`개발자 · adb 진단`)이 켜져 있을 때만 동적 등록한다(`DUMP` 권한 요구).
 */
object DebugHook {
    const val ACTION = "com.mbta.app.debug.CMD"
    private const val PERMISSION = "android.permission.DUMP"

    private var app: Context? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var receiver: BroadcastReceiver? = null
    private var log: DebugLog? = null
    private var commands: DebugCommands? = null

    fun install(context: Context) {
        val ctx = context.applicationContext
        if (app != null) return
        app = ctx
        val sharedLog = DebugLog(clock = { AppClock.now() })
        val sharedCmds = DebugCommands(sharedLog) { DebugResult(true, "ok", dump(ctx)) }
        log = sharedLog
        commands = sharedCmds
        AppEvents.sink = { kind, detail -> sharedLog.add(kind, detail) }
        LocalIpcServer.start(ctx, sharedCmds, versionName(ctx))

        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == AppPrefs.KEY_DEBUG_DIAG) refresh() }
        prefListener = l
        AppPrefs.uiPrefs(ctx).registerOnSharedPreferenceChangeListener(l)
        refresh()
    }

    @Synchronized
    private fun refresh() {
        val ctx = app ?: return
        if (AppPrefs.isDebugDiagEnabled(ctx)) enableAdbReceiver(ctx) else disableAdbReceiver(ctx)
    }

    private fun enableAdbReceiver(ctx: Context) {
        if (receiver != null) return
        val cmds = commands ?: return
        val l = log ?: return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val id = intent.getStringExtra("id").orEmpty().take(40)
                val cmd = intent.getStringExtra("cmd").orEmpty()
                val text = intent.getStringExtra("b64")?.let { runCatching { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull() }
                    ?: intent.getStringExtra("text").orEmpty()
                val res = try {
                    cmds.run(cmd, intent.getStringExtra("a1").orEmpty(), text)
                } catch (e: Throwable) {
                    DebugResult(false, "예외 ${e.javaClass.simpleName}")
                }
                val out = buildJsonObject {
                    put("id", id); put("cmd", cmd); put("ok", res.ok); put("message", DebugRedact.line(res.message, 200))
                    put("payload", res.payload)
                }.toString()
                writeResult(c, out)
                if (isOrderedBroadcast) { resultCode = if (res.ok) 1 else 2; resultData = "id=$id ok=${res.ok}" }
            }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, PERMISSION, null, Context.RECEIVER_EXPORTED)
        else ctx.registerReceiver(r, filter, PERMISSION, null)
        receiver = r
        l.add("diag-on", "version=${versionName(ctx)}")
    }

    private fun disableAdbReceiver(ctx: Context) {
        AppClock.offsetMs = 0L
        receiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        receiver = null
    }

    private fun versionName(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty() }.getOrDefault("?")

    private fun dump(ctx: Context): JsonObject {
        val h = AppProbe.handle ?: return buildJsonObject { put("error", "화면 없음"); put("appVersion", versionName(ctx)) }
        val st = h.chatState
        return buildDump(
            DumpInput(
                appVersion = versionName(ctx), nowMs = AppClock.now(), clockOffsetMs = AppClock.offsetMs, foreground = h.foreground(),
                activeSessionId = h.activeSessionId(), activeFolderKey = h.activeFolderKey(), sessions = h.repo.sessions,
                sending = st.sendingMap.filterValues { it }.keys, activeJobs = st.activeJobs.keys.toSet(),
                queued = st.queuedPromptsMap.mapValues { it.value.size }, unreadDone = st.unreadDoneSessions.filterValues { it }.keys,
                compacting = st.compactingSince.toMap(), webQuestion = st.webQuestionMap.keys.toSet(), deferred = st.deferredRounds.values.toList()
            )
        )
    }

    /** 결과 파일(원자적으로 교체)과 logcat 조각 출력 */
    private fun writeResult(ctx: Context, json: String) {
        val saved = runCatching {
            val dir = File(ctx.getExternalFilesDir(null), "adbdiag").apply { mkdirs() }
            val tmp = File(dir, "result.json.tmp")
            tmp.writeText(json)
            tmp.renameTo(File(dir, "result.json"))
        }.getOrDefault(false)
        // 파일을 쓸 수 없을 때만 logcat 으로 조각을 냄 (logcat 에는 되도록 내용을 남기지 않음)
        if (saved) return
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val parts = b64.chunked(3000)
        parts.forEachIndexed { n, p -> android.util.Log.i(DebugLog.TAG, "OUT ${n + 1}/${parts.size} $p") }
    }
}
