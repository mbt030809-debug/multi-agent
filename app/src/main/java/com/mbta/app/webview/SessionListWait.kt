package com.mbta.app.webview

/** 기존 세션 목록을 얼마나 더 기다릴지 (안드로이드와 분리해 테스트 가능) */
internal object SessionListWait {
    /** 페이지가 끝내 열리지 않을 때의 한도 */
    const val MAX_TOTAL_MS = 35_000L
    /** 페이지가 열린 뒤 목록이 그려지기를 기다리는 시간 */
    const val AFTER_LOAD_MS = 12_000L
    const val STEP_MS = 500L
    /** 목록 버튼을 못 찾았을 때 다시 찾는 간격 */
    const val SIDEBAR_RETRY_MS = 2_000L

    /** afterLoadMs 가 null 이면 아직 페이지가 열리지 않음 */
    fun giveUp(totalMs: Long, afterLoadMs: Long?, loadFailed: Boolean): Boolean =
        loadFailed || totalMs >= MAX_TOTAL_MS || (afterLoadMs != null && afterLoadMs >= AFTER_LOAD_MS)
}
