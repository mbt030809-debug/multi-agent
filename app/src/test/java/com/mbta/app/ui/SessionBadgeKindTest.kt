package com.mbta.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionBadgeKindTest {
    private fun k(w: Boolean = false, e: Boolean = false, q: Boolean = false, u: Boolean = false) = sessionBadgeKind(w, e, q, u)

    @Test
    fun `완료했지만 아직 안 열어 본 세션은 달이 아니라 완료(새 결과)다`() {
        assertEquals(SessionBadgeKind.DONE_NEW, k(u = true))
        assertEquals(SessionBadgeKind.IDLE, k())
    }

    @Test
    fun `진행 중 오류 질문이 완료 미확인보다 먼저 보인다`() {
        assertEquals(SessionBadgeKind.WORKING, k(w = true, e = true, q = true, u = true))
        assertEquals(SessionBadgeKind.ERROR, k(e = true, q = true, u = true))
        assertEquals(SessionBadgeKind.QUESTION, k(q = true, u = true))
    }
}
