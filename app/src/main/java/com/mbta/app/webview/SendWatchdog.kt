package com.mbta.app.webview

/**
 * 웹 전송 감시 판정 (안드로이드 의존 없음). 페이지 JS 가 멈추거나 조용해도 요청이 끝나게 함.
 * 시각은 단조 시계(ms, `SystemClock.elapsedRealtime`)
 */
internal class SendWatchdog(
    startedAt: Long,
    private val confirmLimitMs: Long = CONFIRM_LIMIT_MS,
    private val silentLimitMs: Long = SILENT_LIMIT_MS
) {
    enum class Verdict { WAIT, NOT_SENT, SILENT }

    var confirmed = false
        private set
    private var waitingSince = startedAt
    private var heardAt = startedAt
    private var tickedAt = startedAt

    /** 페이지 상태를 읽음. [sent] 내 글이 올라간 것이 확인됨, [hold] 앞 작업이 생성 중이라 내 글이 아직 뒤에 있음 */
    fun onState(now: Long, sent: Boolean, hold: Boolean) {
        heardAt = now
        if (sent) confirmed = true
        if (hold) waitingSince = now
    }

    /** 답 글이 들어옴 */
    fun onChunk(now: Long) {
        heardAt = now
        confirmed = true
    }

    fun judge(now: Long): Verdict {
        // 기기가 잠들어 감시가 멈춰 있었으면, 깨어난 뒤 페이지가 답할 틈을 주고 판정
        if (now - tickedAt > SLEEP_GAP_MS) {
            waitingSince = maxOf(waitingSince, now - confirmLimitMs + WAKE_GRACE_MS)
            heardAt = maxOf(heardAt, now - silentLimitMs + WAKE_GRACE_MS)
        }
        tickedAt = now
        return when {
            !confirmed && now - waitingSince >= confirmLimitMs -> Verdict.NOT_SENT
            confirmed && now - heardAt >= silentLimitMs -> Verdict.SILENT
            else -> Verdict.WAIT
        }
    }

    fun nextDelayMs(): Long = if (confirmed) 5_000L else 1_500L

    companion object {
        const val CONFIRM_LIMIT_MS = 60_000L
        const val SILENT_LIMIT_MS = 5 * 60_000L
        private const val SLEEP_GAP_MS = 15_000L
        private const val WAKE_GRACE_MS = 8_000L

        /** 자동 재시도로 분류되면 대기열이 다시 묶이므로, 그 분류에 걸리는 말을 쓰지 않음 */
        fun message(verdict: Verdict): String = when (verdict) {
            Verdict.NOT_SENT -> "⚠️ 보낸 글이 웹 대화에 올라가지 않았습니다. 👁️ 웹 화면을 확인한 뒤 다시 보내 주세요."
            Verdict.SILENT -> "⚠️ 웹 화면이 5분 동안 상태를 알려 주지 않았습니다. 👁️ 웹 화면을 확인한 뒤 다시 보내 주세요."
            Verdict.WAIT -> ""
        }
    }
}
