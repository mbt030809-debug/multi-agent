package com.mbta.app.model

import java.util.UUID

/** 서브 설정 하나를 폴더의 서브 세션으로 (대화 기록·웹 대화 주소 포함) */
fun subSessionFrom(
    cfg: SubAgentConfig, projectId: String, workDir: String, titlePrefix: String,
    newId: () -> String = { "sess_${UUID.randomUUID()}" }
): AgentSession = AgentSession(
    id = newId(),
    projectId = projectId,
    title = listOf(titlePrefix.take(12), cfg.role.ifBlank { cfg.id }).filter { it.isNotBlank() }.joinToString(" · ").take(24),
    connectionId = cfg.connectionId,
    selectedModel = cfg.model,
    selectedEffort = cfg.effort,
    role = cfg.role.take(18),
    workDir = workDir,
    messages = cfg.history,
    webConversationUrl = cfg.conversationUrl
)

/**
 * 예전 세션 오케(한 세션 안의 서브 설정)를 폴더 오케로 옮김.
 * 서브 설정은 같은 폴더의 서브 세션(대화 기록 포함)이 되고, 그 폴더에 메인창이 없으면 이 세션이 메인창이 됨(있거나 폴더가 없으면 일반 세션).
 * 서브 워크트리 기록은 버림(커밋·병합은 메인만). 옮길 것이 없으면 같은 목록
 */
fun migrateSessionOrch(sessions: List<AgentSession>, newId: () -> String = { "sess_${UUID.randomUUID()}" }): List<AgentSession> {
    if (sessions.none { it.isOrchestration }) return sessions
    val mains = sessions.filter { it.isFolderMain }.map { it.groupFolderKey() }.toMutableSet()
    val out = mutableListOf<AgentSession>()
    sessions.forEach { s ->
        if (!s.isOrchestration) { out += s; return@forEach }
        val folder = s.groupFolderKey()
        val becomeMain = folder.isNotBlank() && folder !in mains
        if (becomeMain) mains += folder
        val subs = s.effectiveSubAgents().map { subSessionFrom(it, s.projectId, s.workDir, s.title, newId) }
        out += s.copy(
            isOrchestration = false, subAgents = emptyList(), subConnectionId = null,
            isFolderMain = s.isFolderMain || becomeMain, mainAiChosen = s.mainAiChosen || becomeMain
        )
        out += subs
    }
    return out
}

/**
 * 오케로 확정된 폴더의 메인인지: 폴더 메인이고 메인 AI 를 골랐거나(또는 예전 대화가 있음).
 * 메인 AI 를 아직 고르지 않은 폴더는 일반 폴더. 화면·입력 잠금·서브 커밋 금지가 모두 이 판정 하나를 씀
 */
fun isOrchMain(main: AgentSession?): Boolean =
    main != null && main.isFolderMain && (main.mainAiChosen || main.messages.isNotEmpty())

/** 오케로 확정된 폴더의 서브인지. 서브는 입력창이 잠기고 커밋·푸시·빌드를 못 함 */
fun isOrchSub(session: AgentSession, sessions: List<AgentSession>): Boolean {
    if (session.isFolderMain) return false
    val key = session.groupFolderKey().ifBlank { return false }
    return sessions.any { it.id != session.id && it.groupFolderKey() == key && isOrchMain(it) }
}
