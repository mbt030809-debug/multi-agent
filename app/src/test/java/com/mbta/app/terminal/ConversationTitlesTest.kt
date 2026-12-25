package com.mbta.app.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationTitlesTest {
    @Test
    fun claudeTitleIsTheFirstTitleRecord() {
        val lines = sequenceOf(
            """{"type":"user","message":{"role":"user","content":"\"ai-title\" 이 뭐야"}}""",
            "깨진 줄 \"ai-title\"",
            """{"type":"ai-title","aiTitle":"","sessionId":"s"}""",
            """{"type":"ai-title","aiTitle":"주식 앱 실행 오류","sessionId":"s"}""",
            """{"type":"ai-title","aiTitle":"나중 제목","sessionId":"s"}"""
        )
        assertEquals("주식 앱 실행 오류", ConversationTitles.claudeTitle(lines))
        assertNull(ConversationTitles.claudeTitle(sequenceOf("""{"type":"user"}""")))
    }
}
