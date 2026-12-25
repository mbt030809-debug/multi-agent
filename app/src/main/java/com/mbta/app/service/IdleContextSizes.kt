package com.mbta.app.service

import com.mbta.app.chat.ContextCompaction
import com.mbta.app.chat.RemoteMerge
import com.mbta.app.model.AgentSession
import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.bridgeKind
import com.mbta.app.terminal.CliContextSize
import com.mbta.app.terminal.CliPtyBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 유휴 자동 압축이 크기 기준과 견줄 실제 컨텍스트 토큰 수 */
internal object IdleContextSizes {

    /** 세션 ID → 토큰 수. CLI 세션이 아니거나 기록에 사용량이 없는 세션은 빠짐 (화면의 글자 수로 추정함) */
    suspend fun measure(sessions: List<AgentSession>, connections: List<AiConnection>, minTokens: Long): Map<String, Long> {
        if (minTokens <= 0L) return emptyMap()
        val targets = sessions.mapNotNull { s ->
            // 오케 메인의 CLI 는 이 세션의 대화와 따로 돌아 크기를 견줄 수 없음
            if (!RemoteMerge.appliesTo(s) || !ContextCompaction.isIdleCompactCandidate(s, emptySet())) return@mapNotNull null
            val kind = connections.find { it.id == s.connectionId && it.kind == ConnectionKind.REMOTE_CONTROL }?.bridgeKind() ?: return@mapNotNull null
            RemoteMerge.cliIdToRead(s, kind, CliPtyBridge.savedCliId(s.id, kind)).takeIf { it.isNotBlank() }?.let { Triple(s.id, kind, it) }
        }
        if (targets.isEmpty()) return emptyMap()
        return withContext(Dispatchers.IO) {
            targets.mapNotNull { (id, kind, cliId) -> CliContextSize.read(kind, cliId)?.let { id to it } }.toMap()
        }
    }
}
