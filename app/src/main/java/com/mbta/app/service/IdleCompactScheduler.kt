package com.mbta.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.mbta.app.data.AppPrefs

/**
 * 마지막 명령 이후 일정 시간(기본 59분) 유휴 시 백그라운드에서도 자동 컴팩트를 깨우는 AlarmManager 스케줄러.
 * Android 12+에서도 별도 정확 알람 권한 없이 안전하게 동작하도록 setAndAllowWhileIdle 을 사용한다.
 */
object IdleCompactScheduler {
    private const val ACTION_IDLE_COMPACT = "com.mbta.app.ACTION_IDLE_COMPACT"
    private const val REQUEST_CODE = 8766

    @Volatile
    private var alarmHandler: (() -> Unit)? = null

    @Volatile
    private var lastScheduledAtMs: Long = 0L

    fun registerHandler(handler: (() -> Unit)?) {
        alarmHandler = handler
    }

    fun schedule(context: Context, triggerAtMs: Long) {
        if (!AppPrefs.isIdleCompactEnabled(context)) {
            cancel(context)
            return
        }
        val safeTriggerAt = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        if (lastScheduledAtMs > 0L && kotlin.math.abs(lastScheduledAtMs - safeTriggerAt) < 10_000L) {
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(context)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeTriggerAt, pi)
            lastScheduledAtMs = safeTriggerAt
        }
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
        if (!AppPrefs.isIdleCompactEnabled(context)) return
        val handler = alarmHandler
        if (handler != null) {
            handler.invoke()
        } else {
            // 앱 UI(MainScreen)가 꺼져 있거나 프로세스가 종료된 상태: 헤드리스 포그라운드 서비스로 브리지·API 직접 압축
            AgentKeepAliveService.startHeadlessIdleCompact(context)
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
