package com.mbta.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIdTest {
    @Test
    fun idsAdvanceOneByOneAndWrapIntoRange() {
        assertEquals(FIRST_NOTIF_ID, nextNotifId(0))
        assertEquals(FIRST_NOTIF_ID + 1, nextNotifId(FIRST_NOTIF_ID))
        assertEquals(FIRST_NOTIF_ID, nextNotifId(LAST_NOTIF_ID))
        // 예전 방식(시각 % 100000)으로 저장된 작은 값도 범위 안으로
        assertEquals(FIRST_NOTIF_ID, nextNotifId(8765))
    }

    @Test
    fun requestCodesOfDifferentNotificationsNeverOverlap() {
        // 이웃한 번호들의 본문·버튼 요청 코드가 모두 다름 (예전: 번호 n 의 버튼 n*10+1 == 번호 n*10+1 의 본문)
        val codes = (FIRST_NOTIF_ID until FIRST_NOTIF_ID + 2000).flatMap { id ->
            listOf(notifBodyRequestCode(id), notifActionRequestCode(id, 0), notifActionRequestCode(id, 1), notifActionRequestCode(id, 2))
        }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(notifActionRequestCode(LAST_NOTIF_ID, 2) > 0)
        assertTrue(codes.none { it == 0 }) // 백그라운드 실행 알림의 요청 코드 0 과도 안 겹침
    }
}
