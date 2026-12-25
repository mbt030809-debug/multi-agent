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
import com.mbta.app.terminal.CliPtyBridge
import com.mbta.app.terminal.DirectCliClient
import kotlinx.coroutines.CoroutineScope

/**
 * 앱 UI(MainScreen)가 꺼져 있거나 OS에 의해 프로세스가 종료된 뒤 알람이 울렸을 때,
 * WebView 없이 직접 연결(Claude Code·Antigravity 브리지, API) 세션을 백그라운드에서 자동 컴팩트한다.
 */
internal object IdleCompactRunner {
    private object HeadlessNoWebPort : WebPort {
        override suspend fun ensureLoaded(key: String, url: String) = Unit
        override suspend fun readQuestion(key: String): String? = null
        override suspend fun switchSetting(isModel: Boolean, key: String, value: String) = ""
        override suspend fun showsModel(key: String, model: String): Boolean? = null
        override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply =
            AgentReply("", error = "headless")
        override fun currentUrl(key: String) = ""
        override fun checkIntervalMs(key: String) = 1000L
    }

    suspend fun runHeadless(context: Context, scope: CoroutineScope): Int {
        val appCtx = context.applicationContext
        if (!AppPrefs.isIdleCompactEnabled(appCtx)) return 0
        IdleCompactScheduler.setHeadlessRunning(true)
        try {
            // 알람만으로 켜진 프로세스에는 화면이 없어 CLI 실행이 준비되지 않음. 없으면 요약이 실패하고 글을 잘라 내는 압축이 됨
            DirectCliClient.init(appCtx)
            val store = WorkspaceStore(appCtx)
            val connections = store.loadConnections().filter { it.enabled }
            val directConnections = connections.filter { !it.usesHiddenWebBridge() && it.kind != ConnectionKind.TERMUX_CLI }
            val projects = store.loadProjects()
            val repo = SessionRepository(store, restoreInterrupted = false)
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
            val minTokens = AppPrefs.getIdleCompactMinTokens(appCtx)
            val beforeFirstMsgIds = repo.sessions.associate { it.id to it.messages.firstOrNull()?.id }
            val jobs = compactor.compactIdle(
                now, idleMs, minTokens,
                measured = IdleContextSizes.measure(repo.sessions, connections, minTokens),
                waitingIds = CliPtyBridge.waitingForBackground()
            )
            jobs.forEach { it.join() }

            val compactedIds = repo.sessions.mapNotNull { sess ->
                val afterFirstId = sess.messages.firstOrNull()?.id
                if (afterFirstId != null &&
                    afterFirstId.startsWith(ContextCompaction.COMPACT_ID_PREFIX) &&
                    afterFirstId != beforeFirstMsgIds[sess.id]
                ) {
                    sess.id
                } else {
                    null
                }
            }.toSet()
            if (compactedIds.isNotEmpty()) {
                IdleCompactScheduler.notifyHeadlessCompacted(compactedIds)
            }

            // 다음 유휴 세션이 남아 있으면 후속 알람 예약 (실패로 아직 due 상태면 재시도 백오프 적용)
            val afterNow = System.currentTimeMillis()
            val nextAt = ContextCompaction.nextIdleCompactAtMs(
                sessions = repo.sessions,
                nowMs = afterNow,
                idleMs = idleMs,
                busyIds = CliPtyBridge.waitingForBackground(),
                minTokens = minTokens,
                measured = IdleContextSizes.measure(repo.sessions, connections, minTokens)
            )
            val followUpAt = IdleCompactScheduler.resolveFollowUpTriggerAtMs(nextAt, afterNow)
            if (followUpAt != null) {
                IdleCompactScheduler.schedule(appCtx, followUpAt, force = true)
            } else {
                IdleCompactScheduler.cancel(appCtx)
            }
            return compactedIds.size
        } finally {
            IdleCompactScheduler.setHeadlessRunning(false)
        }
    }
}
