package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkStatTest {
    @Test
    fun 시간은_초까지_적음() {
        assertEquals("0초", formatElapsed(999L))
        assertEquals("45초", formatElapsed(45_000L))
        assertEquals("3분 12초", formatElapsed(192_400L))
        assertEquals("1시간 0분 5초", formatElapsed(3_605_000L))
    }

    @Test
    fun 토큰을_모르면_시간만_적음() {
        assertEquals("3분 12초 · 출력 8.4K", WorkStat(192_000L, 8_400L).label())
        assertEquals("12초", WorkStat(12_000L).label())
    }

    @Test
    fun 끝난_답_아래에는_아는_값만_적음() {
        val msg = ChatMessage(id = "a", role = MessageRole.ASSISTANT, content = "답")
        assertNull(answerStats(msg))
        assertEquals("입력 47.5K · 출력 73 · 3분 12초", answerStats(msg.copy(inputTokens = 47_500L, outputTokens = 73L, elapsedMs = 192_000L)))
        assertEquals("12초", answerStats(msg.copy(elapsedMs = 12_000L)))
        assertNull(answerStats(msg.copy(elapsedMs = 12_000L, isError = true)))
    }
}
