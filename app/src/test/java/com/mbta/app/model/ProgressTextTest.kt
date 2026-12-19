package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressTextTest {
    @Test
    fun progressContent_keepsQuestionPrefaceOutOfTheLog() {
        assertEquals("설명\n\n⏳ 작업 진행 로그:\nBash(ls)", progressContent(listOf(PREFACE_MARK + "설명", "Bash(ls)")))
        assertEquals("설명", progressContent(listOf(PREFACE_MARK + "설명")))
        assertEquals("⏳ 작업 진행 로그:\nBash(ls)", progressContent(listOf("Bash(ls)")))
    }
}
