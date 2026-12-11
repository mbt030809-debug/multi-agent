package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WikiLookupTest {
    @Test
    fun readMarkerOnlyWhenWholeAnswer() {
        assertEquals("브리지 포트", WikiLookup.query("`[[WIKI: 브리지 포트]]`"))
        assertNull(WikiLookup.query("답입니다 [[WIKI: 브리지]]"))
        assertNull(WikiLookup.query("[[WIKI+ a | b | c]]"))
    }

    @Test
    fun writeMarkersAnywhereWithOptionalReplaces() {
        val answer = """
            답 본문
            [[WIKI+ 브리지 | 포트 8765 | scripts/mbta-bridge.py]]
            [[WIKI+ 브리지 | 버전 37, [[앱|앱 화면]] 연결 | 커밋 abc | f2]]
            [[WIKI+ 출처없음 | 사실 |  ]]
            [[WIKI+ 둘뿐 | 사실]]
        """.trimIndent()
        assertEquals(
            listOf(
                WikiLookup.Record("브리지", "포트 8765", "scripts/mbta-bridge.py"),
                WikiLookup.Record("브리지", "버전 37, [[앱|앱 화면]] 연결", "커밋 abc", "f2")
            ),
            WikiLookup.records(answer)
        )
    }

    @Test
    fun followUpCarriesResultTag() {
        val text = WikiLookup.followUp("q", "")
        assertTrue(WikiLookup.isResult(text))
        assertTrue(text.contains("관련 기록 없음"))
    }
}
