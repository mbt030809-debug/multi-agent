package com.mbta.app.model

import org.junit.Assert.assertEquals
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
            "Claude API 오류 (429): rate_limit_error",
            "사용량 한도에 도달했습니다 (리셋 전)",
            "Claude API 오류 (403): permission denied",
            InterruptedMessages.CANCELLED,
            WORKER_STOPPED_TEXT,
            "코드를 못 고침\n[결과] 막힘 — 권한 필요",
            "Gemini가 응답을 차단했습니다: SAFETY",
            "Claude API 오류 (400): bad request"
        ).forEach { assertEquals(it, FailureKind.USER_ACTION, kind(it)) }
    }

    @Test
    fun `애매하거나 비어 있으면 사용자 조치 필요이고 사용자 조치가 먼저 판정된다`() {
        assertEquals(FailureKind.USER_ACTION, kind(""))
        assertEquals(FailureKind.USER_ACTION, kind("앱 내부 오류로 작업을 마치지 못했습니다 (IllegalStateException)"))
        assertEquals(FailureKind.USER_ACTION, kind("연결할 수 없습니다. 로그인 필요"))
        assertEquals(FailureKind.USER_ACTION, kind("서버 오류 (401)"))
    }

    private companion object {
        const val WORKER_STOPPED_TEXT = "⏹ 사용자가 이 서브만 정지해 중단되었습니다."
    }
}
