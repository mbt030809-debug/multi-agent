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
 * - 저장된 폴더 키가 없는데 저장된 선택이 오케 폴더의 서브(또는 메인)면 그 폴더 메인창을 연다.
 *   서브를 열어 둔 채 나간 것도 여기서는 메인창으로 돌아간다. 알림으로 서브를 여는 경우는 앱 실행 뒤 알림 처리가 바꿈.
 */
internal fun startupFolderKey(savedFolderKey: String, savedSessionId: String, sessions: List<AgentSession>): String? {
    fun orchFolder(key: String): String? =
        key.takeIf { k -> isFolderOrch(sessions.firstOrNull { it.isFolderMain && it.groupFolderKey() == k }) }
    if (savedFolderKey.isNotBlank()) return orchFolder(normalizedFolderKey(savedFolderKey))
    val saved = sessions.firstOrNull { it.id == savedSessionId } ?: return null
    val folder = saved.groupFolderKey()
    if (folder.isBlank()) return null
    return orchFolder(folder)
}
