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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 개발자 · adb 진단의 유일한 진입점. 앱 시작 지점이 [install] 을 한 번 부른다(다른 파일은 이 패키지를 import 하지 않음).
 *
 * 꺼져 있으면(기본) 수신기·로그 버퍼·이벤트 수신이 만들어지지 않는다. 설정 토글을 바꾸면 설정 파일 변화를 듣고 바로 켜고 끈다(앱 재시작 불필요).
 *
 * 보안: 수신기를 `android.permission.DUMP` 권한을 요구하며 등록한다. 이 권한은 shell(adb)만 가진 시스템 권한이라 일반 앱은 이 방송을 보낼 수 없다.
 * 결과는 이 앱 전용 외부 폴더(`Android/data/<패키지>/files/adbdiag/result.json`)에 쓰고, 같은 내용을 logcat 에도 조각으로 낸다.
 */
object DebugHook {
    const val ACTION = "com.mbta.app.debug.CMD"
    private const val PERMISSION = "android.permission.DUMP"

    private var app: Context? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var receiver: BroadcastReceiver? = null
    private var log: DebugLog? = null

    fun install(context: Context) {
        val ctx = context.applicationContext
        if (app != null) return
        app = ctx
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == AppPrefs.KEY_DEBUG_DIAG) refresh() }
        prefListener = l
        AppPrefs.uiPrefs(ctx).registerOnSharedPreferenceChangeListener(l)
        refresh()
    }

    @Synchronized
    private fun refresh() {
        val ctx = app ?: return
        if (AppPrefs.isDebugDiagEnabled(ctx)) enable(ctx) else disable(ctx)
    }

    private fun enable(ctx: Context) {
        if (receiver != null) return
        val l = DebugLog(clock = { AppClock.now() })
        val commands = DebugCommands(l, routeProbe = { RouteProbeCommand.start(ctx, l) }) { DebugResult(true, "ok", dump(ctx)) }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val id = intent.getStringExtra("id").orEmpty().take(40)
                val cmd = intent.getStringExtra("cmd").orEmpty()
                val text = intent.getStringExtra("b64")?.let { runCatching { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull() }
                    ?: intent.getStringExtra("text").orEmpty()
                val res = try {
                    commands.run(cmd, intent.getStringExtra("a1").orEmpty(), text)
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
        log = l
        AppEvents.sink = { kind, detail -> l.add(kind, detail) }
        l.add("diag-on", "version=${versionName(ctx)}")
    }

    private fun disable(ctx: Context) {
        AppEvents.sink = null
        AppClock.offsetMs = 0L
        receiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        receiver = null
        log?.clear()
        log = null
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
