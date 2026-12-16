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
 * 오케로 확정된 폴더의 메인인지: 폴더 메인이고 메인 AI 를 골랐거나(또는 예전 대화가 있음).
 * 메인 AI 를 아직 고르지 않은 폴더는 일반 폴더.
 */
fun isOrchMain(main: AgentSession?): Boolean =
    main != null && main.isFolderMain && (main.mainAiChosen || main.messages.isNotEmpty())
