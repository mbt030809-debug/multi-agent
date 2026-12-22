package com.mbta.app.terminal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnCancelsTest {
    @Test
    fun `boot 중 취소한 턴은 입력하지 않고 다음 턴은 보낸다`() {
        val cancels = TurnCancels()
        val first = cancels.begin("s")
        assertTrue(cancels.cancel("s"))
        assertTrue(cancels.isCancelled("s", first))
        cancels.end("s")

        val next = cancels.begin("s")
        assertFalse(cancels.isCancelled("s", next))
    }

    @Test
    fun `취소 뒤에 시작한 턴과 다른 세션은 취소되지 않는다`() {
        val cancels = TurnCancels()
        val first = cancels.begin("s")
        val other = cancels.begin("o")
        cancels.cancel("s")
        val queued = cancels.begin("s")
        assertTrue(cancels.isCancelled("s", first))
        assertFalse(cancels.isCancelled("s", queued))
        assertFalse(cancels.isCancelled("o", other))
    }

    @Test
    fun `도는 턴이 없을 때의 취소는 남지 않는다`() {
        val cancels = TurnCancels()
        assertFalse(cancels.cancel("s"))
        assertFalse(cancels.isCancelled("s", cancels.begin("s")))
    }

    @Test
    fun `같은 세션에 겹친 턴이 있는지 hasOtherActive 로 구분한다`() {
        val cancels = TurnCancels()
        assertFalse(cancels.hasOtherActive("s"))
        cancels.begin("s")
        assertFalse(cancels.hasOtherActive("s"))
        cancels.begin("s")
        assertTrue(cancels.hasOtherActive("s"))
        cancels.end("s")
        assertFalse(cancels.hasOtherActive("s"))
    }
}
