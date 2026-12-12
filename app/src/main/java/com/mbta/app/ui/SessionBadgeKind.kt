package com.mbta.app.ui

/** 세션카드·탭 상태 마크의 종류. 위쪽일수록 우선 (완료 미확인이 쉬는 표시에 가려지지 않음) */
internal enum class SessionBadgeKind { WORKING, ERROR, QUESTION, DONE_NEW, IDLE }

/**
 * 세션 상태 → 마크 종류 (순수 함수, 세션 하나의 마크와 폴더 묶음 마크가 같이 씀).
 * 진행 중 > 오류 > 질문 > 완료 미확인(초록 체크) > 그 밖(확인함·대기: 회색 달)
 */
internal fun sessionBadgeKind(isWorking: Boolean, isError: Boolean, hasQuestion: Boolean, unreadDone: Boolean): SessionBadgeKind = when {
    isWorking -> SessionBadgeKind.WORKING
    isError -> SessionBadgeKind.ERROR
    hasQuestion -> SessionBadgeKind.QUESTION
    unreadDone -> SessionBadgeKind.DONE_NEW
    else -> SessionBadgeKind.IDLE
}
