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

/** 질문 카드에서 보낸 답을 보여 주는 내 말풍선의 id 앞부분. 진행 중인 턴에 이미 전한 답이라 재시도 때 다시 보낼 글이 아님 */
const val QUESTION_ANSWER_ID_PREFIX = "qa_"

/** 사용자가 보낸 요청 글인지 (질문 카드의 답은 요청이 아니라 진행 중인 턴의 일부) */
val ChatMessage.isUserRequest: Boolean
    get() = role == MessageRole.USER && !id.startsWith(QUESTION_ANSWER_ID_PREFIX)

@Serializable
data class ChatMessage(
    val id: String,
    val role: MessageRole,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    /** 글을 보낸 때부터 이 답을 받기까지 걸린 시간. 0 이면 모름 */
    val elapsedMs: Long = 0L,
    val agentName: String = "",
    val isError: Boolean = false,
    /** 실제 AI에게 전송된 최종 프롬프트 원문 (송신 RAW 보기용) */
    val rawPrompt: String = ""
)

@Serializable
data class AgentSession(
    val id: String,
    val projectId: String = "default",
    val title: String,
    val connectionId: String? = null,
    val selectedModel: String = "",
    val selectedEffort: String = "",
    /** 세션이 직접 소유하는 작업 폴더 경로 (같은 폴더를 써도 세션은 따로 보임) */
    val workDir: String = "",
    val worktreePath: String = "",
    val webConversationUrl: String = "",
    val cliSessionId: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val maxDelegationRounds: Int = 3,
    val subagentSensitivity: String = "medium", // low, medium, high
    val skipPermissions: Boolean = false,
    /** 로컬 브릿지에서 돌고 있는 작업의 요청 ID. 앱을 다시 켜면 이 값으로 브릿지에 물어 이어받음 (끝나면 비움) */
    val pendingRequestId: String = "",
    /** 응답 중 쌓인 대기열 명령. 앱을 꺼도 유지되도록 세션과 함께 디스크에 저장 */
    val queuedPrompts: List<String> = emptyList(),
    /** [queuedPrompts] 각 항목이 오케 보내기(true)인지 일반 보내기(false)인지. 예전 저장분은 비어 있고, 모자란 만큼 일반으로 봄 */
    val queuedOrchFlags: List<Boolean> = emptyList(),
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
    /** 앱이 대화 내용에 맞춰 붙인 이름. [title] 과 같으면 사용자가 고치지 않은 것 */
    val autoTitle: String = "",
    /** 폴더 메인창의 AI·모델을 사용자가 골랐는지. 아니고 대화도 없으면 열 때 물어봄 */
    val mainAiChosen: Boolean = false,
    /** 다른 AI 로 바꾼 뒤 아직 원문을 넘기지 않음. 다음 전송에 앞 대화 원문을 붙이고, 답을 받으면 끔 */
    val carryTranscript: Boolean = false,
    /**
     * 압축·대화 비우기 뒤 아직 새 대화로 보내지 않음. 다음 전송은 웹 창·브리지 대화를 이어가지 않고 새로 시작하며
     * (AgentRequest.newConversation), 첫 답을 받으면 끔. 예전 저장분은 기본값 false
     */
    val freshConversation: Boolean = false,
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

/** 최상단 탭·사이드바 표시 단위: 세션 하나, 또는 오케 폴더의 메인창 카드([FolderGroup], sessions 는 늘 비어 있음) */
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

enum class A2UiDensity {
    /** 좁게 (조밀한 여백·작은 버튼 높이) */
    COMPACT,
    /** 보통 (기본 여백) */
    NORMAL,
    /** 넓게 (여유 있는 여백) */
    RELAXED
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
 * 세션은 같은 작업 폴더를 써도 합치지 않고 하나씩 보인다. 오케 폴더([orchFolders])에는 메인창을 여는 카드를 따로 하나 두며,
 * 위치는 그 폴더의 첫 세션 앞(보이는 세션이 없으면 끝). 카드는 세션을 담지 않는다.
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
    fun orchCard(fk: String) = SessionNavEntry.FolderGroup(fk, folderDisplayName(fk), emptyList())
    val emittedFolders = mutableSetOf<String>()
    val rawEntries = mutableListOf<SessionNavEntry>()
    sessions.filterNot { it.isFolderMain }.forEach { s ->
        val fk = s.groupFolderKey()
        if (fk.isNotBlank() && fk in orchFolders && emittedFolders.add(fk)) rawEntries.add(orchCard(fk))
        rawEntries.add(SessionNavEntry.Single(s))
    }
    orchFolders.filter { it.isNotBlank() && it !in emittedFolders }.forEach { rawEntries.add(orchCard(it)) }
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
 * 오케 메인창 카드는 위치를 따로 저장하지 않으므로, 카드를 옮기면 그 폴더의 세션들을 함께 옮긴다. 세션을 옮기면 그 세션만 옮긴다.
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
    val movedFolder = (moved as? SessionNavEntry.FolderGroup)?.folderKey
    val reordered = mutable.flatMap { e ->
        when (e) {
            is SessionNavEntry.Single -> if (e.session.groupFolderKey() == movedFolder) emptyList() else listOf(e.session)
            is SessionNavEntry.FolderGroup ->
                if (e.folderKey != movedFolder) emptyList()
                else sessions.filter { !it.isFolderMain && it.groupFolderKey() == movedFolder }
        }
    }
    // 목록 항목에 안 보이는 세션(폴더 메인 등)은 빠뜨리지 않고 뒤에 그대로 둠 (끌어 옮기면 폴더 메인이 지워지던 문제)
    val shown = reordered.map { it.id }.toSet()
    return reordered + sessions.filter { it.id !in shown }
}

val attMarkerRegex = Regex("<<ATT>>([\\s\\S]*?)<</ATT>>")

fun stripAttMarker(text: String): String = text.replace(attMarkerRegex, "").trim()
