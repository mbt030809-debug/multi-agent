package com.mbta.app.terminal

import com.mbta.app.terminal.TurnWait.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 화면이 그대로일 때 화면 해석은 건너뛰고, 시간에 달린 판정은 계속 도는지 */
class TurnWaitTest {

    private val ready = listOf("● 답", "❯ ")
    private val typed = listOf("❯ 고쳐 줘")
    private val working = listOf("✳ Working… (esc to interrupt)")
    private val menu = listOf(
        "Do you want to proceed?", "❯ 1. Yes", "  2. No", "", "Enter to select · Esc to cancel"
    )
    private val trust = listOf(
        "Do you trust the files in this folder?", "❯ 1. Yes, I trust this folder", "  2. No, exit", "", "Enter to confirm · Esc to cancel"
    )

    private fun view(lines: List<String>) = ScreenView(lines, "고쳐 줘")

    // ---- 화면

    @Test
    fun 화면이_그대로면_한_번만_꺼내_해석한다() {
        var reads = 0
        val screens = ScreenWatch("고쳐 줘") { reads++; menu }
        val first = screens.at(7L)
        repeat(1000) { assertSame(first, screens.at(7L)) }
        assertEquals(1, reads)
        assertSame(first.overlay, screens.at(7L).overlay)
        assertNotSame(first, screens.at(8L))
        assertEquals(2, reads)
    }

    @Test
    fun 화면을_꺼내는_사이에_바뀌면_다음_확인에서_다시_읽는다() {
        var changes = 1L
        var shown = working
        val screens = ScreenWatch("고쳐 줘") { shown.also { shown = menu; changes++ } }
        assertNull(screens.at(changes).overlay)
        assertNotNull(screens.at(changes).overlay)
    }

    @Test
    fun 화면_판정은_예전에_부르던_해석과_같다() {
        for (lines in listOf(ready, typed, working, menu, trust, emptyList())) {
            val screen = view(lines)
            assertEquals(CliTuiParser.extractLiveStatus(lines), screen.liveStatus)
            assertEquals(CliTuiParser.detectInteractiveOverlay(lines), screen.overlay)
            assertEquals(CliTuiParser.isPromptReady(lines), screen.promptReady)
            assertEquals(CliTuiParser.isStillInInput(lines, "고쳐 줘"), screen.stillInInput)
        }
        assertNotNull(view(menu).overlay)
        assertNotNull(view(trust).overlay)
        assertTrue(view(ready).promptReady)
        assertTrue(view(typed).stillInInput)
    }

    // ---- 시간. 화면은 처음부터 끝까지 같은 것 하나

    /** 0.25초마다 확인해 [step] 이 처음 나온 시각 */
    private fun firstAt(limit: Long, step: Step, check: (Long) -> Step): Long? {
        var now = 0L
        while (now <= limit) {
            now += 250
            if (check(now) == step) return now
        }
        return null
    }

    @Test
    fun 답이_끝난_뒤_확인_시간이_지나면_끝낸다() {
        val wait = TurnWait(0L, 0L, 0L)
        val screen = view(working)
        assertEquals(1500L, firstAt(10_000, Step.FINISH) { wait.next(it, true, screen, false, 60_000) })
    }

    @Test
    fun 답이_끝난_뒤_기록이_더_오면_확인을_다시_센다() {
        val wait = TurnWait(0L, 0L, 0L)
        val screen = view(working)
        assertEquals(Step.KEEP, wait.next(1000, true, screen, false, 60_000))
        wait.recordGrew(2000)
        assertEquals(Step.KEEP, wait.next(2250, true, screen, false, 60_000))
        assertEquals(Step.KEEP, wait.next(3250, true, screen, false, 60_000))
        assertEquals(Step.FINISH, wait.next(3500, true, screen, false, 60_000))
    }

    @Test
    fun 입력_대기_화면이_이어지면_정한_시간_뒤에_끝낸다() {
        for (needed in listOf(650L, 15_000L, 35_000L, 60_000L)) {
            val wait = TurnWait(0L, 0L, 0L)
            val screen = view(ready)
            val at = firstAt(needed + 10_000, Step.FINISH) { wait.next(it, false, screen, false, needed) }!!
            // 시작 1.2초를 넘긴 첫 확인(1250)부터 셈
            assertTrue("$needed → $at", at - 1250 in needed until needed + 250)
        }
    }

    @Test
    fun 입력칸에_남은_글은_3초와_6초에_엔터를_다시_누른다() {
        val wait = TurnWait(0L, 0L, 0L)
        val screen = view(typed)
        val pressed = (1..80).map { it * 250L }.filter { wait.next(it, false, screen, true, 650) == Step.PRESS_ENTER }
        assertEquals(listOf(3000L, 6000L), pressed)
    }

    @Test
    fun 아무_변화가_없으면_15분에_끝낸다() {
        val wait = TurnWait(0L, 0L, 0L)
        val screen = view(working)
        assertEquals(900_000L, firstAt(1_000_000, Step.FINISH) { wait.next(it, false, screen, false, 60_000) })
    }

    @Test
    fun 취소하면_화면이_그대로여도_정리_시간_뒤에_끝낸다() {
        val wait = TurnWait(0L, 0L, 0L)
        assertFalse(wait.cancelSettled(false, 5000))
        assertFalse(wait.cancelSettled(true, 5250))
        assertFalse(wait.cancelSettled(true, 6500))
        assertTrue(wait.cancelSettled(true, 6750))
    }

