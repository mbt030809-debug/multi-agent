package com.mbta.app.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionListWaitTest {
    @Test
    fun keepsWaitingWhilePageIsStillLoading() {
        // 느린 통신에서 21초 뒤에 열린 경우
        assertFalse(SessionListWait.giveUp(totalMs = 21_000L, afterLoadMs = null, loadFailed = false))
        assertFalse(SessionListWait.giveUp(totalMs = 22_000L, afterLoadMs = 1_000L, loadFailed = false))
    }

    @Test
    fun givesUpAfterLoadedPageStaysEmptyOrFailsOrTakesTooLong() {
        assertTrue(SessionListWait.giveUp(15_000L, SessionListWait.AFTER_LOAD_MS, false))
        assertTrue(SessionListWait.giveUp(1_000L, null, true))
        assertTrue(SessionListWait.giveUp(SessionListWait.MAX_TOTAL_MS, null, false))
    }

    @Test
    fun acceptsListBeforeLoadFinishesOnceItStopsGrowing() {
        assertFalse(SessionListWait.isReady(count = 3, lastCount = -1, loaded = false))
        assertFalse(SessionListWait.isReady(count = 8, lastCount = 3, loaded = false))
        assertTrue(SessionListWait.isReady(count = 8, lastCount = 8, loaded = false))
        assertTrue(SessionListWait.isReady(count = 8, lastCount = -1, loaded = true))
        assertFalse(SessionListWait.isReady(count = 0, lastCount = 0, loaded = false))
    }
}
