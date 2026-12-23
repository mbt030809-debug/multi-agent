package com.mbta.app.webview

import com.mbta.app.model.FailureKind
import com.mbta.app.model.classifyFailure
import com.mbta.app.webview.SendWatchdog.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class SendWatchdogTest {
    /** [from]..[to] 를 5초 간격으로 판정해 처음 실패한 시각 (없으면 null). [state] 는 판정마다 페이지가 알려 주는 것 */
    private fun firstFailure(dog: SendWatchdog, from: Long, to: Long, state: (Long) -> Unit = {}): Pair<Long, Verdict>? {
        var t = from
        while (t <= to) {
            state(t)
            val v = dog.judge(t)
            if (v != Verdict.WAIT) return t to v
            t += 5_000L
        }
        return null
    }

    @Test
    fun 확인_없이_60초가_지나면_보내지_못한_것으로_판정() {
        val dog = SendWatchdog(0L)
        assertEquals(60_000L to Verdict.NOT_SENT, firstFailure(dog, 5_000L, 120_000L) { dog.onState(it, sent = false, hold = false) })
    }

    @Test
    fun 페이지가_아무_말이_없어도_60초에_판정() {
        assertEquals(60_000L to Verdict.NOT_SENT, firstFailure(SendWatchdog(0L), 5_000L, 120_000L))
    }

    @Test
    fun 확인된_뒤에는_긴_생성을_끊지_않음() {
        val dog = SendWatchdog(0L)
        dog.onState(1_000L, sent = true, hold = false)
        assertEquals(null, firstFailure(dog, 5_000L, 90 * 60_000L) { dog.onState(it, sent = false, hold = false) })
    }

    @Test
    fun 확인된_뒤_5분_동안_응답이_없으면_실패() {
        val dog = SendWatchdog(0L)
        dog.onChunk(5_000L)
        assertEquals(305_000L to Verdict.SILENT, firstFailure(dog, 5_000L, 600_000L))
    }

    @Test
    fun 앞_작업이_생성_중이면_전송_확인을_기다림() {
        val dog = SendWatchdog(0L)
        assertEquals(null, firstFailure(dog, 5_000L, 600_000L) { dog.onState(it, sent = false, hold = true) })
    }

    @Test
    fun 기기가_잠들었다_깨면_바로_실패시키지_않고_다시_읽음() {
        val dog = SendWatchdog(0L)
        assertEquals(Verdict.WAIT, dog.judge(1_500L))
        assertEquals(Verdict.WAIT, dog.judge(600_000L))
        dog.onState(601_000L, sent = true, hold = false)
        assertEquals(Verdict.WAIT, dog.judge(610_000L))
    }

    @Test
    fun 오류_문구는_자동_재시도로_분류되지_않음() {
        listOf(Verdict.NOT_SENT, Verdict.SILENT).forEach {
            assertEquals(FailureKind.USER_ACTION, classifyFailure(SendWatchdog.message(it)))
        }
        // 주입 스크립트의 NOT_SENT·NOT_DELIVERED 문구
        listOf(
            "보낸 글이 웹 대화에 올라가지 않았습니다. 👁️ 웹 화면을 확인한 뒤 다시 보내 주세요.",
            "보낸 글이 웹 대화에 올라간 것을 확인하지 못했습니다. 이전 답은 새 답으로 표시하지 않았습니다. 다시 보내기 전에 👁️ 웹 화면을 확인해 주세요."
        ).forEach { assertEquals(FailureKind.USER_ACTION, classifyFailure(it)) }
    }
}
