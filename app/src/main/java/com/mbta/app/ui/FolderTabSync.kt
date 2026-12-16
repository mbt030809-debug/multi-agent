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
 * 질문 답을 받은 서브가 끝났을 때 메인에게 자동으로 보내는 글. [failed] 면 막힘·실패로 끝난 것,
 * [merged] 면 앞서 보관한 라운드 결과와 합쳐 한 번에 취합(결과는 보관분에 있어 글에 안 붙임)
 */
internal fun subAnsweredNote(subTitle: String, result: String, failed: Boolean = false, merged: Boolean = false): String {
    val head = "$DEFERRED_RESUME_PREFIX$subTitle' 가 질문에 답을 받고 " + if (failed) "막힘·실패로 끝났습니다." else "작업을 마쳤습니다."
    return if (merged) "$head 보관해 둔 이번 라운드 결과와 합쳐 취합합니다."
    else head + (if (failed) " 결과를 보고 취합하거나 사용자에게 확인이 필요한 점을 보고하세요." else " 결과를 취합해 남은 작업을 이어서 진행하세요.") +
        "\n\n[서브 결과]\n${result.take(2500)}"
}

/**
 * 앱을 켰을 때 처음 열 폴더 메인창의 폴더 키 (없으면 null = 세션 화면).
 * - 저장된 폴더 키가 오케 폴더(메인 AI 를 고른 폴더)면 그 메인창을 다시 연다.
 * - 아니면 세션 화면이 실제로 보일 세션으로 정한다. 저장된 선택이 오케 폴더의 메인이거나 서브면 그 폴더 메인창.
 *   저장된 선택이 없거나 지워졌거나 연결이 꺼져 [shownSessions] 의 첫 세션이 보이게 될 때도 같은 규칙을 쓴다
 *   (예전에는 이 경우를 보지 않아, 첫 세션이 오케 서브면 서브 창으로 시작했음).
 * [shownSessions] 는 세션 화면이 고를 수 있는 세션(폴더 메인 제외, 켜진 연결)이며 순서대로 첫 세션을 대신 보인다.
 */
internal fun startupFolderKey(
    savedFolderKey: String,
    savedSessionId: String,
    sessions: List<AgentSession>,
    shownSessions: List<AgentSession> = sessions.filterNot { it.isFolderMain }
): String? {
    fun orchFolder(key: String): String? =
        key.takeIf { k -> k.isNotBlank() && isFolderOrch(sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == k }) }
    if (savedFolderKey.isNotBlank()) orchFolder(normalizedFolderKey(savedFolderKey))?.let { return it }
    val saved = sessions.firstOrNull { it.id == savedSessionId }
    val shown = saved?.takeIf { it.isFolderMain || shownSessions.any { s -> s.id == it.id } } ?: shownSessions.firstOrNull() ?: return null
    return orchFolder(shown.groupFolderKey())
}

/**
 * 알림을 눌렀을 때 열 폴더 메인창의 폴더 키 (null 이면 그 세션 화면).
 * - 폴더 메인의 알림(오케 완료·오류·서브 질문)은 그 메인창. 폴더 메인은 세션 화면에 없어서, 예전에는 세션 화면이
 *   첫 세션(대개 오케 서브)을 대신 보였음.
 * - 오케 폴더의 서브 알림(응답 완료·질문·권한)도 메인창. 서브 질문은 메인창의 바로가기로 들어가 답하고,
 *   알림 버튼 답은 화면과 상관없이 그 서브로 보낸다.
 */
internal fun notificationFolderKey(targetId: String, sessions: List<AgentSession>): String? {
    val target = sessions.firstOrNull { it.id == targetId } ?: return null
    val folder = target.groupFolderKey().ifBlank { return null }
    return when {
        target.isFolderMain -> folder
        sessions.any { it.id != target.id && it.groupFolderKey() == folder && isFolderOrch(it) } -> folder
        else -> null
    }
}
