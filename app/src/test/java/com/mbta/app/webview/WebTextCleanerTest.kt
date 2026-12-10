package com.mbta.app.webview

import org.junit.Assert.assertEquals
import org.junit.Test

class WebTextCleanerTest {
    @Test
    fun removesIconGlyphsAndLoneIdeographs() {
        assertEquals("완료", WebTextCleaner.clean("\n箭\n\uE001완료\n坟"))
    }

    @Test
    fun keepsAnswerLinesThatLookLikeStatusOrRepeat() {
        // 예전 규칙이 지우던 모양: 같은 줄, 앞부분이 같은 문단, 시간·상태처럼 보이는 줄
        val raw = "val total = 0\nval total = 0\n\n안녕하세요!\n\n안녕하세요! 무엇을 도와드릴까요?\n\n지금\n3분 전\n작업 중\n\n```\n\n\n```"
        assertEquals(raw, WebTextCleaner.clean(raw))
    }
}
