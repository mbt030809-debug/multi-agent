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

    @Test
    fun ignoresRelationAndRouteLinesWhenParsingRecords() {
        val answer = """
            작업 요약입니다.
            관계: projects/MbtA --depends_on--> concepts/compact
            [경로: ONTOLOGY_WIKI]
            [[WIKI+ projects/MbtA | 유휴 컴팩트 55분 | AppPrefs.kt]]
            [[WIKI+ projects/MbtA | 유휴 컴팩트 60분 | AppPrefs.kt | f1]]
        """.trimIndent()
        val recs = WikiLookup.records(answer)
        assertEquals(2, recs.size)
        assertEquals("projects/MbtA", recs[0].page)
        assertEquals("f1", recs[1].replaces)
        assertNull(WikiLookup.query("[[WIKI: 유휴 컴팩트]]\n[경로: WIKI_ONLY]"))
    }

    @Test
    fun parsesMultilineWriteMarkerAndIgnoresInlineExample() {
        val answer = """
            설명에 `[[WIKI+ 페이지 | 사실 | 출처]]` 줄을 쓴다고 적은 예시는 무시한다.

            [[WIKI+ projects/MbtA | agy CLI가 링 버퍼 밀림과
            [[concepts/TUI|TUI]] 줄바꿈 때문에 실패함
            → stream-json 으로 전환 | debug-reports/bug.md | f3]]
        """.trimIndent()
        assertEquals(
            listOf(
                WikiLookup.Record(
                    page = "projects/MbtA",
                    fact = "agy CLI가 링 버퍼 밀림과 [[concepts/TUI|TUI]] 줄바꿈 때문에 실패함 → stream-json 으로 전환",
                    source = "debug-reports/bug.md",
                    replaces = "f3"
                )
            ),
            WikiLookup.records(answer)
        )
    }
}