    @Test
    fun 질문이나_선택_창을_기다린_시간은_무응답으로_세지_않는다() {
        for (hold in listOf<TurnWait.(Long) -> Unit>({ asking(it) }, { held(it) })) {
            val wait = TurnWait(0L, 0L, 0L)
            val screen = view(working)
            for (now in 250L..2_000_000L step 250) wait.hold(now)
            assertEquals(Step.KEEP, wait.next(2_000_250, false, screen, false, 60_000))
            assertEquals(Step.FINISH, wait.next(2_900_000, false, screen, false, 60_000))
        }
    }

    // ---- 옮기기 전 코드(f264358)와 비교

    private class Tick(
        val screenAt: Long, val screen: ScreenView, val grew: Boolean, val question: Boolean,
        val cancelled: Boolean, val background: Boolean, val done: Boolean, val mayResend: Boolean, val needed: Long
    )

    /** `CliPtyBridge.runTurn` 안에 있던 판정을 그대로 옮긴 것 */
    private class Before(private val startMs: Long, private val sentAt: Long, private var lastChangeMs: Long) {
        var idleSince = startMs
        var sawActivity = false
        var stablePromptSince = 0L
        var doneSince = 0L
        var cancelledSince = 0L
        var enterRetries = 0

        fun check(now: Long, t: Tick): Step {
            if (t.screenAt != lastChangeMs) {
                lastChangeMs = t.screenAt
                idleSince = now
                sawActivity = true
                stablePromptSince = 0L
            }
            if (t.grew) {
                idleSince = now
                doneSince = 0L
            }
            if (t.question) {
                stablePromptSince = 0L
                idleSince = now
                return Step.KEEP
            }
            if (t.screen.overlay != null) {
                stablePromptSince = 0L
                doneSince = 0L
                idleSince = now
                return Step.KEEP
            }
            if (t.cancelled) {
                if (cancelledSince == 0L) cancelledSince = now
                if (now - cancelledSince >= 1500L) return Step.FINISH
            }
            if (t.background) {
                doneSince = 0L
                stablePromptSince = 0L
                idleSince = now
                return Step.KEEP
            }
            if (t.done) {
                if (doneSince == 0L) doneSince = now
                if (now - doneSince >= 1200L) return Step.FINISH
                return Step.KEEP
            }
            val ready = t.screen.promptReady
            if (t.mayResend && ready && t.screen.stillInInput) {
                stablePromptSince = 0L
                if (enterRetries < 2 && now - sentAt >= 3_000L * (enterRetries + 1)) {
                    enterRetries++
                    return Step.PRESS_ENTER
                }
                return Step.KEEP
            }
            if (ready && (sawActivity || now - startMs > 1200L)) {
                if (stablePromptSince == 0L) stablePromptSince = now
                if (now - stablePromptSince >= t.needed && now - lastChangeMs >= 500L) return Step.FINISH
            } else {
                stablePromptSince = 0L
            }
            if (now - idleSince >= 900_000L) return Step.FINISH
            return Step.KEEP
        }
    }

    private fun after(wait: TurnWait, now: Long, t: Tick): Step {
        wait.screen(t.screenAt, now)
        if (t.grew) wait.recordGrew(now)
        if (t.question) return Step.KEEP.also { wait.asking(now) }
        if (t.screen.overlay != null) return Step.KEEP.also { wait.held(now) }
        if (wait.cancelSettled(t.cancelled, now)) return Step.FINISH
        if (t.background) return Step.KEEP.also { wait.held(now) }
        return wait.next(now, t.done, t.screen, t.mayResend, t.needed)
    }

    @Test
    fun 무작위_순서에서_예전_판정과_같다() {
        val screens = listOf(ready, typed, working, menu).map(::view)
        val steps = HashMap<Step, Int>()
        repeat(3000) { seed ->
            val random = Random(seed)
            val before = Before(1_000, 900, 950)
            val wait = TurnWait(1_000, 900, 950)
            var now = 1_000L
            var screenAt = 950L
            var screen = screens.random(random)
            var done = false
            var cancelled = false
            val needed = listOf(650L, 15_000L, 35_000L, 60_000L).random(random)
            val mayResend = random.nextBoolean()
            for (n in 0 until 400) {
                now += if (random.nextInt(40) == 0) random.nextLong(250, 400_000) else random.nextLong(250, 400)
                if (random.nextInt(12) == 0) { screenAt = now - random.nextLong(0, 200); screen = screens.random(random) }
                if (random.nextInt(15) == 0) done = !done
                if (random.nextInt(300) == 0) cancelled = true
                val tick = Tick(
                    screenAt, screen, random.nextInt(15) == 0, random.nextInt(30) == 0,
                    cancelled, random.nextInt(30) == 0, done, mayResend, needed
                )
                val expected = before.check(now, tick)
                assertEquals("$seed $n", expected, after(wait, now, tick))
                assertEquals("$seed $n", before.sawActivity, wait.sawActivity)
                steps.merge(expected, 1, Int::plus)
                if (expected == Step.FINISH) break
            }
        }
        assertEquals("세 판정이 모두 나와야 비교에 뜻이 있음", Step.entries.toSet(), steps.keys)
    }
}
