package com.mbta.app.service

import android.content.Context
import com.mbta.app.agent.AgentGateway
import com.mbta.app.agent.AgentReply
import com.mbta.app.agent.AgentRequest
import com.mbta.app.agent.AppDirectPort
import com.mbta.app.agent.WebPort
import com.mbta.app.chat.ChatRunState
import com.mbta.app.chat.ContextCompaction
import com.mbta.app.chat.SessionCompactor
import com.mbta.app.data.AppPrefs
import com.mbta.app.data.SessionRepository
import com.mbta.app.data.WorkspaceStore
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.usesHiddenWebBridge
import kotlinx.coroutines.CoroutineScope

/**
 * 앱 UI(MainScreen)가 꺼져 있거나 OS에 의해 프로세스가 종료된 뒤 알람이 울렸을 때,
 * WebView 없이 직접 연결(Claude Code·Antigravity 브리지, API) 세션을 백그라운드에서 자동 컴팩트한다.
 */
internal object IdleCompactRunner {
    private object HeadlessNoWebPort : WebPort {
        override suspend fun ensureLoaded(key: String, url: String) = false
        override suspend fun readQuestion(key: String): String? = null
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String) = ""
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply =
            AgentReply("", error = "headless")
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 1000L
    }

    suspend fun runHeadless(context: Context, scope: CoroutineScope): Int {
        if (!AppPrefs.isIdleCompactEnabled(context)) return 0
        val appCtx = context.applicationContext
        val store = WorkspaceStore(appCtx)
        val connections = store.loadConnections().filter { it.enabled }
        val directConnections = connections.filter { !it.usesHiddenWebBridge() && it.kind != ConnectionKind.TERMUX_CLI }
        val projects = store.loadProjects()
        val repo = SessionRepository(store)
        val state = ChatRunState()
        val gateway = AgentGateway(HeadlessNoWebPort, AppDirectPort())

        val compactor = SessionCompactor(
            repo = repo,
            state = state,
            gateway = gateway,
            scope = scope,
            connectionFor = { sess ->
                directConnections.find { it.id == sess.connectionId }
                    ?: directConnections.firstOrNull()
            },
            workDirFor = { sess ->
                sess.worktreePath.ifBlank {
                    projects.find { it.id == sess.projectId }?.workDir ?: sess.workDir
                }
            },
            toast = { _, _ -> }
        )

        val now = System.currentTimeMillis()
        val idleMs = AppPrefs.getIdleCompactMinutes(appCtx) * 60_000L
        val jobs = compactor.compactIdle(now, idleMs)
        jobs.forEach { it.join() }

        // 다음 유휴 세션이 남아 있으면 후속 알람 예약
        val nextAt = ContextCompaction.nextIdleCompactAtMs(
            sessions = repo.sessions,
            nowMs = System.currentTimeMillis(),
            idleMs = idleMs,
            busyIds = emptySet()
        )
        if (nextAt != null && nextAt > System.currentTimeMillis()) {
            IdleCompactScheduler.schedule(appCtx, nextAt)
        } else if (nextAt == null) {
            IdleCompactScheduler.cancel(appCtx)
        }
        return jobs.size
    }
}
