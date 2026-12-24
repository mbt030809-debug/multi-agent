package com.mbta.app.model

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LimitResetTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val now = 1797156000000L // 2026-12-13 10:00 UTC (일요일)

    @Test
    fun `지난 시각이면 다음 날로, 여유 90초를 더함`() {
        assertEquals(1797235890000L, limitResumeAt("You've hit your 5-hour limit · resets 8:10am (UTC)", now, utc))
        // 8:11 UTC 에 보면 오늘 8:10 은 지났으니 다음 날
        assertEquals(1797322290000L, limitResumeAt("You've hit your 5-hour limit · resets 8:10am (UTC)", 1797235860000L, utc))
    }

    @Test
    fun `약어 시간대와 24시간 표기`() {
        // KST 20:10 = UTC 11:10 (같은 날)
        assertEquals(1797160290000L, limitResumeAt("resets 20:10 (KST)", now, utc))
        assertEquals(1797235290000L, limitResumeAt("resets 8am (UTC)", now, utc))
    }

    @Test
    fun `요일 지정 주간 한도는 다음 해당 요일`() {
        // 일요일에 보면 다음 월요일 9:00 UTC
        assertEquals(1797238890000L, limitResumeAt("You've hit your weekly limit · resets Monday 9:00am (UTC)", now, utc))
        // 월요일 10:00 UTC 에 보면 그 다음 월요일
        assertEquals(1797843690000L, limitResumeAt("weekly limit · resets Monday 9:00am (UTC)", 1797242400000L, utc))
    }

    @Test
    fun `시간대가 없으면 기기 시간대`() {
        assertEquals(1797235890000L, limitResumeAt("limit · resets 8:10am", now, utc))
    }

    @Test
    fun `괄호 안 IANA 시간대는 그 시간대로 계산`() {
        // 뉴욕(12월, UTC-5) 15:00 = UTC 20:00 (같은 날). 기기 시간대(UTC)로 계산하면 15:00 UTC 가 되던 문제
        assertEquals(1797192090000L, limitResumeAt("resets 3pm (America/New_York)", now, utc))
        // 서울 15:00 = UTC 06:00 → 오늘은 지났으니 다음 날
        assertEquals(1797228090000L, limitResumeAt("resets 3pm (Asia/Seoul)", now, utc))
    }

    @Test
    fun `알 수 없는 IANA 시간대는 null`() {
        assertNull(limitResumeAt("resets 3pm (Mars/Olympus)", now, utc))
        assertNull(limitResumeAt("resets 3pm (America/)", now, utc))
    }

    @Test
    fun `해석할 수 없으면 null`() {
        assertNull(limitResumeAt("resets 8:10am (XYZ)", now, utc))
        assertNull(limitResumeAt("resets 25:00 (UTC)", now, utc))
        assertNull(limitResumeAt("resets 13:00am (UTC)", now, utc))
        assertNull(limitResumeAt("사용량 한도에 도달했습니다", now, utc))
        assertNull(limitResumeAt("", now, utc))
    }

    @Test
    fun `날짜가 붙은 표현은 그 날짜에`() {
        val at = 1798133201000L // 2026-12-24 17:26:41 UTC
        assertEquals(1798368180000L + LIMIT_RESUME_MARGIN_MS, limitResumeAt("quota limit. Resets Dec 27 at 10:43 AM (UTC)", at, utc))
        // 해를 넘기는 날짜
        assertEquals(1798797600000L + LIMIT_RESUME_MARGIN_MS, limitResumeAt("Resets Jan 1 at 10:00 AM (UTC)", at, utc))
        // 이미 지난 날짜는 해석하지 않음
        assertEquals(null, limitResumeAt("Resets Dec 20 at 10:43 AM (UTC)", at, utc))
    }
}
