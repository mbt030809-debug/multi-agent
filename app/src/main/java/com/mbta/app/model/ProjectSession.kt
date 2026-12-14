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
    val isError: Boolean = false,
    /** 실제 AI에게 전송된 최종 프롬프트 원문 (송신 RAW 보기용) */
    val rawPrompt: String = ""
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
    // 대화만 새로 시작. 워크트리는 그대로 이어 씀 (비우면 다음 실행에서 새로 만들어 옛 것이 쌓임)
    fun resetConversation(newUid: String): SubAgentConfig =
        copy(
            uid = newUid,
            started = false,
            conversationUrl = "",
            history = emptyList()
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
    /** 오케 v2 (기능 플래그, 기본 꺼짐). 폴더 메인 세션 단위. 예전 저장분은 기본값 false */
    val orchV2: Boolean = false,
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
    val queuedPrompts: List<String> = emptyList(),
    /** 좌측 핀 고정 순서 (0이면 미고정, >0이면 고정 시각 ms — 오름차순으로 유저가 고정한 순서 유지) */
    val pinnedOrder: Long = 0L,
    /** 세션의 역할(예: UI 수정, 백엔드). 자동 요약되거나 유저가 직접 지정한다 */
    val role: String = "",
    /** 유저가 역할을 직접 지정했는지 여부 (true면 자동 역할 요약으로 덮어쓰지 않음) */
    val rolePinnedByUser: Boolean = false,
    /** 폴더 전용 메인창의 숨겨진 백업 세션 여부 (세션 목록·폴더 트리에 표시하지 않음) */
    val isFolderMain: Boolean = false,
    /** 자동 역할을 만든 방식의 번호. 낮으면 다음 답변 때 다시 만듦 */
    val autoRoleVersion: Int = 0,
    /** 폴더 메인창의 AI·모델을 사용자가 골랐는지. 아니고 대화도 없으면 열 때 물어봄 */
    val mainAiChosen: Boolean = false,
    /** 다른 AI 로 바꾼 뒤 아직 원문을 넘기지 않음. 다음 전송에 앞 대화 원문을 붙이고, 답을 받으면 끔 */
    val carryTranscript: Boolean = false,
    /**
     * 압축·대화 비우기 뒤 아직 새 대화로 보내지 않음. 다음 전송은 웹 창·브리지 대화를 이어가지 않고 새로 시작하며
     * (AgentRequest.newConversation), 첫 답을 받으면 끔. 예전 저장분은 기본값 false
     */
    val freshConversation: Boolean = false,
    /** 폴더 메인창에만 있는 프로젝트 흐름 차트와 직전 모습 */
    val flowChart: FlowChart? = null,
    val prevFlowChart: FlowChart? = null,
    /** 메인 계획·취합 요청이 한도 초과로 멈춘 경우 다시 보낼 시각(epoch ms, 0 이면 없음)과 원래 지시, 한도 재개 횟수 */
    val limitResumeAt: Long = 0L,
    val limitResumeText: String = "",
    val limitResumeTries: Int = 0,
    /** 취합·평가가 끝나 탭 목록에서 숨긴 아카이브 서브 세션 여부 (이력은 보존, 예전 저장분은 기본값 false) */
    val archived: Boolean = false
) {
    val isPinned: Boolean get() = pinnedOrder > 0L

    /** 최근 활동 시각 (마지막 메시지 시각, 없으면 생성 시각) */
    fun lastActivityTimestamp(): Long = messages.lastOrNull()?.timestamp ?: createdAt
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

enum class SessionSortMode {
    /** 최근 작업(마지막 메시지) 순 */
    RECENT,
    /** 이름순 (가나다·ABC) */
    NAME,
    /** 유저 자유 (드래그앤드롭 순서) */
    MANUAL
}

/** 세션 목록을 핀 우선(고정한 순서) + 선택한 정렬 방식으로 정렬 */
fun sortSessions(sessions: List<AgentSession>, sortMode: SessionSortMode): List<AgentSession> {
    val indexed = sessions.withIndex().toList()
    val pinned = indexed.filter { it.value.isPinned }.sortedBy { it.value.pinnedOrder }
    val unpinned = indexed.filterNot { it.value.isPinned }
    val sortedUnpinned = when (sortMode) {
        SessionSortMode.RECENT -> unpinned.sortedByDescending { it.value.lastActivityTimestamp() }
        SessionSortMode.NAME -> unpinned.sortedBy { it.value.title.lowercase() }
        SessionSortMode.MANUAL -> unpinned
    }
    return (pinned + sortedUnpinned).map { it.value }
}

/** 오케 폴더(메인 AI 를 고른 폴더 메인이 있는 폴더)의 폴더 키. [sessions] 에 폴더 메인이 들어 있어야 함 */
fun orchFolderKeys(sessions: List<AgentSession>): Set<String> =
    sessions.filter { isOrchMain(it) }.map { it.groupFolderKey() }.filter { it.isNotBlank() }.toSet()

/**
 * 같은 작업 폴더를 쓰는 세션이 2개 이상이면 하나의 폴더 그룹으로 묶고,
 * 1개이거나 폴더가 비어 있으면 최상단에 단독 세션 그대로 둔다.
 * 오케 폴더([orchFolders])는 보이는 서브가 1개 이하여도 폴더 그룹으로 둔다. 메인창은 폴더를 눌러서만 열리므로,
 * 단독 세션으로 풀리면 메인창에 갈 길이 없어짐(서브가 하나도 안 보이면 빈 폴더 그룹을 끝에 둠).
 * 핀 고정된 항목은 항상 좌측에 유저가 고정한 순서대로 배치되며, 나머지는 [sortMode] 에 따라 정렬된다.
 */
fun groupSessionsByFolder(
    sessions: List<AgentSession>,
    sortMode: SessionSortMode = SessionSortMode.MANUAL,
    orchFolders: Set<String> = orchFolderKeys(sessions),
    folderMainRecent: Map<String, Long> = emptyMap()
): List<SessionNavEntry> {
    val mainRecentByFolder = LinkedHashMap<String, Long>(folderMainRecent)
    sessions.filter { it.isFolderMain }.forEach { m ->
        val fk = m.groupFolderKey()
        if (fk.isNotBlank()) {
            val ts = m.lastActivityTimestamp()
            val prev = mainRecentByFolder[fk] ?: 0L
            if (ts > prev) mainRecentByFolder[fk] = ts
        }
    }
    val visibleSessions = sessions.filterNot { it.isFolderMain }
    val byFolder = LinkedHashMap<String, MutableList<AgentSession>>()
    visibleSessions.forEach { s ->
        val fk = s.groupFolderKey()
        if (fk.isNotBlank()) byFolder.getOrPut(fk) { mutableListOf() }.add(s)
    }
    val emittedFolders = mutableSetOf<String>()
    val rawEntries = mutableListOf<SessionNavEntry>()
    visibleSessions.forEach { s ->
        val fk = s.groupFolderKey()
        val group = if (fk.isNotBlank()) byFolder[fk] else null
        if (group != null && (group.size >= 2 || fk in orchFolders)) {
            if (emittedFolders.add(fk)) {
                rawEntries.add(SessionNavEntry.FolderGroup(fk, folderDisplayName(fk), sortSessions(group, sortMode)))
            }
        } else {
            rawEntries.add(SessionNavEntry.Single(s))
        }
    }
    orchFolders.filter { it.isNotBlank() && it !in emittedFolders }.forEach { fk ->
        rawEntries.add(SessionNavEntry.FolderGroup(fk, folderDisplayName(fk), emptyList()))
    }
    fun entryPinOrder(e: SessionNavEntry): Long = when (e) {
        is SessionNavEntry.Single -> if (e.session.isPinned) e.session.pinnedOrder else Long.MAX_VALUE
        is SessionNavEntry.FolderGroup -> e.sessions.filter { it.isPinned }.minOfOrNull { it.pinnedOrder } ?: Long.MAX_VALUE
    }
    fun entryRecent(e: SessionNavEntry): Long = when (e) {
        is SessionNavEntry.Single -> e.session.lastActivityTimestamp()
        is SessionNavEntry.FolderGroup -> maxOf(
            e.sessions.maxOfOrNull { it.lastActivityTimestamp() } ?: 0L,
            mainRecentByFolder[e.folderKey] ?: 0L
        )
    }
    fun entryName(e: SessionNavEntry): String = when (e) {
        is SessionNavEntry.Single -> e.session.title.lowercase()
        is SessionNavEntry.FolderGroup -> e.label.lowercase()
    }
    val pinnedEntries = rawEntries.filter { entryPinOrder(it) != Long.MAX_VALUE }.sortedBy { entryPinOrder(it) }
    val unpinnedEntries = rawEntries.filter { entryPinOrder(it) == Long.MAX_VALUE }
    val sortedUnpinned = when (sortMode) {
        SessionSortMode.RECENT -> unpinnedEntries.sortedByDescending { entryRecent(it) }
        SessionSortMode.NAME -> unpinnedEntries.sortedBy { entryName(it) }
        SessionSortMode.MANUAL -> unpinnedEntries
    }
    return pinnedEntries + sortedUnpinned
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
    val reordered = mutable.flatMap { e ->
        when (e) {
            is SessionNavEntry.Single -> listOf(e.session)
            is SessionNavEntry.FolderGroup -> e.sessions
        }
    }
    // 목록 항목에 안 보이는 세션(폴더 메인 등)은 빠뜨리지 않고 뒤에 그대로 둠 (끌어 옮기면 폴더 메인이 지워지던 문제)
    val shown = reordered.map { it.id }.toSet()
    return reordered + sessions.filter { it.id !in shown }
}

val attMarkerRegex = Regex("<<ATT>>([\\s\\S]*?)<</ATT>>")

fun stripAttMarker(text: String): String = text.replace(attMarkerRegex, "").trim()
