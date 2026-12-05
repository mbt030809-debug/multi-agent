package com.mbta.app.chat

import com.mbta.app.model.AiConnection
import com.mbta.app.model.ConnectionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WikiLookupTest {
    @Test
    fun answerThatIsOnlyTheMarkerIsALookup() {
        assertEquals("배터리 절전", WikiLookup.query("[[WIKI: 배터리 절전]]"))
        assertEquals("배터리", WikiLookup.query("  [[wiki:배터리]]  \n"))
        assertEquals("배터리", WikiLookup.query("`[[WIKI: 배터리]]`"))
    }

    @Test
    fun markerInsideARealAnswerIsNotALookup() {
        assertNull(WikiLookup.query("답은 이렇습니다. [[WIKI: 배터리]] 를 쓰면 됩니다."))
        assertNull(WikiLookup.query("[[WIKI: ]]"))
        assertNull(WikiLookup.query("일반 답"))
        assertNull(WikiLookup.query("[[WIKI: 첫째]]\n[[WIKI: 둘째]]"))
    }

    @Test
    fun followUpIsRecognisedAsAResultAndSaysWhenNothingWasFound() {
        val text = WikiLookup.followUp("배터리", "")
        assertTrue(WikiLookup.isResult(text))
        assertTrue(text.contains("관련 기록 없음"))
        assertFalse(WikiLookup.isResult("배터리 왜 닳아?"))
    }

    @Test
    fun onlyApiAndClaudeBridgeHaveNativeTools() {
        fun c(k: ConnectionKind, url: String = "") = AiConnection(id = "x", name = "x", kind = k, endpointUrl = url)
        assertTrue(WikiLookup.hasNativeTools(c(ConnectionKind.CLAUDE_API)))
        assertTrue(WikiLookup.hasNativeTools(c(ConnectionKind.OPENAI_API)))
        assertTrue(WikiLookup.hasNativeTools(c(ConnectionKind.GEMINI_API)))
        assertTrue(WikiLookup.hasNativeTools(c(ConnectionKind.REMOTE_CONTROL, "http://127.0.0.1:8765/claude")))
        assertFalse(WikiLookup.hasNativeTools(c(ConnectionKind.REMOTE_CONTROL, "http://127.0.0.1:8765/agy")))
        assertFalse(WikiLookup.hasNativeTools(c(ConnectionKind.CLAUDE_WEB)))
        assertFalse(WikiLookup.hasNativeTools(c(ConnectionKind.TERMUX_CLI)))
    }
}
