package com.mbta.app.ui

/** 한도가 다 찬 연결. MainScreen 이 사용량 조회 값으로 갱신하고, 마크가 구독함 */
internal object LimitedConnections {
    val ids = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    fun has(connectionId: String?): Boolean = connectionId != null && ids[connectionId] == true
}

/** 세션카드·탭 상태 마크의 종류 (ERROR 는 `!` = 5시간·주간 한도 소진). 위쪽일수록 우선 (완료 미확인이 쉬는 표시에 가려지지 않음) */
internal enum class SessionBadgeKind { WORKING, ERROR, QUESTION, DONE_NEW, IDLE }

/**
 * 세션 상태 → 마크 종류 (순수 함수, 세션 하나의 마크와 폴더 묶음 마크가 같이 씀).
 * 진행 중 > 오류 > 질문 > 완료 미확인(초록 체크) > 그 밖(확인함·대기: 회색 달)
 */
/**
 * 폴더 묶음 마크에 올릴 상태들을 우선순위대로(진행 · 질문 · 오류 · 새 결과). 일하는 세션이 하나라도 있으면 '새 결과'(초록)는 올리지 않음 — 작업 중이 우선
 */
internal fun folderGroupKinds(kinds: List<SessionBadgeKind>): List<SessionBadgeKind> {
    val present = kinds.toSet()
    return listOf(SessionBadgeKind.WORKING, SessionBadgeKind.QUESTION, SessionBadgeKind.ERROR, SessionBadgeKind.DONE_NEW)
        .filter { k -> k in present && !(k == SessionBadgeKind.DONE_NEW && SessionBadgeKind.WORKING in present) }
}

internal fun sessionBadgeKind(isWorking: Boolean, limitHit: Boolean, hasQuestion: Boolean, unreadDone: Boolean): SessionBadgeKind = when {
    isWorking -> SessionBadgeKind.WORKING
    limitHit -> SessionBadgeKind.ERROR
    hasQuestion -> SessionBadgeKind.QUESTION
    unreadDone -> SessionBadgeKind.DONE_NEW
    else -> SessionBadgeKind.IDLE
}

/**
 * 오케 v2 작업(레인) 상태 → 마크 종류. 폴더 탭과 상단 보드가 같이 씀 (규칙이 두 곳에 따로 있어 어긋나던 것을 한 곳으로).
 * 재시도(RETRYING)는 앱이 알아서 다시 보내는 중이라 사용자가 할 일이 없으므로 오류(!)가 아니라 진행 중. 사용자 조치가 필요한 것만 !·? 로 올림
 */
internal fun laneBadgeKind(stateName: String): SessionBadgeKind = when (stateName) {
    "RUNNING", "RETRYING" -> SessionBadgeKind.WORKING
    "FAILED" -> SessionBadgeKind.ERROR
    "WAITING_USER", "WAITING_APPROVAL" -> SessionBadgeKind.QUESTION
    "DONE" -> SessionBadgeKind.DONE_NEW
    else -> SessionBadgeKind.IDLE
}
