package com.mbta.app.network

import android.content.Context
import com.mbta.app.data.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** 작업 지식 'AI 심화 정리'를 설정한 주기(수동 / 작업 끝날 때마다 / N시간마다)에 맞춰 자동으로 시작 */
object KnowledgeRefineScheduler {
    /** 작업이 끝날 때마다 모드에서 너무 자주 돌지 않도록 하는 최소 간격 */
    const val ON_DONE_MIN_GAP_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

    /** 지금 정리를 시작해야 하는지. [afterWork] 는 답 하나가 끝난 직후 호출인지 여부 */
    fun due(mode: String, hours: Int, lastAt: Long, now: Long, afterWork: Boolean): Boolean {
        val elapsed = now - lastAt
        return when (mode) {
            AppPrefs.REFINE_ON_DONE -> afterWork && elapsed >= ON_DONE_MIN_GAP_MS
            AppPrefs.REFINE_INTERVAL -> elapsed >= hours.coerceAtLeast(1) * 3_600_000L
            else -> false
        }
    }

    /** 설정에 따라 정리를 시작. 이미 돌고 있거나 때가 아니면 아무것도 하지 않음 */
    fun check(context: Context, afterWork: Boolean) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!due(AppPrefs.getRefineMode(app), AppPrefs.getRefineHours(app), AppPrefs.getRefineLastAt(app), now, afterWork)) return
        if (!running.compareAndSet(false, true)) return
        // 실패해도 곧바로 다시 시도하지 않도록 시도 시각을 먼저 남김
        AppPrefs.setRefineLastAt(app, now)
        scope.launch {
            try {
                GitBridgeClient.refineKnowledge(AppPrefs.getKnowledgeRefineModel(app))
            } finally {
                running.set(false)
            }
        }
    }
}
