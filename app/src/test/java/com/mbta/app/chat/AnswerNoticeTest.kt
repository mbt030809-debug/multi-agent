package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerNoticeTest {
    @Test
    fun `일반 답은 완료 알림이고 긴급하지 않다`() {
        val n = answerNotice("Claude", "끝났습니다", emptyList())
        assertEquals("✅ Claude 응답 완료", n.title)
        assertFalse(n.urgent)
    }

    @Test
    fun `선택지가 있으면 확인 대기 알림이고 긴급하다`() {
        val n = answerNotice("Claude", "어느 쪽?", listOf("가", "나", "다"))
        assertEquals("❓ Claude 확인 대기 중", n.title)
        assertTrue(n.urgent)
        assertEquals(listOf("가", "나"), n.actions)
    }

    @Test
    fun `권한 승인 질문은 경고 알림이고 허용 거부 버튼이 붙는다`() {
        val n = answerNotice("Claude", "실행할까요?", listOf("허용", "거부"))
        assertEquals("⚠️ Claude 권한 승인 필요", n.title)
        assertEquals(listOf("허용", "거부"), n.actions)
    }

    @Test
    fun `ASK 마커만 질문 신호이고 글 모양이나 A2UI 버튼은 신호가 아니다`() {
        val ask = """먼저 고르세요 <<ASK>>{"question":"어느 쪽?","options":["가","나"]}<</ASK>>"""
        assertEquals(listOf("가", "나"), questionSignalOptions(ask))
        assertTrue(questionSignalOptions("진행할까요?").isEmpty())
        assertTrue(questionSignalOptions("고르세요\n1. 가\n2. 나").isEmpty())
        val a2ui = "```a2ui\n{\"version\":\"v1.0\"}\n```"
        assertTrue(questionSignalOptions(a2ui).isEmpty())
    }
}
