package com.mbta.app.webview

/** 사용자가 모델·effort 선택창이나 기존 세션 목록을 열 때 웹을 새로 불러올지 판단 */
internal object WebRefreshPolicy {
    /** 방금 연 화면은 다시 불러오지 않음 (모델 선택 직후 effort 를 여는 경우 등) */
    const val FRESH_MS = 5_000L
    /** 새로고침한 화면이 열리기를 기다리는 최대 시간 */
    const val LOAD_TIMEOUT_MS = 30_000L

    enum class Action {
        /** 창이 없어 새로 만듦 */
        CREATE,
        /** 이미 불러오는 중이라 끝나기만 기다림 */
        WAIT,
        /** 지금 화면을 그대로 읽음 */
        KEEP,
        RELOAD
    }

    fun decide(
        exists: Boolean,
        loaded: Boolean,
        failed: Boolean,
        loadedAgoMs: Long,
        busy: Boolean,
        hasQuestion: Boolean
    ): Action = when {
        !exists -> Action.CREATE
        // 답변 중이거나 질문 카드가 떠 있으면 새로 불러오면 잃는 것이 있음
        busy || hasQuestion -> Action.KEEP
        failed -> Action.RELOAD
        !loaded -> Action.WAIT
        loadedAgoMs < FRESH_MS -> Action.KEEP
        else -> Action.RELOAD
    }
}
