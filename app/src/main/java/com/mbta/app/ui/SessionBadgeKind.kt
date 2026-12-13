package com.mbta.app.ui

/** 세션카드·탭 상태 마크의 종류. 위쪽일수록 우선 (완료 미확인이 쉬는 표시에 가려지지 않음) */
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

internal fun sessionBadgeKind(isWorking: Boolean, isError: Boolean, hasQuestion: Boolean, unreadDone: Boolean): SessionBadgeKind = when {
    isWorking -> SessionBadgeKind.WORKING
    isError -> SessionBadgeKind.ERROR
    hasQuestion -> SessionBadgeKind.QUESTION
    unreadDone -> SessionBadgeKind.DONE_NEW
    else -> SessionBadgeKind.IDLE
}
