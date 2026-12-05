package com.mbta.app.chat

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
}
