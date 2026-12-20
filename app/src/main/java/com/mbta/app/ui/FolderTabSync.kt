package com.mbta.app.ui

import com.mbta.app.chat.DEFERRED_RESUME_PREFIX
import com.mbta.app.model.AgentSession
import com.mbta.app.model.SessionNavEntry
import com.mbta.app.model.normalizedFolderKey

/**
 * 폴더 탭을 펼칠 때 본문에 보일 세션 ID. 본문이 이미 이 폴더(메인창 포함)를 보이면 null(그대로 둠).
 * 마지막으로 보던 이 폴더의 세션, 없으면 첫 세션. 실행 중인 다른 세션은 화면만 바뀌고 작업은 그대로 둠
 */
internal fun folderBodyTarget(
    folderKey: String,
    folderSessions: List<AgentSession>,
    activeFolderKey: String?,
    currentId: String?,
    lastSeenId: String?
): String? {
    if (activeFolderKey == folderKey) return null
    if (activeFolderKey == null && folderSessions.any { it.id == currentId }) return null
    return folderSessions.find { it.id == lastSeenId }?.id ?: folderSessions.firstOrNull()?.id
}

/**
 * 본문이 바뀐 뒤의 펼친 폴더 탭. 펼친 탭이 없으면 그대로(null).
 * 있으면 본문이 속한 폴더로 맞춤 (폴더 메인창이면 그 폴더, 단독 세션이면 접음)
 */
/** 화면에 펼쳐 보일 폴더. 오케 폴더는 펼치지 않음(서브 탭 없이 흐름도에서 서브를 엶) */
internal fun visibleExpandedFolder(expanded: String?, isOrch: (String) -> Boolean): String? = expanded?.takeUnless(isOrch)

internal fun syncedExpandedFolder(
    expanded: String?,
    activeFolderKey: String?,
    currentId: String?,
    groups: List<SessionNavEntry.FolderGroup>
): String? {
    if (expanded == null) return null
    return activeFolderKey ?: groups.find { g -> g.sessions.any { it.id == currentId } }?.folderKey
}

/**
 * 폴더가 오케인지: 폴더 메인창이 있고 메인 AI 를 골랐으면(또는 예전 대화가 있으면) 오케.
 * 메인이 없으면 같은 폴더 세션 모음일 뿐이고, 메인창 입력은 메인을 정하기 전까지 막힘
 */
internal fun isFolderOrch(main: AgentSession?): Boolean = com.mbta.app.model.isOrchMain(main)

/**
 * 폴더 메인창으로 보일 오케 메인 (없으면 null). 펼친 폴더 키만으로 찾고 폴더 묶음(서브 2개 이상)이 있는지는 보지 않음.
 * 예전에는 묶음에서 찾아, 보이는 서브가 1개 이하인 오케 폴더는 메인창이 안 열리고 '← 메인'도 아무 일을 안 했음
 */
internal fun orchFolderMain(folderKey: String?, sessions: List<AgentSession>): AgentSession? {
    val key = folderKey?.let { normalizedFolderKey(it) }?.ifBlank { null } ?: return null
    return sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == key }?.takeIf { isFolderOrch(it) }
}

/**
 * 앱을 켰을 때 처음 열 폴더 메인창의 폴더 키 (없으면 null = 세션 화면).
 * 저장된 폴더 키나 저장된 선택(메인 자신)이 오케 메인일 때만 메인창. 오케 폴더의 다른 세션은 그 세션 화면을 연다.
 */
internal fun startupFolderKey(
    savedFolderKey: String,
    savedSessionId: String,
    sessions: List<AgentSession>
): String? {
    fun orchFolder(key: String): String? = orchFolderMain(key, sessions)?.groupFolderKey()
    orchFolder(savedFolderKey)?.let { return it }
    return sessions.firstOrNull { it.id == savedSessionId && it.isFolderMain }?.let { orchFolder(it.groupFolderKey()) }
}

/**
 * 알림을 눌렀을 때 열 폴더 메인창의 폴더 키 (null 이면 그 세션 화면).
 * 폴더 메인의 알림(오케 완료·오류)만 메인창. 그 밖의 세션은 같은 폴더여도 그 세션을 연다.
 */
internal fun notificationFolderKey(targetId: String, sessions: List<AgentSession>): String? =
    sessions.firstOrNull { it.id == targetId && it.isFolderMain }?.groupFolderKey()?.ifBlank { null }
