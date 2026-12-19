package com.mbta.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mbta.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import com.mbta.app.terminal.CliPtyBridge
import com.mbta.app.util.NotificationHelper
import kotlinx.coroutines.launch

class AgentKeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var headlessCompactJob: Job? = null
    private var watchJob: Job? = null
    @Volatile
    private var keepAliveRequested: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val status = intent?.getStringExtra(EXTRA_STATUS) ?: "AI 작업 진행 중..."

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "MbtA 백그라운드 실행",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                }
                mgr.createNotificationChannel(channel)
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.mbta.app.R.drawable.ic_stat_mbta)
            .setContentTitle("MbtA 백그라운드 실행 중")
            .setContentText(status)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        startPending = false
        // 시작하기 전에 끄라는 요청이 왔으면 foreground 를 건 뒤에 끔
        if (stopAfterStart) {
            stopAfterStart = false
            stopSelf()
            return START_NOT_STICKY
        }

        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (wakeLock == null) {
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MbtA::AgentKeepAlive")
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(95 * 60 * 1000L)
            }
        }
        releaseHandoffWakeLock()

        intent?.getStringArrayExtra(EXTRA_WATCH_SESSIONS)?.let { ids ->
            watchJob?.cancel()
            watchJob = serviceScope.launch { watch(ids.toMutableSet()) }
            keepAliveRequested = true
            return START_NOT_STICKY
        }

        val isHeadlessCompact = intent?.getBooleanExtra(EXTRA_HEADLESS_IDLE_COMPACT, false) == true
        if (isHeadlessCompact) {
            if (headlessCompactJob?.isActive != true) {
                headlessCompactJob = serviceScope.launch {
                    try {
                        IdleCompactRunner.runHeadless(applicationContext, serviceScope)
                    } catch (e: Throwable) {
                        Log.e(TAG, "Headless idle compact failed", e)
                    } finally {
                        if (!keepAliveRequested) {
                            stopSelf()
                        }
                    }
                }
            }
            return if (keepAliveRequested) START_STICKY else START_NOT_STICKY
        }

        keepAliveRequested = true
        return START_STICKY
    }

    /** 앱 화면을 밀어 닫은 뒤에도 CLI 답을 지켜보다가 끝나거나 선택을 기다리면 알림. 답 저장은 앱을 다시 열 때 함 */
    private suspend fun watch(ids: MutableSet<String>) {
        val deadline = System.currentTimeMillis() + WATCH_LIMIT_MS
        while (ids.isNotEmpty() && System.currentTimeMillis() < deadline) {
            delay(3000L)
            for (id in ids.toList()) {
                val notice = when (val state = CliPtyBridge.watchTurn(id)) {
                    is CliPtyBridge.Watch.Running -> continue
                    is CliPtyBridge.Watch.Gone -> null
                    is CliPtyBridge.Watch.Done ->
                        (if (state.isError) "❌ CLI 작업 오류" else "✅ CLI 응답 완료") to state.text.take(140)
                    is CliPtyBridge.Watch.Waiting -> "❓ CLI 확인 대기 중" to state.question.take(140)
                }
                ids.remove(id)
                if (notice != null) NotificationHelper.notifyEvent(applicationContext, id, notice.first, notice.second, true)
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        keepAliveRequested = false
        serviceScope.cancel()
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
        releaseHandoffWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "IdleCompact"
        private const val CHANNEL_ID = "mbta_bg_service"
        private const val NOTIFICATION_ID = 8765
        private const val EXTRA_STATUS = "status"
        private const val EXTRA_HEADLESS_IDLE_COMPACT = "headless_idle_compact"

        private val handoffLock = Any()
        private var handoffWakeLock: PowerManager.WakeLock? = null

        private fun acquireHandoffWakeLock(context: Context) {
            synchronized(handoffLock) {
                runCatching {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                    val wl = handoffWakeLock ?: pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "MbtA::IdleCompactHandoff"
                    ).apply {
                        setReferenceCounted(false)
                    }.also { handoffWakeLock = it }
                    wl.acquire(15_000L)
                }
            }
        }

        private fun releaseHandoffWakeLock() {
            synchronized(handoffLock) {
                runCatching {
                    if (handoffWakeLock?.isHeld == true) {
                        handoffWakeLock?.release()
                    }
                }
            }
        }

        /** startForegroundService 를 부르고 아직 startForeground 전 */
        @Volatile
        private var startPending = false

        private const val EXTRA_WATCH_SESSIONS = "watch_sessions"
        private const val WATCH_LIMIT_MS = 90L * 60L * 1000L

        /** 화면 없이 지켜보는 중. 앱을 다시 열면 [stopWatching] 으로 끝냄 */
        @Volatile
        private var watching = false

        fun watch(context: Context, sessionIds: List<String>) {
            runCatching {
                val appCtx = context.applicationContext
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, "CLI 작업 진행 중... 끝나면 알림")
                    .putExtra(EXTRA_WATCH_SESSIONS, sessionIds.toTypedArray())
                stopAfterStart = false
                startPending = true
                watching = true
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure { startPending = false }
        }

        fun stopWatching(context: Context) {
            if (!watching) return
            watching = false
            stop(context)
        }

        /** 그 사이에 들어온 끄기 요청 */
        @Volatile
        private var stopAfterStart = false

        fun start(context: Context, status: String) {
            runCatching {
                val appCtx = context.applicationContext
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, status)
                stopAfterStart = false
                startPending = true
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure { startPending = false }
        }

        fun startHeadlessIdleCompact(context: Context): Boolean {
            val appCtx = context.applicationContext
            acquireHandoffWakeLock(appCtx)
            return runCatching {
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, "유휴 세션 백그라운드 자동 컴팩트 중...")
                    .putExtra(EXTRA_HEADLESS_IDLE_COMPACT, true)
                stopAfterStart = false
                startPending = true
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrElse { err ->
                startPending = false
                Log.e(TAG, "Failed to start headless idle compact foreground service", err)
                releaseHandoffWakeLock()
                false
            }
        }

        fun stop(context: Context) {
            // 시작 전에 stopService 하면 ForegroundServiceDidNotStartInTimeException 으로 앱이 죽음
            if (startPending) {
                stopAfterStart = true
                return
            }
            runCatching {
                val appCtx = context.applicationContext
                appCtx.stopService(Intent(appCtx, AgentKeepAliveService::class.java))
            }
        }
    }
}
