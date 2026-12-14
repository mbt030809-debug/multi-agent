package com.mbta.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.mbta.app.data.AppPrefs
import java.util.concurrent.ConcurrentHashMap

/**
 * 마지막 명령 이후 일정 시간(기본 55분) 유휴 시 백그라운드에서도 자동 컴팩트를 깨우는 AlarmManager 스케줄러.
 * Android 12+에서 정확 알람 권한(SCHEDULE_EXACT_ALARM)이 허용되면 setExactAndAllowWhileIdle 을 사용해
 * Doze 지연을 최소화하고, 미허용 시 setAndAllowWhileIdle 로 안전하게 폴백한다.
 */
object IdleCompactScheduler {
    private const val TAG = "IdleCompact"
    internal const val ACTION_IDLE_COMPACT = "com.mbta.app.ACTION_IDLE_COMPACT"
    private const val REQUEST_CODE = 8766
    internal const val RETRY_DELAY_MS = 5 * 60_000L

    @Volatile
    private var alarmHandler: (() -> Unit)? = null

    @Volatile
    private var lastScheduledAtMs: Long = 0L

    @Volatile
    private var headlessRunning: Boolean = false

    val isHeadlessRunning: Boolean get() = headlessRunning

    private val pendingHeadlessCompactedIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var headlessCompactedListener: ((Set<String>) -> Unit)? = null

    fun registerHandler(handler: (() -> Unit)?) {
        alarmHandler = handler
    }

    fun registerHeadlessCompactedListener(listener: ((Set<String>) -> Unit)?) {
        headlessCompactedListener = listener
        if (listener != null) {
            val pending = consumePendingHeadlessCompactedIds()
            if (pending.isNotEmpty()) {
                listener.invoke(pending)
            }
        }
    }

    fun consumePendingHeadlessCompactedIds(): Set<String> {
        if (pendingHeadlessCompactedIds.isEmpty()) return emptySet()
        val snapshot = pendingHeadlessCompactedIds.toSet()
        pendingHeadlessCompactedIds.removeAll(snapshot)
        return snapshot
    }

    internal fun setHeadlessRunning(running: Boolean) {
        headlessRunning = running
    }

    internal fun notifyHeadlessCompacted(compactedIds: Set<String>) {
        if (compactedIds.isEmpty()) return
        pendingHeadlessCompactedIds.addAll(compactedIds)
        val listener = headlessCompactedListener ?: return
        val drained = consumePendingHeadlessCompactedIds()
        if (drained.isNotEmpty()) {
            listener.invoke(drained)
        }
    }

    internal fun shouldDispatchForeground(): Boolean = alarmHandler != null

    internal fun shouldSkipReschedule(
        lastScheduledAtMs: Long,
        safeTriggerAt: Long,
        force: Boolean = false
    ): Boolean = !force && lastScheduledAtMs > 0L && kotlin.math.abs(lastScheduledAtMs - safeTriggerAt) < 10_000L

    internal fun resolveFollowUpTriggerAtMs(
        nextAtMs: Long?,
        nowMs: Long,
        retryDelayMs: Long = RETRY_DELAY_MS
    ): Long? = when {
        nextAtMs == null -> null
        nextAtMs <= nowMs -> nowMs + retryDelayMs
        else -> nextAtMs
    }

    fun schedule(context: Context, triggerAtMs: Long, force: Boolean = false) {
        if (!AppPrefs.isIdleCompactEnabled(context)) {
            cancel(context)
            return
        }
        val safeTriggerAt = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        if (shouldSkipReschedule(lastScheduledAtMs, safeTriggerAt, force)) {
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(context)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val scheduledExact = runCatching {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeTriggerAt, pi)
                true
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeTriggerAt, pi)
                false
            }
        }.getOrElse { err ->
            Log.w(TAG, "Exact alarm failed, falling back to inexact allowWhileIdle: ${err.message}")
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeTriggerAt, pi)
            }.onFailure { fallbackErr ->
                Log.e(TAG, "Fallback alarm schedule failed", fallbackErr)
                return
            }
            false
        }
        lastScheduledAtMs = safeTriggerAt
        Log.i(TAG, "Scheduled idle compact alarm at $safeTriggerAt (exact=$scheduledExact)")
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching {
            am.cancel(pendingIntent(context))
        }
        lastScheduledAtMs = 0L
    }

    fun dispatchAlarm(context: Context) {
        lastScheduledAtMs = 0L
        val appCtx = context.applicationContext
        if (!AppPrefs.isIdleCompactEnabled(appCtx)) return
        val handler = alarmHandler
        if (handler != null) {
            Log.i(TAG, "Dispatching idle compact alarm to foreground handler")
            handler.invoke()
        } else {
            // 앱 UI(MainScreen)가 백그라운드(onStop)이거나 프로세스가 종료된 상태: 헤드리스 포그라운드 서비스로 브리지·API 직접 압축
            Log.i(TAG, "Dispatching idle compact alarm to headless foreground service")
            AgentKeepAliveService.startHeadlessIdleCompact(appCtx)
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, IdleCompactReceiver::class.java).apply {
            action = ACTION_IDLE_COMPACT
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
