package com.mbta.app.terminal

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 답이 끝났지만 백그라운드 작업이 남은 CLI 를 지켜보다가, 작업 뒤에 이어진 답이 끝날 때마다 알림.
 * 기록 파일이 바뀌었다는 신호([changes])가 올 때만 읽음. [checkMs] 마다 하는 확인은 기다리기를 그만둘 때를 보는 것
 */
internal class BackgroundFollow(
    private val read: () -> TranscriptTail.Reading,
    private val changes: ReceiveChannel<Unit>,
    private val alive: () -> Boolean,
    private val onAnswer: suspend (String) -> Unit,
    private val nowMs: () -> Long,
    private val settleMs: Long = SETTLE_MS,
    private val checkMs: Long = CHECK_MS,
    private val limitMs: Long = LIMIT_MS,
) {
    /** 기다릴 것이 없어지거나, CLI 가 끝나거나, 기록이 [limitMs] 동안 그대로면 끝남. [answersBefore] 는 이미 보여 준 답의 수 */
    suspend fun run(answersBefore: Int) {
        var answers = answersBefore
        var changedAt = nowMs()
        while (alive()) {
            val now = read()
            if (now.answers > answers) {
                answers = now.answers
                onAnswer(now.lastAnswer)
            }
            if (!now.background.pending && now.turn.done) return
            if (nowMs() - changedAt >= limitMs) return
            if (withTimeoutOrNull(checkMs) { changes.receive() } != null) {
                changedAt = nowMs()
                // 답을 쓰는 동안에는 신호가 잇달아 오므로 잠시 모아서 한 번 읽음
                delay(settleMs)
                changes.tryReceive()
            }
        }
    }

    companion object {
        const val SETTLE_MS = 1_200L
        const val CHECK_MS = 5 * 60_000L
        /** 끝나지 않는 작업(개발 서버 등) 때문에 앱을 계속 깨워 두지 않게 하는 상한 */
        const val LIMIT_MS = 90 * 60_000L
    }
}
