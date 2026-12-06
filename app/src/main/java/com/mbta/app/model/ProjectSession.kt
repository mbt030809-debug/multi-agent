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
    val projectId: String = "default",
    val title: String,
    val connectionId: String? = null,
    val selectedModel: String = "",
    val selectedEffort: String = "",
    /** 세션이 직접 소유하는 작업 폴더 경로 (같은 폴더를 쓰는 세션끼리 자동으로 묶임) */
    val workDir: String = "",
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
    /** 실제 작업 경로 (워크트리가 있으면 워크트리, 없으면 세션 작업 폴더) */
    fun effectiveWorkDir(fallback: String = ""): String =
        worktreePath.ifBlank { workDir.ifBlank { fallback } }.trim()

    /** 같은 폴더 묶음 기준 경로 (워크트리가 아닌 기본 작업 폴더 우선) */
    fun groupFolderKey(): String =
        normalizedFolderKey(workDir.ifBlank { worktreePath })

    /** 서브 목록. 예전(서브 연결 하나) 세션은 서브 1개로 옮겨서 사용 */
    fun effectiveSubAgents(): List<SubAgentConfig> {
        if (subAgents.isNotEmpty()) return subAgents
        val conn = subConnectionId ?: connectionId ?: return emptyList()
        return listOf(SubAgentConfig(id = "s1", uid = "legacy-$id", connectionId = conn, model = subModel, effort = subEffort))
    }
}

/** 같은 폴더로 묶기 위한 정규화 키 (끝 슬래시 제거, 빈 값이면 "") */
fun normalizedFolderKey(path: String): String =
    path.trim().trimEnd('/')

/** 폴더 경로에서 짧은 표시 이름 추출 (예: ~/MbtA -> MbtA) */
fun folderDisplayName(path: String): String {
    val norm = normalizedFolderKey(path)
    if (norm.isBlank()) return ""
    return norm.substringAfterLast('/').ifBlank { norm }
}

/** 최상단 탭·사이드바 표시 단위: 단독 세션 또는 같은 폴더(2개 이상) 묶음 */
sealed class SessionNavEntry {
    abstract val key: String
    data class Single(val session: AgentSession) : SessionNavEntry() {
        override val key: String = "s:${session.id}"
    }
    data class FolderGroup(val folderKey: String, val label: String, val sessions: List<AgentSession>) : SessionNavEntry() {
        override val key: String = "f:$folderKey"
    }
}

/**
 * 같은 작업 폴더를 쓰는 세션이 2개 이상이면 하나의 폴더 그룹으로 묶고,
 * 1개이거나 폴더가 비어 있으면 최상단에 단독 세션 그대로 둔다.
 */
fun groupSessionsByFolder(sessions: List<AgentSession>): List<SessionNavEntry> {
    val byFolder = LinkedHashMap<String, MutableList<AgentSession>>()
    sessions.forEach { s ->
        val fk = s.groupFolderKey()
        if (fk.isNotBlank()) byFolder.getOrPut(fk) { mutableListOf() }.add(s)
    }
    val emittedFolders = mutableSetOf<String>()
    val result = mutableListOf<SessionNavEntry>()
    sessions.forEach { s ->
        val fk = s.groupFolderKey()
        val group = if (fk.isNotBlank()) byFolder[fk] else null
        if (group != null && group.size >= 2) {
            if (emittedFolders.add(fk)) {
                result.add(SessionNavEntry.FolderGroup(fk, folderDisplayName(fk), group.toList()))
            }
        } else {
            result.add(SessionNavEntry.Single(s))
        }
    }
    return result
}

/**
 * 상단 탭/사이드바의 navEntry 키("s:<id>" 또는 "f:<folderKey>") 기준으로 드래그 순서 변경.
 * 폴더 그룹을 옮길 때는 같은 폴더에 속한 모든 세션을 함께 이동해 양방향 드래그가 자연스럽게 동작한다.
 */
fun reorderSessionsByNavKey(sessions: List<AgentSession>, fromKey: String, toKey: String): List<AgentSession> {
    if (fromKey == toKey) return sessions
    val entries = groupSessionsByFolder(sessions)
    val fromIdx = entries.indexOfFirst { it.key == fromKey }
    val toIdx = entries.indexOfFirst { it.key == toKey }
    if (fromIdx < 0 || toIdx < 0) return sessions
    val mutable = entries.toMutableList()
    val moved = mutable.removeAt(fromIdx)
    mutable.add(toIdx, moved)
    return mutable.flatMap { e ->
        when (e) {
            is SessionNavEntry.Single -> listOf(e.session)
            is SessionNavEntry.FolderGroup -> e.sessions
        }
    }
}

val attMarkerRegex = Regex("<<ATT>>([\\s\\S]*?)<</ATT>>")

fun stripAttMarker(text: String): String = text.replace(attMarkerRegex, "").trim()
