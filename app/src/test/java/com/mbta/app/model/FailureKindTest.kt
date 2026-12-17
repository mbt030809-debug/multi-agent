package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureKindTest {
    private fun kind(t: String) = classifyFailure(t)

    @Test
    fun `연결·시간 초과·재시작·서버 오류는 자동 재시도`() {
        listOf(
            "Remote Control 서버에 연결할 수 없습니다 (http://127.0.0.1:8765/claude)",
            "Termux 브릿지에 연결할 수 없습니다",
            "로컬 브릿지 작업이 최대 대기 시간(90분)을 초과해 중단했습니다.",
            "로컬 브릿지 상태 조회가 연속 25회 실패해 중단했습니다.",
            "요청 오류: timeout",
            "응답 시간 초과",
            InterruptedMessages.RESTARTED,
            "새 요청이 시작되어 이전 요청을 중단했습니다.",
            "Claude API 오류 (529): overloaded_error",
            "OpenAI API 오류 (503): Service Unavailable",
            "Claude API 오류 (408): timeout",
            "응답을 받지 못했습니다. 다시 시도해 주세요."
        ).forEach { assertEquals(it, FailureKind.AUTO_RETRY, kind(it)) }
    }

    @Test
    fun `질문·로그인·한도·권한·정지·막힘은 사용자 조치 필요`() {
        listOf(
            "❓ 서브 세션이 사용자 질문으로 멈췄습니다",
            "입력창을 찾을 수 없습니다 (로그인 필요)",
            "Claude API 오류 (401): invalid x-api-key",
            "Claude API 오류 (403): permission denied",
            InterruptedMessages.CANCELLED,
            WORKER_STOPPED_TEXT,
            "코드를 못 고침\n[결과] 막힘 — 권한 필요",
            "Gemini가 응답을 차단했습니다: SAFETY",
            "Claude API 오류 (400): bad request"
        ).forEach { assertEquals(it, FailureKind.USER_ACTION, kind(it)) }
    }

    @Test
    fun `5시간·주간 한도 초과는 사용자 조치도 자동 재시도도 아닌 한도 대기`() {
        listOf(
            "You've hit your 5-hour limit · resets 8:10am (UTC)",
            "You've hit your weekly limit · resets Monday 9:00am",
            "Claude API 오류 (429): rate_limit_error",
            "사용량 한도에 도달했습니다 (리셋 전)",
            "Claude usage limit reached"
        ).forEach { assertEquals(it, FailureKind.LIMIT_WAIT, kind(it)) }
        // 로그인·권한 문구가 같이 오면 사용자 조치가 우선, 한도와 무관한 말은 그대로
        assertEquals(FailureKind.USER_ACTION, kind("로그인 필요 (사용량 한도 확인 불가)"))
        assertEquals(FailureKind.AUTO_RETRY, kind("연결할 수 없습니다"))
    }

    @Test
    fun `한도 문구에서 리셋 시각을 읽는다`() {
        assertEquals("8:10am (UTC)", limitResetOf("You've hit your 5-hour limit · resets 8:10am (UTC)"))
        assertEquals("Monday 9:00am", limitResetOf("weekly limit · resets Monday 9:00am"))
        assertEquals(null, limitResetOf("사용량 한도에 도달했습니다"))
    }

    @Test
    fun `애매하거나 비어 있으면 사용자 조치 필요이고 사용자 조치가 먼저 판정된다`() {
        assertEquals(FailureKind.USER_ACTION, kind(""))
        assertEquals(FailureKind.USER_ACTION, kind("앱 내부 오류로 작업을 마치지 못했습니다 (IllegalStateException)"))
        assertEquals(FailureKind.USER_ACTION, kind("연결할 수 없습니다. 로그인 필요"))
        assertEquals(FailureKind.USER_ACTION, kind("서버 오류 (401)"))
    }

    @Test
    fun limitOnlyReplyBecomesLimitNotice() {
        val n = limitNoticeOf("5-hour limit reached ∙ resets 8:10am")
        assertTrue(n != null && n.startsWith("⏳ 사용 한도 초과") && n.contains("내 기기 시간"))
        // 시간대 없는 UTC 문구는 기기 시간대로 바꿔 보여 줌
        assertTrue(limitNoticeOf("5-hour limit reached ∙ resets 8:10am (UTC)")!!.contains("내 기기 시간"))
        // 해석 못 하면 원문 유지
        assertTrue(limitNoticeOf("usage limit reached · resets soon")!!.contains("soon"))
        assertEquals(null, limitNoticeOf("정상 답변입니다"))
        assertEquals(null, limitNoticeOf("한도 설정 방법: " + "x".repeat(400)))
    }

    private companion object {
        const val WORKER_STOPPED_TEXT = "⏹ 사용자가 이 서브만 정지해 중단되었습니다."
    }
}
