package com.mbta.app.model

import kotlinx.serialization.Serializable

@Serializable
data class Project(
    val id: String,
    val name: String,
    val workDir: String = "",
    val memoryText: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
data class CustomSkill(
    val id: String,
    val command: String,
    val title: String,
    val description: String = "",
    val promptTemplate: String
)

@Serializable
enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM
}

/** 웹 대화 기록(Claude Code 웹의 기록 API)에서 읽은 글의 id 앞부분. 화면에서 읽은 글과 달리 대화 전체가 빠짐없이 들어 있음 */
const val FROM_LOG_ID_PREFIX = "log_"

/**
 * 세션 전달로 받는 세션 화면에 복사해 보여주는 이전 대화의 id 앞부분.
 * 화면에만 보이는 것이라 AI 에게 다시 보내는 대화 기록(API 연결의 history)에서는 뺌 (전문은 전달 글로 이미 보냄)
 */
const val IMPORTED_ID_PREFIX = "imp_"

@Serializable
data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val agentName: String = "",
    val isError: Boolean = false
)

@Serializable
data class SubagentRun(
    val id: String,
    val label: String,
    val prompt: String,
    val model: String = "",
    val status: String = "running", // running, done, error, cancelled
    val output: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L,
    /** 어느 서브의 작업인지 (SubAgentConfig.id) */
    val subId: String = "",
    /** 오케스트레이션 서브에이전트 격리 워크트리 정보 */
    val worktreePath: String = "",
    val worktreeBranch: String = "",
    val worktreeBaseDir: String = ""
)

/** 사용자가 설정한 서브 하나와 그 서브의 이어지는 대화 */
@Serializable
data class SubAgentConfig(
    val id: String, // 메인에게 알려주는 이름 (s1, s2 …)
    val uid: String, // 대화 저장용 고유값. 초기화·AI 변경 시 새로 만듦
    val connectionId: String,
    val model: String = "",
    val effort: String = "",
    val role: String = "",
    val started: Boolean = false,
    val conversationUrl: String = "",
    val history: List<ChatMessage> = emptyList(),
    val worktreePath: String = "",
    val worktreeBranch: String = "",
    val worktreeBaseDir: String = ""
) {
    fun resetConversation(newUid: String): SubAgentConfig =
        copy(
            uid = newUid,
            started = false,
            conversationUrl = "",
            history = emptyList(),
            worktreePath = "",
            worktreeBranch = "",
            worktreeBaseDir = ""
        )
}

@Serializable
data class AgentSession(
    val id: String,
    val projectId: String,
    val title: String,
    val connectionId: String? = null,
    val selectedModel: String = "",
    val selectedEffort: String = "",
    val worktreePath: String = "",
    val webConversationUrl: String = "",
    val cliSessionId: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val isOrchestration: Boolean = false,
    val subConnectionId: String? = null,
    val subModel: String = "",
    val subEffort: String = "",
    val maxDelegationRounds: Int = 3,
    val subagentSensitivity: String = "medium", // low, medium, high
    val skipPermissions: Boolean = false,
    val subagentRuns: List<SubagentRun> = emptyList(),
    val subAgents: List<SubAgentConfig> = emptyList(),
    /** 로컬 브릿지에서 돌고 있는 작업의 요청 ID. 앱을 다시 켜면 이 값으로 브릿지에 물어 이어받음 (끝나면 비움) */
    val pendingRequestId: String = "",
    /** 응답 중 쌓인 대기열 명령. 앱을 꺼도 유지되도록 세션과 함께 디스크에 저장 */
    val queuedPrompts: List<String> = emptyList()
) {
    /** 서브 목록. 예전(서브 연결 하나) 세션은 서브 1개로 옮겨서 사용 */
    fun effectiveSubAgents(): List<SubAgentConfig> {
        if (subAgents.isNotEmpty()) return subAgents
        val conn = subConnectionId ?: connectionId ?: return emptyList()
        return listOf(SubAgentConfig(id = "s1", uid = "legacy-$id", connectionId = conn, model = subModel, effort = subEffort))
    }
}
