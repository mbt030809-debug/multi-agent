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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.mbta.app.terminal.CliPtyBridge
import com.mbta.app.util.NotificationHelper
import kotlinx.coroutines.launch

class AgentKeepAliveService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var headlessCompactJob: Job? = null
    private var scheduledTaskJob: Job? = null
    private var watchJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 프로세스가 죽은 뒤 시스템이 다시 만든 서비스: 이어서 할 작업이 없으므로 알림·wakelock 을 잡지 않고 끝냄
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val status = intent.getStringExtra(EXTRA_STATUS) ?: "AI 작업 진행 중..."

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

        val foregroundError = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.exceptionOrNull()
        startPending = false
        if (foregroundError != null) {
            // 앱이 뒤에 있어 막힘: 앱을 죽이지 않고 서비스만 끝냄. 작업은 이어지고 화면 쪽이 주기적으로 다시 켜 봄
            Log.e(TAG, "startForeground blocked", foregroundError)
            stopSelf()
            return START_NOT_STICKY
        }
        // 시작하기 전에 끄라는 요청이 왔으면 foreground 를 건 뒤에 끔
        // 자동 압축이 돌고 있으면 끄지 않고, 켜 두라는 표시만 세우지 않음
        val stopRequested = stopAfterStart
        stopAfterStart = false
        if (stopRequested && !headlessActive && !scheduledActive) {
            stopSelf()
            return START_NOT_STICKY
        }

        holdWakeLock(this)
        releaseHandoffWakeLock()

        intent.getStringArrayExtra(EXTRA_WATCH_SESSIONS)?.let { ids ->
            watchJob?.cancel()
            watchJob = serviceScope.launch { watch(ids.toMutableSet()) }
            keepAliveRequested = !stopRequested
            return START_NOT_STICKY
        }

        val isHeadlessCompact = intent.getBooleanExtra(EXTRA_HEADLESS_IDLE_COMPACT, false)
        if (isHeadlessCompact) {
            if (headlessCompactJob?.isActive != true) {
                headlessCompactJob = serviceScope.launch {
                    try {
                        renewingWakeLock { IdleCompactRunner.runHeadless(applicationContext, serviceScope) }
                    } catch (e: Throwable) {
                        Log.e(TAG, "Headless idle compact failed", e)
                    } finally {
                        headlessActive = false
                        // 새 시작이 아직 도착하기 전이면 그 시작이 처리하게 둠
                        if (!keepAliveRequested && !startPending && !scheduledActive) {
                            stopSelf()
                        }
                    }
                }
            }
            return START_NOT_STICKY
        }

        val isScheduledRun = intent.getBooleanExtra(EXTRA_SCHEDULED_TASK_RUN, false)
        if (isScheduledRun) {
            val singleTaskId = intent.getStringExtra(EXTRA_SCHEDULED_TASK_ID)
            scheduledTaskJob = serviceScope.launch {
                try {
                    renewingWakeLock { TaskScheduler.executeDueOrSingle(applicationContext, singleTaskId) }
                } catch (e: Throwable) {
                    Log.e(TAG, "Scheduled task run failed", e)
                } finally {
                    scheduledActive = false
                    if (!keepAliveRequested && !startPending && !headlessActive) {
                        stopSelf()
                    }
                }
            }
            return START_NOT_STICKY
        }

        if (!stopRequested) keepAliveRequested = true
        return START_NOT_STICKY
    }

    /** [block] 이 도는 동안 wakelock 의 상한을 이어 늘림. 예약 작업의 CLI 가 사용자의 선택을 기다리는 동안에는 늘리지 않음 */
    private suspend fun renewingWakeLock(block: suspend () -> Unit) = coroutineScope {
        val renewing = launch {
            while (true) {
                delay(KeepAliveGate.RENEW_EVERY_MS)
                if (CliPtyBridge.waitingForUser().none { it.startsWith("sched_") }) holdWakeLock(applicationContext)
            }
        }
        try {
            block()
        } finally {
            renewing.cancel()
        }
    }

    /** 앱 화면을 밀어 닫은 뒤에도 CLI 답을 지켜보다가 끝나거나 선택을 기다리면 알림. 답 저장은 앱을 다시 열 때 함 */
    private suspend fun watch(ids: MutableSet<String>) {
        val deadline = System.currentTimeMillis() + WATCH_LIMIT_MS
        while (watching && ids.isNotEmpty() && System.currentTimeMillis() < deadline) {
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
        // 앱을 다시 열어 끝낸 경우는 stop() 이 처리함. 여기서 끄면 그 뒤에 새로 켠 요청을 덮음
        if (!watching) return
        keepAliveRequested = false
        if (!headlessActive && !scheduledActive) stopSelf()
    }

    override fun onDestroy() {
        keepAliveRequested = false
        headlessActive = false
        scheduledActive = false
        serviceScope.cancel()
        dropWakeLock()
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
        private const val EXTRA_SCHEDULED_TASK_RUN = "scheduled_task_run"
        private const val EXTRA_SCHEDULED_TASK_ID = "scheduled_task_id"

        /** 갱신이 끊겨도(비정상 종료·멈춤) 이 시간이 지나면 시스템이 풂. 작업 중에는 [KeepAliveGate] 가 그 전에 다시 잡음 */
        private const val WAKE_LOCK_LIMIT_MS = 95L * 60L * 1000L

        private val wakeLockGuard = Any()
        private var wakeLock: PowerManager.WakeLock? = null

        /** wakelock 을 잡거나, 이미 잡았으면 상한 시간을 지금부터 다시 셈 */
        fun holdWakeLock(context: Context) {
            synchronized(wakeLockGuard) {
                runCatching {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                    val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MbtA::AgentKeepAlive").apply {
                        // 여러 번 잡아도 한 번에 풀리게 함
                        setReferenceCounted(false)
                    }.also { wakeLock = it }
                    wl.acquire(WAKE_LOCK_LIMIT_MS)
                }
            }
        }

        private fun dropWakeLock() {
            synchronized(wakeLockGuard) {
                runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
            }
        }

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

        /** 화면·지켜보기 쪽이 서비스를 켜 두라고 한 상태 */
        @Volatile
        private var keepAliveRequested = false

        /** 헤드리스 자동 압축을 요청했고 아직 끝나지 않음 */
        @Volatile
        private var headlessActive = false

        /** 예약 작업(스케줄러)을 실행 중 */
        @Volatile
        private var scheduledActive = false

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

        /** 화면 쪽이 켠 서비스가 켜져 있거나 켜지는 중인지 */
        fun isOn(): Boolean = startPending || keepAliveRequested

        /** 서비스를 켬. 앱이 뒤에 있어 안드로이드가 막았으면 false (앱은 죽지 않음) */
        fun start(context: Context, status: String): Boolean =
            runCatching {
                val appCtx = context.applicationContext
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, status)
                stopAfterStart = false
                startPending = true
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure {
                startPending = false
                Log.w(TAG, "Failed to start keep-alive foreground service", it)
            }.isSuccess

        fun startHeadlessIdleCompact(context: Context): Boolean {
            val appCtx = context.applicationContext
            acquireHandoffWakeLock(appCtx)
            return runCatching {
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, "유휴 세션 백그라운드 자동 컴팩트 중...")
                    .putExtra(EXTRA_HEADLESS_IDLE_COMPACT, true)
                stopAfterStart = false
                startPending = true
                headlessActive = true
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrElse { err ->
                startPending = false
                headlessActive = false
                Log.e(TAG, "Failed to start headless idle compact foreground service", err)
                releaseHandoffWakeLock()
                false
            }
        }

        fun startScheduledTaskRun(context: Context, singleTaskId: String?): Boolean {
            val appCtx = context.applicationContext
            acquireHandoffWakeLock(appCtx)
            return runCatching {
                val intent = Intent(appCtx, AgentKeepAliveService::class.java)
                    .putExtra(EXTRA_STATUS, "예약 작업 실행 중...")
                    .putExtra(EXTRA_SCHEDULED_TASK_RUN, true)
                    .apply {
                        if (!singleTaskId.isNullOrBlank()) {
                            putExtra(EXTRA_SCHEDULED_TASK_ID, singleTaskId)
                        }
                    }
                stopAfterStart = false
                startPending = true
                scheduledActive = true
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.getOrElse { err ->
                startPending = false
                scheduledActive = false
                Log.e(TAG, "Failed to start scheduled task foreground service", err)
                releaseHandoffWakeLock()
                false
            }
        }

        fun stop(context: Context) {
            // 시작 전에 stopService 하면 ForegroundServiceDidNotStartInTimeException 으로 앱이 죽음
            val action = keepAliveStopAction(startPending, headlessActive || scheduledActive)
            if (startPending) stopAfterStart = true
            when (action) {
                StopAction.AFTER_START -> Unit
                // 압축이 끝나면 스스로 끔. 지금 끄면 serviceScope 취소로 압축과 후속 알람 예약이 끊김
                StopAction.AFTER_COMPACT -> keepAliveRequested = false
                StopAction.NOW -> {
                    // 서비스가 막혀 wakelock 만 잡은 경우에도 풀리게 여기서 직접 풂
                    dropWakeLock()
                    runCatching {
                        val appCtx = context.applicationContext
                        appCtx.stopService(Intent(appCtx, AgentKeepAliveService::class.java))
                    }
                }
            }
        }
    }
}

internal enum class StopAction { NOW, AFTER_START, AFTER_COMPACT }

/** 서비스를 끄라는 요청을 지금 처리할지 미룰지 */
internal fun keepAliveStopAction(startPending: Boolean, headlessActive: Boolean): StopAction = when {
    headlessActive -> StopAction.AFTER_COMPACT
    startPending -> StopAction.AFTER_START
    else -> StopAction.NOW
}
