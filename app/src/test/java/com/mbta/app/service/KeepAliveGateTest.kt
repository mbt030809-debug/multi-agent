package com.mbta.app.service

import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 시간을 손으로 흘리는 스레드 하나짜리 실행기 */
@OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
private class FakeTime : CoroutineDispatcher(), Delay {
    private class Item(val at: Long, val seq: Long, val run: () -> Unit)
    private val queue = PriorityQueue<Item>(compareBy<Item> { it.at }.thenBy { it.seq })
    private var seq = 0L
    var now = 0L

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.add(Item(now, seq++) { block.run() })
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        queue.add(Item(now + timeMillis, seq++) { with(continuation) { resumeUndispatched(Unit) } })
    }

    fun advance(ms: Long) {
        val end = now + ms
        while (queue.isNotEmpty() && queue.peek()!!.at <= end) {
            val item = queue.poll()!!
            now = item.at
            item.run()
        }
        now = end
    }
}

class KeepAliveGateTest {
    private val time = FakeTime()
    private val scope = CoroutineScope(time + Job())
    private val sending = mutableSetOf<String>()
    private val waiting = mutableSetOf<String>()
    private var orch = false
    private var background = false
    private var compacting = false
    private var allowStart = true
    private var on = false
    private var starts = 0
    private var stops = 0

    /** wakelock 이 저절로 풀리는 시각 */
    private var lockUntil = -1L
    private val lockHeld get() = time.now < lockUntil
    private fun hold() { lockUntil = time.now + 95 * MIN }

    private val gate = KeepAliveGate(
        scope = scope,
        work = { keepAliveWork(sending.toSet(), waiting.toSet(), compacting, orch, orch, background) },
        turnOn = {
            starts++
            if (allowStart) { on = true; hold() }
            allowStart
        },
        isOn = { on },
        turnOff = { stops++; on = false; lockUntil = -1L },
        renew = { hold() },
        nowMs = { time.now },
    )

    private fun change(block: () -> Unit) { block(); gate.check() }

    @Test
    fun 마지막_작업이_끝나면_꺼진다() {
        change { sending += "a" }
        assertTrue(on && lockHeld)
        time.advance(MIN)
        change { sending -= "a" }
        time.advance(KeepAliveGate.STOP_GRACE_MS)
        assertFalse(on || lockHeld)
        assertEquals(1, stops)
        time.advance(24 * 60 * MIN)
        assertEquals(1, starts)
        assertEquals(1, stops)
    }

    @Test
    fun 답이_끝나도_백그라운드_작업이_남으면_끝날_때까지_켜_둔다() {
        change { sending += "a" }
        change { background = true; sending -= "a" }
        time.advance(3 * 60 * MIN)
        assertTrue(on && lockHeld)
        assertEquals(1, starts)
        change { background = false }
        time.advance(KeepAliveGate.STOP_GRACE_MS)
        assertFalse(on || lockHeld)
    }

    @Test
    fun 여러_작업_중_하나만_끝나면_유지한다() {
        change { sending += listOf("a", "b"); orch = true; compacting = true }
        change { sending -= "a" }
        time.advance(MIN)
        change { sending -= "b" }
        time.advance(MIN)
        change { compacting = false }
        time.advance(MIN)
        assertTrue(on)
        assertEquals(0, stops)
        change { orch = false }
        time.advance(MIN)
        assertFalse(on)
    }

    @Test
    fun 이어지는_작업_사이의_틈에는_끄지도_다시_켜지도_않는다() {
        change { orch = true }
        repeat(20) {
            time.advance(MIN)
            change { orch = false }
            time.advance(KeepAliveGate.STOP_GRACE_MS - 1)
            change { orch = true }
        }
        assertEquals(1, starts)
        assertEquals(0, stops)
    }

    @Test
    fun 틈이_끝날_때_알림_없이_시작된_작업이_있으면_끄지_않는다() {
        change { sending += "a" }
        change { sending -= "a" }
        sending += "b" // check 를 부르지 않음
        time.advance(MIN)
        assertTrue(on)
        assertEquals(0, stops)
    }

    @Test
    fun 작업이_95분을_넘어도_끝날_때까지_wakelock_을_유지한다() {
        change { sending += "a" }
        repeat(300) {
            time.advance(MIN)
            assertTrue("${it + 1}분", lockHeld)
        }
        change { sending -= "a" }
        time.advance(KeepAliveGate.STOP_GRACE_MS)
        assertFalse(lockHeld)
    }

    @Test
    fun 갱신이_끊기면_wakelock_은_95분_안에_저절로_풀린다() {
        change { sending += "a" }
        time.advance(200 * MIN)
        scope.cancel()
        time.advance(95 * MIN)
        assertFalse(lockHeld)
    }

    @Test
    fun 사용자를_기다리는_동안에는_서비스는_두고_wakelock_을_늘리지_않는다() {
        change { sending += "a" }
        time.advance(30 * MIN)
        change { waiting += "a" }
        time.advance(96 * MIN)
        assertTrue(on)
        assertFalse(lockHeld)
        change { waiting -= "a" }
        assertTrue(lockHeld)
    }

    @Test
    fun 다른_작업이_진행_중이면_하나가_기다려도_wakelock_을_늘린다() {
        change { sending += listOf("a", "b"); waiting += "a" }
        time.advance(200 * MIN)
        assertTrue(lockHeld)
    }

    @Test
    fun 끝났다는_알림이_빠져도_주기_확인에서_꺼진다() {
        change { orch = true }
        orch = false // 오류·정지 뒤 알림이 오지 않은 경우
        time.advance(KeepAliveGate.TICK_MS + KeepAliveGate.STOP_GRACE_MS)
        assertFalse(on)
    }

    @Test
    fun 켜기가_막히면_wakelock_만_잡고_주기적으로_다시_켜_본다() {
        allowStart = false
        change { sending += "a" }
        assertTrue(lockHeld)
        assertFalse(on)
        repeat(50) { gate.check() }
        assertEquals(1, starts)
        allowStart = true
        time.advance(KeepAliveGate.TICK_MS)
        assertTrue(on)
        assertEquals(2, starts)
    }

    @Test
    fun 막힌_채로_작업이_끝나도_wakelock_을_푼다() {
        allowStart = false
        change { sending += "a" }
        change { sending -= "a" }
        time.advance(KeepAliveGate.STOP_GRACE_MS)
        assertFalse(lockHeld)
        assertEquals(1, stops)
    }

    @Test
    fun 작업_중에_다른_쪽이_서비스를_끄면_다시_켠다() {
        change { sending += "a" }
        on = false
        time.advance(KeepAliveGate.TICK_MS)
        assertTrue(on)
    }

    @Test
    fun 이_화면이_켜지_않은_서비스는_끄지_않는다() {
        on = true // 예약 작업이 켠 서비스
        gate.check()
        time.advance(10 * MIN)
        assertEquals(0, stops)
        assertTrue(on)
    }

    @Test
    fun 화면이_끝난_뒤에는_서비스를_켜지_않는다() {
        scope.cancel()
        change { sending += "a" }
        time.advance(MIN)
        assertEquals(0, starts)
    }

    private companion object {
        const val MIN = 60_000L
    }
}
