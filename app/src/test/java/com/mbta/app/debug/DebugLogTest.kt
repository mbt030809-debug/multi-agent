package com.mbta.app.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugLogTest {
    @Test
    fun 오백줄을_넘으면_앞을_버리고_logcat_출력을_함께_낸다() {
        val out = mutableListOf<String>()
        val log = DebugLog(clock = { 7L }, out = { out += it })
        repeat(DebugLog.CAPACITY + 20) { log.add("k", "n=$it") }
        assertEquals(DebugLog.CAPACITY, log.snapshot().size)
        assertTrue(log.snapshot().first().endsWith("n=20"))
        assertEquals(DebugLog.CAPACITY + 20, out.size)
    }

    @Test
    fun 비밀은_로그에_들어가기_전에_가린다() {
        val log = DebugLog(clock = { 1L }, out = {})
        log.add("send", "token: abc123 sk-abcdef123456")
        assertFalse(log.snapshot().single().contains("abc123"))
        assertFalse(log.snapshot().single().contains("sk-abcdef"))
    }

    @Test
    fun clear_는_비운다() {
        val log = DebugLog(clock = { 1L }, out = {})
        log.add("a", "b"); log.clear()
        assertTrue(log.snapshot().isEmpty())
    }
}
