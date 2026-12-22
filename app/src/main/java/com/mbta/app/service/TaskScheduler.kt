package com.mbta.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.mbta.app.data.ScheduleStore
import com.mbta.app.model.ScheduleActionKind
import com.mbta.app.model.ScheduleCalculator
import com.mbta.app.model.ScheduleRepeat
import com.mbta.app.model.ScheduledTask
import com.mbta.app.terminal.DirectCliClient
import com.mbta.app.util.NotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 예약 작업(AI 프롬프트 · 셸 명령)의 AlarmManager 등록과 백그라운드 실행을 담당한다.
 */
object TaskScheduler {
    private const val TAG = "TaskScheduler"
    internal const val ACTION_SCHEDULED_TASK = "com.mbta.app.ACTION_SCHEDULED_TASK"
    private const val REQUEST_CODE = 8767
    const val AUTO_SKILL_TASK_ID = "builtin_auto_skills_weekly"

    internal fun buildAutoSkillWeeklyTask(enabled: Boolean = true): ScheduledTask = ScheduledTask(
        id = AUTO_SKILL_TASK_ID,
        title = "주간 자동 스킬 점검",
        enabled = enabled,
        repeat = ScheduleRepeat.WEEKLY,
        dayOfWeek = 1,
        hour = 9,
        minute = 0,
        actionKind = ScheduleActionKind.AI_PROMPT,
        cliKind = "agy",
        cwd = "",
        payload = "python3 ~/.local/bin/mbta-auto-skills.py list-hot --json 을 실행해서 지난주 핫한 GitHub AI 스킬·플러그인 저장소 10개(중복 기능은 상위 우선)와 7일 경과·순위 밖 삭제 후보를 확인해 정리하고, 사용자 허가를 받는 A2UI 선택 카드를 띄워라. 순위에 남아 있는 기존 설치 스킬은 삭제 질문에서 제외하라."
    )

    /** 설정의 '자동 스킬' ON/OFF 토글에 맞춰 매주 월요일 09:00 예약 작업을 등록하거나 해제한다. */
    fun setAutoSkillWeeklyEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        if (enabled) {
            ScheduleStore.upsert(appCtx, buildAutoSkillWeeklyTask(enabled = true))
        } else {
            ScheduleStore.delete(appCtx, AUTO_SKILL_TASK_ID)
        }
        syncAlarms(appCtx)
        notifyChanged()
    }

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        listeners.forEach { runCatching { it.invoke() } }
    }

    /** 저장된 작업의 다음 실행 시각을 보정하고, 가장 이른 예약 시각에 AlarmManager 알람을 건다. */
    fun syncAlarms(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appCtx = context.applicationContext
        val current = ScheduleStore.load(appCtx)
        var changed = false
        val normalized = current.map { task ->
            val targetNext = if (!task.enabled) {
                0L
            } else if (task.nextRunAtMs > nowMs) {
                task.nextRunAtMs
            } else {
                ScheduleCalculator.computeNextRunAtMs(task, nowMs) ?: 0L
            }
            if (targetNext != task.nextRunAtMs) {
                changed = true
                task.copy(nextRunAtMs = targetNext)
            } else {
                task
            }
        }
        if (changed) {
            ScheduleStore.save(appCtx, normalized)
        }
        val earliest = normalized
            .filter { it.enabled && it.nextRunAtMs > 0L }
            .minOfOrNull { it.nextRunAtMs }

        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(appCtx)
        if (earliest == null) {
            runCatching { am.cancel(pi) }
            return
        }
        val safeAt = earliest.coerceAtLeast(nowMs + 5_000L)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeAt, pi)
            }
        }.onFailure { err ->
            Log.w(TAG, "Exact alarm failed, falling back: ${err.message}")
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, safeAt, pi) }
        }
        Log.i(TAG, "Synced next scheduled task alarm at $safeAt")
    }

    fun onAlarmFired(context: Context) {
        val appCtx = context.applicationContext
        AgentKeepAliveService.startScheduledTaskRun(appCtx, null)
    }

    fun runNowAsync(context: Context, taskId: String) {
        val appCtx = context.applicationContext
        AgentKeepAliveService.startScheduledTaskRun(appCtx, taskId)
    }

    /** 지정 taskId(즉시 실행) 또는 도래한 예약 작업(taskId == null)을 순차 실행한다. */
    suspend fun executeDueOrSingle(context: Context, singleTaskId: String?) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        DirectCliClient.init(appCtx)
        val nowMs = System.currentTimeMillis()
        val tasks = ScheduleStore.load(appCtx)
        val targets = if (!singleTaskId.isNullOrBlank()) {
            tasks.filter { it.id == singleTaskId }
        } else {
            tasks.filter { it.enabled && it.nextRunAtMs in 1L..(nowMs + 30_000L) }
        }

        for (task in targets) {
            executeSingle(appCtx, task, manual = !singleTaskId.isNullOrBlank())
        }
        syncAlarms(appCtx, System.currentTimeMillis())
        notifyChanged()
    }

    private suspend fun executeSingle(context: Context, task: ScheduledTask, manual: Boolean) {
        ScheduleStore.updateTask(context, task.id) {
            it.copy(lastStatus = "실행 중...")
        }
        notifyChanged()

        val result = runCatching {
            when (task.actionKind) {
                ScheduleActionKind.SHELL_COMMAND -> {
                    DirectCliClient.runShell(command = task.payload, cwd = task.cwd)
                }
                ScheduleActionKind.AI_PROMPT -> {
                    DirectCliClient.runAgent(
                        kind = task.cliKind.ifBlank { "agy" },
                        prompt = task.payload,
                        cwd = task.cwd,
                        sessionId = "sched_${task.id}_${System.currentTimeMillis()}",
                        newConversation = true
                    )
                }
            }
        }.getOrElse { err ->
            DirectCliClient.CliResult(error = err.message ?: "알 수 없는 오류")
        }

        val finishedAt = System.currentTimeMillis()
        val isError = !result.error.isNullOrBlank()
        val statusText = if (isError) "오류: ${result.error?.take(80)}" else "성공"
        val outputText = (if (isError) result.error else result.text).orEmpty().trim().take(2000)

        ScheduleStore.updateTask(context, task.id) { cur ->
            val disableOnce = !manual && cur.repeat == ScheduleRepeat.ONCE
            val nextEnabled = if (disableOnce) false else cur.enabled
            val updated = cur.copy(
                enabled = nextEnabled,
                lastRunAtMs = finishedAt,
                lastStatus = statusText,
                lastOutput = outputText
            )
            val nextAt = if (nextEnabled) {
                ScheduleCalculator.computeNextRunAtMs(updated, finishedAt) ?: 0L
            } else {
                0L
            }
            updated.copy(nextRunAtMs = nextAt)
        }

        val title = if (isError) "❌ 예약 작업 오류: ${task.title}" else "✅ 예약 작업 완료: ${task.title}"
        val body = outputText.ifBlank { statusText }.take(160)
        NotificationHelper.notifyEvent(context, "sched_${task.id}", title, body, true)
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, TaskAlarmReceiver::class.java).apply {
            action = ACTION_SCHEDULED_TASK
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
